import { Duration, Stack } from 'aws-cdk-lib';
import * as cognito from 'aws-cdk-lib/aws-cognito';
import * as apigw from 'aws-cdk-lib/aws-apigateway';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';

// Cognito + REST API front door (arch §10, ADR-009/010/011). Written as raw CDK so it type-checks
// without the Amplify backend package; the deploy path uses Amplify `defineAuth`. Not deployed here.
export function buildAuth(stack: Stack) {
  const userPool = new cognito.UserPool(stack, 'UserPool', {
    selfSignUpEnabled: true,
    signInAliases: { email: true },
    mfa: cognito.Mfa.OPTIONAL,
    mfaSecondFactor: { sms: false, otp: true },
    customAttributes: {
      orgId: new cognito.StringAttribute({ mutable: true }),
      status: new cognito.StringAttribute({ mutable: true }),
    },
  });
  for (const g of ['ADMIN', 'LEAD', 'SHELTER', 'VOLUNTEER']) {
    new cognito.CfnUserPoolGroup(stack, `Group${g}`, { userPoolId: userPool.userPoolId, groupName: g });
  }
  // The app may READ orgId/status (so the JWT carries them) but must NEVER write them — otherwise a
  // self-signed-up user could set their own tenant and defeat all org scoping. Tenant/approval
  // attributes are set only by the admin approval flow via AdminUpdateUserAttributes (arch §11).
  const client = userPool.addClient('WebClient', {
    authFlows: { userSrp: true },
    readAttributes: new cognito.ClientAttributes()
      .withStandardAttributes({ email: true })
      .withCustomAttributes('orgId', 'status'),
    writeAttributes: new cognito.ClientAttributes()
      .withStandardAttributes({ email: true }),
  });
  return { userPool, client };
}

export function buildApi(stack: Stack, deps: { userPool: cognito.IUserPool; runsTable: ddb.TableV2 }) {
  const claimFn = new lambda.Function(stack, 'ClaimFn', {
    runtime: lambda.Runtime.JAVA_21,
    architecture: lambda.Architecture.ARM_64,
    memorySize: 1024,
    timeout: Duration.seconds(15),
    snapStart: lambda.SnapStartConf.ON_PUBLISHED_VERSIONS,
    handler: 'org.blanketrun.runs.ClaimLambda::handleRequest',
    code: lambda.Code.fromAsset('services/runs/target/runs-service.jar'),
    environment: { RUNS_TABLE: deps.runsTable.tableName, LEASE_MINUTES: '60' },
  });
  deps.runsTable.grantReadWriteData(claimFn);

  const api = new apigw.RestApi(stack, 'BlanketRunApi', {
    restApiName: 'blanketrun-api',
    deployOptions: { stageName: 'v1', tracingEnabled: true, metricsEnabled: true,
      throttlingRateLimit: 50, throttlingBurstLimit: 100 },
    defaultCorsPreflightOptions: {
      allowOrigins: apigw.Cors.ALL_ORIGINS,
      allowHeaders: ['Content-Type', 'Authorization', 'Idempotency-Key'],
      allowMethods: apigw.Cors.ALL_METHODS,
    },
  });
  const authorizer = new apigw.CognitoUserPoolsAuthorizer(stack, 'CognitoAuthz', {
    cognitoUserPools: [deps.userPool],
  });
  const opts = { authorizer, authorizationType: apigw.AuthorizationType.COGNITO };

  const runs = api.root.addResource('runs');
  runs.addResource('claims').addMethod('POST', new apigw.LambdaIntegration(claimFn), opts);
  return { api, claimFn };
}

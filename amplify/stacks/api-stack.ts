import { Duration, Stack } from 'aws-cdk-lib';
import * as cognito from 'aws-cdk-lib/aws-cognito';
import * as apigw from 'aws-cdk-lib/aws-apigateway';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as ddb from 'aws-cdk-lib/aws-dynamodb';
import * as iam from 'aws-cdk-lib/aws-iam';
import * as scheduler from 'aws-cdk-lib/aws-scheduler';
import * as sqs from 'aws-cdk-lib/aws-sqs';
import * as destinations from 'aws-cdk-lib/aws-lambda-destinations';
import * as events from 'aws-cdk-lib/aws-events';
import * as targets from 'aws-cdk-lib/aws-events-targets';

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

export function buildApi(stack: Stack, deps: {
  userPool: cognito.IUserPool;
  adminPool: cognito.IUserPool;
  runsTable: ddb.ITableV2;
  needsTable: ddb.ITableV2;
  inventoryTable: ddb.ITableV2;
}) {
  // One Java Lambda per handler, each fronted by a `live` alias. SnapStart is
  // ON_PUBLISHED_VERSIONS, so the integration MUST target a published version — invoking
  // $LATEST would silently skip the restore-from-snapshot and lose the cold-start win
  // (impl-guide §6.2, ADR-012). currentVersion publishes a version on every code hash change;
  // the alias follows it and API Gateway invokes the alias.
  function javaFn(
    id: string, jar: string, handler: string,
    table: ddb.ITableV2, env: Record<string, string>, readOnly = false,
  ): { fn: lambda.Function; alias: lambda.Alias } {
    const fn = new lambda.Function(stack, id, {
      runtime: lambda.Runtime.JAVA_21,
      architecture: lambda.Architecture.ARM_64,
      memorySize: 1024,
      timeout: Duration.seconds(15),
      snapStart: lambda.SnapStartConf.ON_PUBLISHED_VERSIONS,
      handler,
      code: lambda.Code.fromAsset(jar),
      environment: env,
    });
    // Least privilege: query handlers get read-only table access.
    if (readOnly) table.grantReadData(fn); else table.grantReadWriteData(fn);
    // The alias shares the function's execution role, so the grant above applies to invocations
    // through the alias as well.
    const alias = new lambda.Alias(stack, `${id}Alias`, { aliasName: 'live', version: fn.currentVersion });
    return { fn, alias };
  }

  const RUNS = 'services/runs/target/runs-1.0.0.jar';
  const runsEnv = { RUNS_TABLE: deps.runsTable.tableName, LEASE_MINUTES: '60' };

  // --- Lease expiry: claim schedules a one-time EventBridge Scheduler job that fires ExpireFn at
  // the lease deadline; ExpireFn releases the bundle/pledge if the volunteer didn't complete in time
  // (arch §7, ADR-012). Build the expire target + schedule plumbing first so ClaimFn can reference it.
  const expire = javaFn('ExpireFn', RUNS, 'org.blanketrun.runs.ExpireLambda::handleRequest', deps.runsTable, runsEnv);
  // ExpireService rethrows on transient transaction conflicts/throttling (vs. the benign "run already
  // terminal" no-op) so the async invocation is retried; failures after retries land here instead of
  // being lost, leaving a bundle silently locked. Reconciliation is the eventual backstop.
  const expireDlq = new sqs.Queue(stack, 'ExpireDlq', {
    enforceSSL: true,
    encryption: sqs.QueueEncryption.KMS_MANAGED,
    retentionPeriod: Duration.days(14),
  });
  // Attach the retry/DLQ to the `live` ALIAS, not the unqualified function: the scheduler invokes
  // the alias ARN, and EventInvokeConfig is per-qualifier — on $LATEST it would never apply.
  expire.alias.configureAsyncInvoke({
    retryAttempts: 2,
    onFailure: new destinations.SqsDestination(expireDlq),
  });
  const leaseGroupName = `blanketrun-leases-${stack.node.addr.slice(0, 8)}`;
  new scheduler.CfnScheduleGroup(stack, 'LeaseScheduleGroup', { name: leaseGroupName });
  // Role EventBridge Scheduler assumes to invoke the expire alias.
  const schedulerRole = new iam.Role(stack, 'LeaseSchedulerRole', {
    assumedBy: new iam.ServicePrincipal('scheduler.amazonaws.com'),
  });
  expire.alias.grantInvoke(schedulerRole);

  const claim = javaFn('ClaimFn', RUNS, 'org.blanketrun.runs.ClaimLambda::handleRequest', deps.runsTable, {
    ...runsEnv,
    SCHEDULE_GROUP: leaseGroupName,
    EXPIRE_FN_ARN: expire.alias.functionArn,
    SCHEDULER_ROLE_ARN: schedulerRole.roleArn,
  });
  // ClaimLambda creates one-time schedules in the lease group and passes the scheduler role to them.
  claim.fn.addToRolePolicy(new iam.PolicyStatement({
    actions: ['scheduler:CreateSchedule'],
    resources: [`arn:aws:scheduler:*:*:schedule/${leaseGroupName}/*`],
  }));
  claim.fn.addToRolePolicy(new iam.PolicyStatement({
    actions: ['iam:PassRole'],
    resources: [schedulerRole.roleArn],
    conditions: { StringEquals: { 'iam:PassedToService': 'scheduler.amazonaws.com' } },
  }));

  const pickup = javaFn('PickupFn', RUNS, 'org.blanketrun.runs.PickupLambda::handleRequest', deps.runsTable, runsEnv);
  const delivery = javaFn('DeliveryFn', RUNS, 'org.blanketrun.runs.DeliveryLambda::handleRequest', deps.runsTable, runsEnv);
  const redirect = javaFn('RedirectFn', RUNS, 'org.blanketrun.runs.RedirectLambda::handleRequest', deps.runsTable, runsEnv);
  const release = javaFn('ReleaseFn', RUNS, 'org.blanketrun.runs.ReleaseLambda::handleRequest', deps.runsTable, runsEnv);
  const ret = javaFn('ReturnFn', RUNS, 'org.blanketrun.runs.ReturnLambda::handleRequest', deps.runsTable, runsEnv);
  const runGet = javaFn('RunGetFn', RUNS, 'org.blanketrun.runs.RunGetLambda::handleRequest', deps.runsTable, runsEnv, true);
  const runsMine = javaFn('RunsMineFn', RUNS, 'org.blanketrun.runs.RunsMineLambda::handleRequest', deps.runsTable, runsEnv, true);
  const runsActive = javaFn('RunsActiveFn', RUNS, 'org.blanketrun.runs.RunsActiveLambda::handleRequest', deps.runsTable, runsEnv, true);
  const bundleBoard = javaFn('BundleBoardFn', RUNS, 'org.blanketrun.runs.BundleBoardLambda::handleRequest', deps.runsTable, runsEnv, true);
  // Scheduled backstop: expires overdue leases a missed EventBridge schedule left behind, and logs
  // pledge-accounting integrity violations + per-run expiry failures (arch §7 self-healing, G1).
  const recon = javaFn('ReconciliationFn', RUNS, 'org.blanketrun.runs.ReconciliationLambda::handleRequest', deps.runsTable, runsEnv);
  new events.Rule(stack, 'ReconciliationSchedule', {
    schedule: events.Schedule.rate(Duration.minutes(5)),
    targets: [new targets.LambdaFunction(recon.alias)],
  });

  const NEEDS_JAR = 'services/needs/target/needs-1.0.0.jar';
  const needsEnv = { NEEDS_TABLE: deps.needsTable.tableName };
  const needsReadRunsEnv = { NEEDS_TABLE: deps.needsTable.tableName, RUNS_TABLE: deps.runsTable.tableName };
  const needs = javaFn('NeedsFn', NEEDS_JAR, 'org.blanketrun.needs.NeedsLambda::handleRequest', deps.needsTable, needsEnv);
  const needsGet = javaFn('NeedsGetFn', NEEDS_JAR, 'org.blanketrun.needs.NeedsGetLambda::handleRequest', deps.needsTable, needsReadRunsEnv, true);
  const needsOpen = javaFn('NeedsOpenFn', NEEDS_JAR, 'org.blanketrun.needs.NeedsOpenLambda::handleRequest', deps.needsTable, needsReadRunsEnv, true);
  deps.runsTable.grantReadData(needsGet.fn);
  deps.runsTable.grantReadData(needsOpen.fn);
  const needsReceipt = javaFn('NeedsReceiptFn', NEEDS_JAR, 'org.blanketrun.needs.NeedsReceiptLambda::handleRequest', deps.needsTable, needsEnv);
  const needsPatch = javaFn('NeedsPatchFn', NEEDS_JAR, 'org.blanketrun.needs.NeedsPatchLambda::handleRequest', deps.needsTable, needsEnv);
  const inventory = javaFn('InventoryFn', 'services/inventory/target/inventory-1.0.0.jar',
    'org.blanketrun.inventory.InventoryLambda::handleRequest', deps.inventoryTable, { INVENTORY_TABLE: deps.inventoryTable.tableName });

  // --- Admin console backend: provisions shelters/points/users across tables + Cognito. ADMIN-only
  // (enforced in the handler). Needs write access to all three registry tables and admin Cognito
  // actions on the pool. ADMIN-MFA is enforced by the pre-token trigger (stacks/auth-trigger.ts): the
  // ADMIN group claim is withheld unless TOTP is enrolled, so this route is unreachable without MFA.
  const ORG_JAR = 'services/org/target/org-1.0.0.jar';
  const adminFn = new lambda.Function(stack, 'AdminFn', {
    runtime: lambda.Runtime.JAVA_21,
    architecture: lambda.Architecture.ARM_64,
    memorySize: 1024,
    timeout: Duration.seconds(20),
    snapStart: lambda.SnapStartConf.ON_PUBLISHED_VERSIONS,
    handler: 'org.blanketrun.org.AdminLambda::handleRequest',
    code: lambda.Code.fromAsset(ORG_JAR),
    environment: {
      NEEDS_TABLE: deps.needsTable.tableName,
      INVENTORY_TABLE: deps.inventoryTable.tableName,
      RUNS_TABLE: deps.runsTable.tableName,
      // Non-admin users (SHELTER/LEAD/VOLUNTEER) are provisioned in the main pool; ADMIN users in the
      // separate MFA-REQUIRED admin pool. The handler picks the pool by role.
      USER_POOL_ID: deps.userPool.userPoolId,
      ADMIN_USER_POOL_ID: deps.adminPool.userPoolId,
    },
  });
  deps.needsTable.grantReadWriteData(adminFn);
  deps.inventoryTable.grantReadWriteData(adminFn);
  deps.runsTable.grantReadWriteData(adminFn);
  adminFn.addToRolePolicy(new iam.PolicyStatement({
    actions: [
      'cognito-idp:AdminCreateUser', 'cognito-idp:AdminSetUserPassword',
      'cognito-idp:AdminAddUserToGroup', 'cognito-idp:AdminRemoveUserFromGroup',
      'cognito-idp:AdminUpdateUserAttributes', 'cognito-idp:AdminDeleteUserAttributes',
      'cognito-idp:AdminDeleteUser', 'cognito-idp:AdminGetUser',
      'cognito-idp:AdminListGroupsForUser', 'cognito-idp:ListUsers',
    ],
    // Both pools: main pool for operational roles, admin pool for ADMIN users.
    resources: [deps.userPool.userPoolArn, deps.adminPool.userPoolArn],
  }));
  const adminAlias = new lambda.Alias(stack, 'AdminFnAlias', { aliasName: 'live', version: adminFn.currentVersion });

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
  // The /admin routes are authorized ONLY by the admin pool, so a main-pool token can never reach
  // them regardless of its claims. The admin pool is MFA REQUIRED, so these tokens are MFA-authed.
  const adminAuthorizer = new apigw.CognitoUserPoolsAuthorizer(stack, 'AdminAuthz', {
    cognitoUserPools: [deps.adminPool],
  });
  const adminOpts = { authorizer: adminAuthorizer, authorizationType: apigw.AuthorizationType.COGNITO };
  const lastPermByAlias = new Map<string, lambda.CfnPermission>();
  class SerializedLambdaIntegration extends apigw.LambdaIntegration {
    private readonly aliasId: string;
    constructor(alias: lambda.Alias) {
      // allowTestInvoke: false halves API Gateway Lambda::Permission count; DependsOn chaining
      // prevents concurrent AddPermission/RemovePermission 409 conflicts on shared aliases.
      super(alias, { allowTestInvoke: false });
      this.aliasId = alias.node.id;
    }
    override bind(method: apigw.Method): apigw.IntegrationConfig {
      const cfg = super.bind(method);
      for (const child of method.node.children) {
        if (child instanceof lambda.CfnPermission) {
          const prev = lastPermByAlias.get(this.aliasId);
          if (prev) child.addDependency(prev);
          lastPermByAlias.set(this.aliasId, child);
        }
      }
      return cfg;
    }
  }
  const integ = (a: { alias: lambda.Alias }) => new SerializedLambdaIntegration(a.alias);

  // Run lifecycle (arch §7 state machine). Claim is the single-winner atomic bundle claim.
  const runs = api.root.addResource('runs');
  runs.addResource('claims').addMethod('POST', integ(claim), opts);           // VOLUNTEER
  runs.addResource('mine').addMethod('GET', integ(runsMine), opts);           // VOLUNTEER/LEAD (own runs)
  runs.addResource('active').addMethod('GET', integ(runsActive), opts);       // LEAD/ADMIN (in-flight runs)
  const runId = runs.addResource('{runId}');
  runId.addMethod('GET', integ(runGet), opts);                                // VOLUNTEER/LEAD (track)
  runId.addResource('pickup').addMethod('POST', integ(pickup), opts);         // LEAD
  runId.addResource('delivery').addMethod('POST', integ(delivery), opts);     // VOLUNTEER
  runId.addResource('redirect').addMethod('POST', integ(redirect), opts);     // VOLUNTEER (mid-route need change)
  runId.addResource('release').addMethod('POST', integ(release), opts);       // VOLUNTEER
  runId.addResource('return').addMethod('POST', integ(ret), opts);            // LEAD (bundle physically returned to point)

  // Demand + supply intake.
  const needsRes = api.root.addResource('needs');
  needsRes.addMethod('POST', integ(needs), opts);                             // SHELTER
  needsRes.addMethod('GET', integ(needsGet), opts);                           // SHELTER/LEAD (?shelterId)
  needsRes.addResource('open').addMethod('GET', integ(needsOpen), opts);      // VOLUNTEER/LEAD (org-wide board)
  const needId2 = needsRes.addResource('{needId}');
  needId2.addMethod('PATCH', integ(needsPatch), opts);                        // SHELTER (cancel own need)
  needId2.addResource('receipts').addMethod('POST', integ(needsReceipt), opts); // SHELTER (confirm received)
  const bundlesRes = api.root.addResource('bundles');
  bundlesRes.addMethod('POST', integ(inventory), opts);                       // LEAD (register supply)
  bundlesRes.addMethod('GET', integ(bundleBoard), opts);                      // VOLUNTEER / LEAD (available board)
  bundlesRes.addResource('{bundleId}').addResource('void').addMethod('POST', integ(inventory), opts); // LEAD (void AT_POINT bundle)
  api.root.addResource('points').addMethod('GET', integ(inventory), opts);    // LEAD / VOLUNTEER (org collection points)

  // Admin console: provision the tenant. Authorized by the admin pool (MFA REQUIRED) only; the
  // handler still re-checks the ADMIN group and pins orgId from the token.
  const adminInteg = new SerializedLambdaIntegration(adminAlias);
  const adminRes = api.root.addResource('admin');
  for (const name of ['shelters', 'points', 'users']) {
    const r = adminRes.addResource(name);
    r.addMethod('GET', adminInteg, adminOpts);
    r.addMethod('POST', adminInteg, adminOpts);
    if (name === 'users') {
      r.addMethod('PATCH', adminInteg, adminOpts);
      r.addMethod('DELETE', adminInteg, adminOpts);
    }
  }
  return { api, expireDlq };
}

import { Duration, Stack } from 'aws-cdk-lib';
import * as cognito from 'aws-cdk-lib/aws-cognito';
import * as lambda from 'aws-cdk-lib/aws-lambda';
import * as iam from 'aws-cdk-lib/aws-iam';

/**
 * ADMIN-MFA enforcement (the control deferred in amplify/auth/resource.ts).
 *
 * A Cognito pre-token-generation trigger (PreTokenGenLambda) strips the ADMIN group claim from the
 * issued tokens unless the signing-in user has a TOTP factor enrolled. Every /admin route is gated on
 * the ADMIN group claim, so an admin without MFA cannot exercise admin privileges. Fail-closed: if the
 * enrollment lookup errors, ADMIN is withheld.
 *
 * CYCLE SAFETY (cross-stack deploy-order): the pool's stack references this function (via
 * LambdaConfig.PreTokenGeneration), so this function's stack must NOT reference the pool back, or the
 * two stacks form a dependency cycle. Everything therefore avoids referencing the pool construct:
 *  - The function reads the pool id from the trigger EVENT, not an env var -> no function->pool ref.
 *  - AdminGetUser is granted on a userpool/* wildcard built from region/account tokens -> no pool ref.
 *  - The invoke permission's sourceArn is the same account/region userpool/* wildcard -> no pool ref.
 *    (Still scopes invocation to Cognito user pools in this account and region.)
 */
export function buildAdminMfaTrigger(stack: Stack, deps: {
  cfnUserPool: cognito.CfnUserPool;
}) {
  const ORG_JAR = 'services/org/target/org-1.0.0.jar';
  const fn = new lambda.Function(stack, 'PreTokenGenFn', {
    runtime: lambda.Runtime.JAVA_21,
    architecture: lambda.Architecture.ARM_64,
    memorySize: 512,
    timeout: Duration.seconds(10),
    handler: 'org.blanketrun.org.PreTokenGenLambda::handleRequest',
    code: lambda.Code.fromAsset(ORG_JAR),
  });

  const poolWildcard = `arn:aws:cognito-idp:${stack.region}:${stack.account}:userpool/*`;

  // Read-only MFA lookup. Wildcard resource (not the pool arn) so the function's role has no
  // dependency on the pool - which would pair with the pool->function trigger to form a stack cycle.
  fn.addToRolePolicy(new iam.PolicyStatement({
    actions: ['cognito-idp:AdminGetUser'],
    resources: [poolWildcard],
  }));

  // Let Cognito invoke the trigger. sourceArn is the account/region userpool/* wildcard (not the pool
  // arn) for the same cycle-avoidance reason; it still restricts the principal to this account's pools.
  fn.addPermission('CognitoInvoke', {
    principal: new iam.ServicePrincipal('cognito-idp.amazonaws.com'),
    sourceArn: poolWildcard,
  });

  // Attach as the pre-token-generation trigger. addPropertyOverride preserves any other LambdaConfig
  // Amplify may set. V1 trigger is sufficient - we only override group membership, not scopes.
  deps.cfnUserPool.addPropertyOverride('LambdaConfig.PreTokenGeneration', fn.functionArn);

  return { fn };
}

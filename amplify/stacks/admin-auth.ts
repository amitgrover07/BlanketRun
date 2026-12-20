import { Duration, RemovalPolicy, Stack } from 'aws-cdk-lib';
import * as cognito from 'aws-cdk-lib/aws-cognito';

/**
 * Separate Cognito user pool for ADMINISTRATORS, with MFA set to REQUIRED.
 *
 * Why a second pool: the main app pool (defineAuth) keeps MFA OPTIONAL so volunteers are not forced
 * into it. Cognito's MFA mode is pool-wide and cannot be made per-group, so admins - who can create
 * users and grant roles - live in their own pool where MFA is REQUIRED. Cognito then forces TOTP setup
 * at first sign-in and challenges for the second factor on every subsequent sign-in, so EVERY admin
 * session is provably MFA-authenticated. This closes the enrollment-window bypass that a single
 * OPTIONAL pool cannot (no pre-token trigger guessing required).
 *
 * All users in this pool are admins: they are placed in an ADMIN group so the issued ID token carries
 * cognito:groups=[ADMIN], which the API Gateway admin authorizer and AdminLambda already expect. The
 * app client cannot write tenant/approval attributes (writeAttributes = email only); those are set by
 * the provisioning flow (AdminLambda) via AdminUpdateUserAttributes.
 */
export function buildAdminPool(stack: Stack, isProd: boolean) {
  const adminPool = new cognito.UserPool(stack, 'AdminUserPool', {
    selfSignUpEnabled: false,                 // admins are only created by provisioning, never self-signup
    signInAliases: { email: true },
    mfa: cognito.Mfa.REQUIRED,                // the whole point: a second factor on every admin sign-in
    mfaSecondFactor: { sms: false, otp: true },
    accountRecovery: cognito.AccountRecovery.EMAIL_ONLY,
    standardAttributes: { email: { required: true, mutable: true } },
    customAttributes: {
      orgId: new cognito.StringAttribute({ mutable: true }),
      cityId: new cognito.StringAttribute({ mutable: true }),
      status: new cognito.StringAttribute({ mutable: true }),
    },
    passwordPolicy: {
      minLength: 8, requireLowercase: true, requireUppercase: true,
      requireDigits: true, requireSymbols: true,
      tempPasswordValidity: Duration.days(1),   // admin invite credential expires fast (short abuse window)
    },
    removalPolicy: isProd ? RemovalPolicy.RETAIN : RemovalPolicy.DESTROY,
  });

  new cognito.CfnUserPoolGroup(stack, 'AdminPoolGroupADMIN', {
    userPoolId: adminPool.userPoolId, groupName: 'ADMIN',
  });

  // SPA (public) client. May READ tenant/approval claims so the JWT carries them, but must NEVER write
  // them - the provisioning flow sets them. SRP auth; TOTP MFA is enforced at the pool level above.
  const adminClient = adminPool.addClient('AdminWebClient', {
    authFlows: { userSrp: true },
    readAttributes: new cognito.ClientAttributes()
      .withStandardAttributes({ email: true })
      .withCustomAttributes('orgId', 'cityId', 'status'),
    writeAttributes: new cognito.ClientAttributes()
      .withStandardAttributes({ email: true }),
  });

  return { adminPool, adminClient };
}

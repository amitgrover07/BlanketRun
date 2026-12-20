import { defineAuth } from '@aws-amplify/backend';

// Cognito user pool (ADR-009, impl-guide §4). Email sign-in for the pilot; phone OTP deferred (DLT).
// Tenant/approval attributes are mutable at the pool level so an admin can set them via
// AdminUpdateUserAttributes. The APP CLIENT is write-scoped away from them in backend.ts
// (cfnUserPoolClient.writeAttributes = ['email']) so a self-signed-up user cannot set their own
// org/city/status. Do not remove that restriction.
export const auth = defineAuth({
  loginWith: { email: true },
  groups: ['ADMIN', 'LEAD', 'SHELTER', 'VOLUNTEER'],
  userAttributes: {
    'custom:orgId': { dataType: 'String', mutable: true },
    'custom:cityId': { dataType: 'String', mutable: true },
    'custom:status': { dataType: 'String', mutable: true },
    // Admin-set binding of a SHELTER user to their shelter (object-level authz on /needs). App client
    // cannot write it (writeAttributes restricted to email in backend.ts), so no self-assignment.
    'custom:shelterId': { dataType: 'String', mutable: true },
  },
  // MFA is OPTIONAL (TOTP) pool-wide so volunteers are not forced into MFA. ADMIN-MFA IS ENFORCED
  // separately by a pre-token-generation trigger (PreTokenGenLambda, wired in amplify/backend.ts via
  // stacks/auth-trigger.ts) that withholds the ADMIN group claim unless the user has TOTP enrolled.
  // Since every /admin route is gated on the ADMIN claim, an admin without MFA cannot act. Do not
  // relax this. (REQUIRED mode is rejected — it would force MFA on volunteers.)
  multifactor: { mode: 'OPTIONAL', totp: true },
});

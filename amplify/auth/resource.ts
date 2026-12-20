import { defineAuth } from '@aws-amplify/backend';

// Cognito user pool (ADR-009, impl-guide §4). Email sign-in for the pilot; phone OTP deferred (DLT).
// Tenant/approval attributes are mutable at the pool level so an admin can set them via
// AdminUpdateUserAttributes. The APP CLIENT is write-scoped away from them in backend.ts
// (cfnUserPoolClient.writeAttributes = ['email']) so a self-signed-up user cannot set their own
// org/city/status. Do not remove that restriction.
// NOTE: ADMIN is deliberately NOT a group in this pool. Administrators live in a SEPARATE user pool
// with MFA REQUIRED (amplify/stacks/admin-auth.ts), so no token from this pool can ever carry an ADMIN
// claim and the /admin routes are authorized only by the admin pool. This pool holds the operational
// roles (LEAD/SHELTER/VOLUNTEER) and keeps MFA OPTIONAL so volunteers are not forced into it.
export const auth = defineAuth({
  loginWith: { email: true },
  groups: ['LEAD', 'SHELTER', 'VOLUNTEER'],
  userAttributes: {
    'custom:orgId': { dataType: 'String', mutable: true },
    'custom:cityId': { dataType: 'String', mutable: true },
    'custom:status': { dataType: 'String', mutable: true },
    // Admin-set binding of a SHELTER user to their shelter (object-level authz on /needs). App client
    // cannot write it (writeAttributes restricted to email in backend.ts), so no self-assignment.
    'custom:shelterId': { dataType: 'String', mutable: true },
  },
  // MFA is OPTIONAL (TOTP) here so volunteers are not forced into it. ADMIN-MFA is enforced in the
  // separate admin pool (MFA REQUIRED), not here - this pool has no ADMIN group at all.
  multifactor: { mode: 'OPTIONAL', totp: true },
});

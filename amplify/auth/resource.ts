import { defineAuth } from '@aws-amplify/backend';

// Cognito user pool (ADR-009, impl-guide §4). Email sign-in for the pilot; phone OTP deferred (DLT).
// Tenant/approval attributes are mutable only by admins (AdminUpdateUserAttributes); the app client
// is write-scoped away from them so a self-signed-up user cannot set their own org/city/status.
export const auth = defineAuth({
  loginWith: { email: true },
  groups: ['ADMIN', 'LEAD', 'SHELTER', 'VOLUNTEER'],
  userAttributes: {
    'custom:orgId': { dataType: 'String', mutable: true },
    'custom:cityId': { dataType: 'String', mutable: true },
    'custom:status': { dataType: 'String', mutable: true },
  },
  multifactor: { mode: 'OPTIONAL', totp: true },   // enforced for ADMIN in app logic
});

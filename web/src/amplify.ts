import { Amplify } from 'aws-amplify';
import { AppConfig } from './config';

// The app talks to two Cognito pools: the main pool (shelter/lead/volunteer) and a separate admin
// pool with MFA REQUIRED. Amplify is configured for one pool at a time; the chosen mode is persisted
// so a reload keeps the admin signed in against the admin pool.
export type AuthMode = 'main' | 'admin';
const KEY = 'br.authMode';

export function getMode(): AuthMode {
  return localStorage.getItem(KEY) === 'admin' ? 'admin' : 'main';
}
export function setMode(m: AuthMode) {
  localStorage.setItem(KEY, m);
}

/** Point Amplify Auth at the pool for the given mode. Falls back to main if the admin pool is absent. */
export function configureAuth(cfg: AppConfig, mode: AuthMode) {
  const useAdmin = mode === 'admin' && !!cfg.adminUserPoolId && !!cfg.adminUserPoolClientId;
  Amplify.configure({
    Auth: {
      Cognito: {
        userPoolId: useAdmin ? cfg.adminUserPoolId! : cfg.userPoolId,
        userPoolClientId: useAdmin ? cfg.adminUserPoolClientId! : cfg.userPoolClientId,
      },
    },
  });
}

/** Whether an admin pool is configured at all (controls showing the admin sign-in option). */
export const adminPoolAvailable = (cfg: AppConfig) =>
  !!cfg.adminUserPoolId && !!cfg.adminUserPoolClientId;

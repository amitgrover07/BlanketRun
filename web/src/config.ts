// Runtime config fetched from /config.json (written by the deploy script from amplify_outputs.json),
// so the same bundle works across sandboxes/environments with no rebuild.
export interface AppConfig {
  apiUrl: string;
  userPoolId: string;
  userPoolClientId: string;
  // Separate admin pool (MFA REQUIRED). Present once the backend with the admin pool is deployed.
  adminUserPoolId?: string;
  adminUserPoolClientId?: string;
  region: string;
}

let cached: AppConfig | null = null;

export async function loadConfig(): Promise<AppConfig> {
  if (cached) return cached;
  const res = await fetch('/config.json', { cache: 'no-store' });
  if (!res.ok) throw new Error(`config.json ${res.status}`);
  cached = (await res.json()) as AppConfig;
  return cached;
}

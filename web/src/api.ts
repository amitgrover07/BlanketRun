// Thin REST client. The Cognito ID token + API base come from runtime config (amplify_outputs.json
// on deploy); here they are injected so the app runs against a mock or a deployed API.
export interface ApiConfig { baseUrl: string; getToken: () => Promise<string | null> }

export function makeApi(cfg: ApiConfig) {
  async function call<T>(path: string, init: RequestInit = {}, idemKey?: string): Promise<T> {
    const token = await cfg.getToken();
    const res = await fetch(`${cfg.baseUrl.replace(/\/$/, '')}${path}`, {
      ...init,
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: token } : {}),
        ...(idemKey ? { 'Idempotency-Key': idemKey } : {}),
        ...init.headers,
      },
    });
    if (!res.ok) throw Object.assign(new Error('api'), { status: res.status, problem: await res.json().catch(() => ({})) });
    return res.json() as Promise<T>;
  }

  return {
    claim: (bundleId: string, needId: string) =>
      call('/runs/claims', { method: 'POST', body: JSON.stringify({ bundleId, needId, qtyMin: 0 }) },
        crypto.randomUUID()),
    myRuns: () => call('/runs/mine'),
  };
}

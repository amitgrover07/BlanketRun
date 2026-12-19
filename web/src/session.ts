import { fetchAuthSession } from 'aws-amplify/auth';

export interface UserInfo {
  sub: string;
  email?: string;
  groups: string[];
  orgId?: string;
  cityId?: string;
  status?: string;
  shelterId?: string;
}

/** Read identity + tenant claims from the Cognito ID token payload. */
export async function currentUser(): Promise<UserInfo | null> {
  const session = await fetchAuthSession();
  const payload = session.tokens?.idToken?.payload;
  if (!payload) return null;
  const groups = (payload['cognito:groups'] as string[] | undefined) ?? [];
  const str = (k: string) => (typeof payload[k] === 'string' ? (payload[k] as string) : undefined);
  return {
    sub: String(payload.sub),
    email: str('email'),
    groups,
    orgId: str('custom:orgId'),
    cityId: str('custom:cityId'),
    status: str('custom:status'),
    shelterId: str('custom:shelterId'),
  };
}

export const hasGroup = (u: UserInfo | null, g: string) => !!u?.groups.includes(g);

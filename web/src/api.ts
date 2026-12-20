import { fetchAuthSession } from 'aws-amplify/auth';
import { loadConfig } from './config';

export interface ApiError { status: number; code?: string; title?: string; message?: string; }

/** Authenticated fetch against the REST API using the Cognito ID token (carries groups + claims). */
export async function apiFetch<T = unknown>(
  path: string,
  init: { method?: string; body?: unknown } = {},
): Promise<T> {
  const cfg = await loadConfig();
  const session = await fetchAuthSession();
  const idToken = session.tokens?.idToken?.toString();
  if (!idToken) throw { status: 401, message: 'Not signed in' } as ApiError;

  const base = cfg.apiUrl.replace(/\/$/, '');
  const res = await fetch(base + path, {
    method: init.method ?? 'GET',
    headers: {
      Authorization: idToken,
      ...(init.body !== undefined ? { 'Content-Type': 'application/json' } : {}),
    },
    body: init.body !== undefined ? JSON.stringify(init.body) : undefined,
  });

  const text = await res.text();
  const data = text ? safeJson(text) : null;
  if (!res.ok) {
    const e = (data ?? {}) as Partial<ApiError>;
    throw { status: res.status, code: e.code, title: e.title, message: e.message ?? e.title ?? text } as ApiError;
  }
  return data as T;
}

function safeJson(t: string): unknown {
  try { return JSON.parse(t); } catch { return t; }
}

import { ReactNode } from 'react';
import { apiFetch } from './api';

export const ITEM_TYPES = ['BLANKET', 'JACKET', 'SWEATER', 'SHAWL', 'SOCKS', 'CAP', 'MAT', 'GLOVES'];
export const URGENCIES = ['TONIGHT', '48H', 'WEEK'];

/** A need from any read model (shelter board or org-wide open board). */
export interface Need {
  needId: string; itemType: string; size?: string; urgency: string;
  status?: string; shelterId?: string; requested?: number; received?: number;
  version?: number; createdAt?: string; updatedAt?: string;
}

/** A run from GET /runs/mine or GET /runs/{id}. */
export interface Run {
  runId: string; state?: string; bundleId?: string; needId?: string;
  qty?: number; leaseExpiresAt?: string; createdAt?: string; version?: number;
}

/** Coloured pill for a run state (green = terminal-good, amber = in-flight, grey = ended). */
export function StatePill({ s }: { s?: string }) {
  const good = s === 'DELIVERED';
  const ended = s === 'EXPIRED' || s === 'RELEASED' || s === 'AVAILABLE';
  const cls = good ? 'pill ok' : ended ? 'pill' : 'pill warn';
  return <span className={cls}>{s ?? '-'}</span>;
}

/** 1 = most urgent. Used for client-side sort of the shelter's own board. */
export function urgencyRank(u?: string): number {
  if (u === 'TONIGHT') return 1;
  if (u === '48H') return 2;
  return 3;
}

/** Sort open-needs: urgency first, then oldest-first (same order the GSI1 read model uses). */
export function sortNeeds(ns: Need[]): Need[] {
  return [...ns].sort((a, b) => {
    const r = urgencyRank(a.urgency) - urgencyRank(b.urgency);
    if (r !== 0) return r;
    return (a.createdAt ?? '').localeCompare(b.createdAt ?? '');
  });
}

/**
 * Extract an array from a list response. The API wraps collections under a
 * resource key (`{needs:[…]}`, `{bundles:[…]}`), so a bare `.items` lookup
 * silently yields []. Try the given keys, then the known resource keys.
 */
export function listFrom<T>(res: unknown, ...keys: string[]): T[] {
  if (Array.isArray(res)) return res as T[];
  const o = res as Record<string, unknown> | null;
  if (!o) return [];
  for (const k of [...keys, 'items', 'needs', 'bundles']) {
    if (Array.isArray(o[k])) return o[k] as T[];
  }
  return [];
}

/** GET /needs/open - org+city scoped, already urgency-then-time ordered by the backend. */
export async function fetchOpenNeeds(): Promise<Need[]> {
  return listFrom<Need>(await apiFetch('/needs/open'), 'needs');
}

export function UrgencyBadge({ u }: { u?: string }) {
  const cls = u === 'TONIGHT' ? 't1' : u === '48H' ? 't2' : 't3';
  return <span className={`urg ${cls}`}>{u ?? '-'}</span>;
}

export function StatTile({ n, label, tone }: { n: number | string; label: string; tone?: 'hot' | 'accent' }) {
  return (
    <div className={`tile${tone ? ' ' + tone : ''}`}>
      <div className="n">{n}</div>
      <div className="l">{label}</div>
    </div>
  );
}

export function Card({ title, sub, children }: { title: string; sub?: string; children: ReactNode }) {
  return (
    <div className="card">
      <h2>{title}</h2>
      {sub && <div className="sub">{sub}</div>}
      {children}
    </div>
  );
}

export function Msg({ m }: { m: { kind: 'ok' | 'err'; text: string } | null }) {
  if (!m) return null;
  return <div className={`msg ${m.kind}`}>{m.text}</div>;
}

export function errText(e: unknown): string {
  const x = e as { status?: number; code?: string; message?: string };
  if (x?.code) return `${x.status ?? ''} ${x.code}: ${x.message ?? ''}`.trim();
  return x?.message ?? String(e);
}

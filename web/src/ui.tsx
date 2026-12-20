import { ReactNode } from 'react';
import { apiFetch } from './api';

export const ITEM_TYPES = ['BLANKET', 'JACKET', 'SWEATER', 'SHAWL', 'SOCKS', 'CAP', 'MAT', 'GLOVES'];
export const URGENCIES = ['TONIGHT', '48H', 'WEEK'];

/** A need from any read model (shelter board or org-wide open board). */
export interface Need {
  needId: string; itemType: string; size?: string; urgency: string;
  status?: string; shelterId?: string; requested?: number; received?: number;
  pledged?: number; unclaimed?: number; pledgeStatus?: string;
  version?: number; createdAt?: string; updatedAt?: string;
}

/** An available supply bundle from GET /bundles. */
export interface Bundle {
  bundleId: string; pointId?: string; code?: string; itemsSummary?: string; itemTypes?: string; qtyTotal?: number;
}

/** A collection point from GET /points. */
export interface CollectionPoint {
  pointId: string; name?: string; pointCode?: string; cityId?: string;
}

/** A run from GET /runs/mine, GET /runs/active, or GET /runs/{id}. */
export interface Run {
  runId: string; state?: string; bundleId?: string; needId?: string;
  volunteerId?: string; volunteerEmail?: string;
  qty?: number; leaseExpiresAt?: string; createdAt?: string; version?: number;
  needStatus?: string; needItemType?: string; shelterId?: string;
  needRequested?: number; needRemaining?: number;
  pointId?: string; bundleCode?: string; itemsSummary?: string; itemTypes?: string;
}

/** Coloured pill for a run state (green = terminal-good, amber = in-flight, grey = ended). */
export function StatePill({ s }: { s?: string }) {
  const good = s === 'DELIVERED';
  const ended = s === 'EXPIRED' || s === 'RELEASED' || s === 'RETURNED' || s === 'AVAILABLE';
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

/** Items still outstanding on a need: requested - received, never below zero (over-receive = 0 left). */
export function remainingOf(n: Need): number {
  return Math.max(0, (n.requested ?? 0) - (n.received ?? 0));
}

/** Items not yet claimed by volunteers (requested - pledged - received). Falls back cleanly if unprojected. */
export function unclaimedOf(n: Need): number {
  if (n.unclaimed !== undefined) return Math.max(0, n.unclaimed);
  return Math.max(0, (n.requested ?? 0) - (n.received ?? 0) - (n.pledged ?? 0));
}

/** Compact 6-char suffix so identical-looking needs/bundles/runs are uniquely distinguishable at a glance. */
export function shortId(id?: string): string {
  if (!id) return '-';
  return '#' + id.slice(-6);
}

/** Short local date/time label for distinguishing duplicate requests. */
export function fmtShortTime(iso?: string): string {
  if (!iso) return '-';
  const d = new Date(iso);
  if (isNaN(d.getTime())) return '-';
  return d.toLocaleString(undefined, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' });
}

/** Check whether a bundle's projected itemTypes match a shelter need's itemType. */
export function bundleMatchesItem(itemTypes?: string, needItemType?: string): 'MATCH' | 'MISMATCH' | 'UNKNOWN' {
  if (!itemTypes || !needItemType) return 'UNKNOWN';
  const list = itemTypes.split(',').map((s) => s.trim().toUpperCase()).filter(Boolean);
  if (list.length === 0) return 'UNKNOWN';
  return list.includes(needItemType.trim().toUpperCase()) ? 'MATCH' : 'MISMATCH';
}

/** True when some but not all of the requested quantity has been received. */
export function isPartial(n: Need): boolean {
  const recv = n.received ?? 0;
  return recv > 0 && recv < (n.requested ?? 0);
}

// --- IST (Asia/Kolkata, fixed UTC+5:30, no DST) time rules for the TONIGHT urgency ---
const IST_OFFSET_MS = 5.5 * 60 * 60 * 1000;
/** A TONIGHT need can only be posted before this IST hour (so there is a healthy SLA to midnight). */
export const TONIGHT_CUTOFF_HOUR_IST = 16; // 4 PM IST

/** Read a Date's IST wall clock by shifting into IST and using the UTC* getters. */
function toIstParts(d: Date): Date { return new Date(d.getTime() + IST_OFFSET_MS); }

/** The instant of the next IST midnight (00:00) ending the IST calendar day that `d` falls in. */
export function endOfIstDay(d: Date): Date {
  const ist = toIstParts(d);
  const nextMidnightUtcWall = Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), ist.getUTCDate() + 1, 0, 0, 0, 0);
  return new Date(nextMidnightUtcWall - IST_OFFSET_MS);
}

/** The 4 PM IST cutoff instant for the IST day that `now` falls in. */
export function tonightCutoff(now: Date = new Date()): Date {
  const ist = toIstParts(now);
  const cutoffUtcWall = Date.UTC(ist.getUTCFullYear(), ist.getUTCMonth(), ist.getUTCDate(), TONIGHT_CUTOFF_HOUR_IST, 0, 0, 0);
  return new Date(cutoffUtcWall - IST_OFFSET_MS);
}

/** Whether a TONIGHT need may be posted right now (only before the 4 PM IST cutoff). */
export function canPostTonight(now: Date = new Date()): boolean {
  return now.getTime() < tonightCutoff(now).getTime();
}

/** Fixed-window hours for 48H / WEEK (TONIGHT uses the IST-midnight deadline instead). */
export function slaHours(u?: string): number {
  if (u === '48H') return 48;       // two days
  if (u === 'TONIGHT') return 24;   // nominal only; real deadline is IST midnight (endOfIstDay)
  return 24 * 7;                    // WEEK (default)
}

export type SlaState = 'OK' | 'SOON' | 'OVERDUE';

export interface Sla {
  state: SlaState;
  label: string;          // e.g. "2d left", "5h left", "1d over"
  deadline: Date | null;  // deadline instant, null when createdAt missing/bad
}

/** Short human duration, hours under 48 then days. */
function fmtDur(ms: number): string {
  const h = Math.round(ms / 3_600_000);
  if (h < 1) return `${Math.max(1, Math.round(ms / 60_000))}m`;
  if (h < 48) return `${h}h`;
  return `${Math.round(h / 24)}d`;
}

/**
 * Time-to-deadline for a need. TONIGHT is due at **IST midnight** of the day it was posted; 48H / WEEK
 * are createdAt + a fixed window. OVERDUE = past deadline (time surpassed). SOON = inside the last 25%
 * of the span (min 6h) - "expiring". `now` is injectable for testing.
 */
export function needSla(n: Need, now: Date = new Date()): Sla {
  if (!n.createdAt) return { state: 'OK', label: '-', deadline: null };
  const created = new Date(n.createdAt);
  if (isNaN(created.getTime())) return { state: 'OK', label: '-', deadline: null };
  const deadline = n.urgency === 'TONIGHT'
    ? endOfIstDay(created)
    : new Date(created.getTime() + slaHours(n.urgency) * 3_600_000);
  const spanMs = Math.max(1, deadline.getTime() - created.getTime());
  const msLeft = deadline.getTime() - now.getTime();
  if (msLeft < 0) return { state: 'OVERDUE', label: `${fmtDur(-msLeft)} over`, deadline };
  const soonMs = Math.max(spanMs * 0.25, 6 * 3_600_000);
  const state: SlaState = msLeft <= soonMs ? 'SOON' : 'OK';
  return { state, label: `${fmtDur(msLeft)} left`, deadline };
}

/** Age/expiry badge for an OPEN need. Red = time surpassed, amber = expiring soon. */
export function SlaBadge({ n }: { n: Need }) {
  const s = needSla(n);
  const title = s.deadline ? `Due ${s.deadline.toLocaleString()}` : '';
  if (s.state === 'OK') return <span className="sla ok" title={title}>{s.label}</span>;
  const cls = s.state === 'OVERDUE' ? 'overdue' : 'soon';
  const icon = s.state === 'OVERDUE' ? '\u26A0 ' : '\u23F3 ';
  return <span className={`sla ${cls}`} title={title}>{icon}{s.label}</span>;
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

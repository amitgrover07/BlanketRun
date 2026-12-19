import { ReactNode } from 'react';

export const ITEM_TYPES = ['BLANKET', 'JACKET', 'SWEATER', 'SHAWL', 'SOCKS', 'CAP', 'MAT', 'GLOVES'];
export const URGENCIES = ['TONIGHT', '48H', 'WEEK'];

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

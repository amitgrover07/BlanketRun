import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, fetchOpenNeeds, UrgencyBadge, Need } from './ui';

interface Bundle { bundleId: string; pointId?: string; qtyTotal?: number; }
interface ClaimResult { runId: string; state: string; leaseExpiresAt?: string; }

export default function VolunteerPanel({ user, onChange }: { user: UserInfo; onChange?: () => void }) {
  const [board, setBoard] = useState<Bundle[]>([]);
  const [needs, setNeeds] = useState<Need[]>([]);
  const [bundleId, setBundleId] = useState('');
  const [needId, setNeedId] = useState('');
  const [qtyMin, setQtyMin] = useState(0);
  const [run, setRun] = useState<ClaimResult | null>(null);
  const [trackRunId, setTrackRunId] = useState('');
  const [tracked, setTracked] = useState<Record<string, unknown> | null>(null);
  const [msg, setMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const refresh = useCallback(async () => {
    try {
      const [b, n] = await Promise.all([
        apiFetch<Bundle[] | { items: Bundle[] }>('/bundles'),
        fetchOpenNeeds(),
      ]);
      setBoard(Array.isArray(b) ? b : (b.items ?? []));
      setNeeds(n);
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
  }, []);

  useEffect(() => { refresh(); }, [refresh]);

  async function claim(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setMsg(null);
    try {
      const res = await apiFetch<ClaimResult>('/runs/claims', {
        method: 'POST',
        body: { bundleId, needId, qtyMin: Number(qtyMin) },
      });
      setRun(res); setTrackRunId(res.runId);
      setMsg({ kind: 'ok', text: `Claimed → run ${res.runId} (lease until ${res.leaseExpiresAt ?? '—'})` });
      setBundleId(''); setNeedId('');
      await refresh(); onChange?.();
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function act(path: string, label: string) {
    setBusy(true); setMsg(null);
    try {
      const res = await apiFetch<Record<string, unknown>>(path, { method: 'POST' });
      setMsg({ kind: 'ok', text: `${label}: ${JSON.stringify(res)}` });
      onChange?.();
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function track() {
    setMsg(null);
    try {
      const res = await apiFetch<Record<string, unknown>>(`/runs/${encodeURIComponent(trackRunId)}`);
      setTracked(res);
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
  }

  const selNeed = needs.find((n) => n.needId === needId);
  const selBundle = board.find((b) => b.bundleId === bundleId);

  return (
    <div className="grid">
      <Card title="Open needs" sub={`Org ${user.orgId ?? '—'} · sorted by urgency, then oldest first — click a row to select (no copying ids)`}>
        <button className="ghost sm" onClick={refresh}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th>Urgency</th><th>Item</th><th>Size</th><th>Req</th><th>Recv</th><th>Shelter</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={6} className="sub">No open needs right now.</td></tr>}
            {needs.map((n) => (
              <tr key={n.needId} className={`pick${n.needId === needId ? ' sel' : ''}`} onClick={() => setNeedId(n.needId)}>
                <td><UrgencyBadge u={n.urgency} /></td>
                <td>{n.itemType}</td><td>{n.size ?? '—'}</td>
                <td>{n.requested ?? '—'}</td><td>{n.received ?? 0}</td>
                <td className="mono">{n.shelterId ?? '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      <div className="grid two">
        <Card title="Available bundles" sub="Click a bundle to select it for your claim">
          <table>
            <thead><tr><th>Point</th><th>Qty</th><th>Bundle</th></tr></thead>
            <tbody>
              {board.length === 0 && <tr><td colSpan={3} className="sub">No available bundles yet.</td></tr>}
              {board.map((b) => (
                <tr key={b.bundleId} className={`pick${b.bundleId === bundleId ? ' sel' : ''}`} onClick={() => setBundleId(b.bundleId)}>
                  <td>{b.pointId ?? '—'}</td><td>{b.qtyTotal ?? '—'}</td>
                  <td className="mono">{b.bundleId}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>

        <Card title="Claim" sub="Single-winner claim of a bundle against an open need">
          <form onSubmit={claim}>
            <label>Selected bundle</label>
            <div className="pill">{selBundle ? `${selBundle.pointId ?? '—'} · ${selBundle.qtyTotal ?? '?'} units` : 'none — pick from the board'}</div>
            <label style={{ marginTop: 10 }}>Selected need</label>
            <div className="pill">{selNeed ? `${selNeed.urgency} · ${selNeed.itemType} · ${selNeed.requested ?? '?'}` : 'none — pick from open needs'}</div>
            <label style={{ marginTop: 10 }}>Qty min (0 = whole bundle)</label>
            <input type="number" min={0} value={qtyMin} onChange={(e) => setQtyMin(Number(e.target.value))} />
            <button className="row good" disabled={busy || !bundleId || !needId}>Claim</button>
          </form>
          <Msg m={msg} />
        </Card>
      </div>

      <Card title="My run" sub="Track · deliver · release">
        <div className="row-actions">
          <input value={trackRunId} onChange={(e) => setTrackRunId(e.target.value)} placeholder="run id (auto-filled after a claim)" style={{ maxWidth: 280 }} />
          <button className="ghost" onClick={track} disabled={!trackRunId}>Track</button>
          <button className="good" disabled={busy || !trackRunId}
            onClick={() => act(`/runs/${encodeURIComponent(trackRunId)}/delivery`, 'Delivered')}>Mark delivered</button>
          <button className="ghost" disabled={busy || !trackRunId}
            onClick={() => act(`/runs/${encodeURIComponent(trackRunId)}/release`, 'Released')}>Release</button>
        </div>
        {run && <p className="sub" style={{ marginTop: 10 }}>Last claim: <span className="mono">{run.runId}</span> — {run.state}</p>}
        {tracked && <pre className="mono" style={{ whiteSpace: 'pre-wrap', marginTop: 10 }}>{JSON.stringify(tracked, null, 2)}</pre>}
      </Card>
    </div>
  );
}

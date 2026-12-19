import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText } from './ui';

interface Bundle { bundleId: string; pointId?: string; qtyTotal?: number; }
interface ClaimResult { runId: string; state: string; leaseExpiresAt?: string; }

export default function VolunteerPanel({ user }: { user: UserInfo }) {
  const [board, setBoard] = useState<Bundle[]>([]);
  const [bundleId, setBundleId] = useState('');
  const [needId, setNeedId] = useState('');
  const [qtyMin, setQtyMin] = useState(0);
  const [run, setRun] = useState<ClaimResult | null>(null);
  const [trackRunId, setTrackRunId] = useState('');
  const [tracked, setTracked] = useState<Record<string, unknown> | null>(null);
  const [msg, setMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const refreshBoard = useCallback(async () => {
    try {
      const res = await apiFetch<Bundle[] | { items: Bundle[] }>('/bundles');
      setBoard(Array.isArray(res) ? res : (res.items ?? []));
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
  }, []);

  useEffect(() => { refreshBoard(); }, [refreshBoard]);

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
      await refreshBoard();
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function act(path: string, label: string) {
    setBusy(true); setMsg(null);
    try {
      const res = await apiFetch<Record<string, unknown>>(path, { method: 'POST' });
      setMsg({ kind: 'ok', text: `${label}: ${JSON.stringify(res)}` });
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

  return (
    <div className="grid two">
      <Card title="Available bundles" sub={`Volunteer · org ${user.orgId}`}>
        <button className="ghost" onClick={refreshBoard}>Refresh board</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th>bundleId</th><th>Point</th><th>Qty</th><th></th></tr></thead>
          <tbody>
            {board.length === 0 && <tr><td colSpan={4} className="sub">No available bundles (post one as LEAD, wait a few seconds).</td></tr>}
            {board.map((b) => (
              <tr key={b.bundleId}>
                <td className="mono">{b.bundleId}</td><td>{b.pointId ?? '—'}</td><td>{b.qtyTotal ?? '—'}</td>
                <td><button className="ghost" onClick={() => setBundleId(b.bundleId)}>Pick</button></td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      <div className="grid">
        <Card title="Claim a bundle" sub="Atomic single-winner claim against an open need">
          <form onSubmit={claim}>
            <label>Bundle id</label>
            <input value={bundleId} onChange={(e) => setBundleId(e.target.value)} placeholder="b_…" />
            <label>Need id</label>
            <input value={needId} onChange={(e) => setNeedId(e.target.value)} placeholder="need id from a shelter" />
            <label>Qty min (0 = whole bundle)</label>
            <input type="number" min={0} value={qtyMin} onChange={(e) => setQtyMin(Number(e.target.value))} />
            <button className="row good" disabled={busy || !bundleId || !needId}>Claim</button>
          </form>
          <Msg m={msg} />
        </Card>

        <Card title="My run" sub="Track · deliver · release">
          <div className="row-actions">
            <input value={trackRunId} onChange={(e) => setTrackRunId(e.target.value)} placeholder="run id" />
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
    </div>
  );
}

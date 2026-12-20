import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, fetchOpenNeeds, listFrom, UrgencyBadge, Need } from './ui';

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
      const [b, n] = await Promise.all([apiFetch('/bundles'), fetchOpenNeeds()]);
      setBoard(listFrom<Bundle>(b, 'bundles'));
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
      setMsg({ kind: 'ok', text: `Claimed. Run ${res.runId} (lease until ${res.leaseExpiresAt ?? '-'})` });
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
  const ready = !!bundleId && !!needId;

  return (
    <div className="grid">
      <Card title="Step 1 - Pick an open need"
        sub={`Org ${user.orgId ?? '-'} · sorted by urgency, then oldest first. Click a row to select it.`}>
        <button className="ghost sm" onClick={refresh}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th></th><th>Urgency</th><th>Item</th><th>Size</th><th>Req</th><th>Recv</th><th>Shelter</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={7} className="sub">No open needs right now.</td></tr>}
            {needs.map((n) => (
              <tr key={n.needId} className={`pick${n.needId === needId ? ' sel' : ''}`} onClick={() => setNeedId(n.needId)}>
                <td><span className="radio" /></td>
                <td><UrgencyBadge u={n.urgency} /></td>
                <td>{n.itemType}</td><td>{n.size ?? '-'}</td>
                <td>{n.requested ?? '-'}</td><td>{n.received ?? 0}</td>
                <td className="mono">{n.shelterId ?? '-'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      <div className="grid two">
        <Card title="Step 2 - Pick a supply bundle" sub="Click a bundle to match it to the need.">
          <table>
            <thead><tr><th></th><th>Point</th><th>Qty</th><th>Bundle</th></tr></thead>
            <tbody>
              {board.length === 0 && <tr><td colSpan={4} className="sub">No available bundles yet. A lead must register one.</td></tr>}
              {board.map((b) => (
                <tr key={b.bundleId} className={`pick${b.bundleId === bundleId ? ' sel' : ''}`} onClick={() => setBundleId(b.bundleId)}>
                  <td><span className="radio" /></td>
                  <td>{b.pointId ?? '-'}</td><td>{b.qtyTotal ?? '-'}</td>
                  <td className="mono">{b.bundleId}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>

        <Card title="Step 3 - Claim" sub="One winner per need. The lease holds your claim while you collect.">
          <form onSubmit={claim}>
            <label>Selected need</label>
            <div className="pill">{selNeed ? `${selNeed.urgency} · ${selNeed.itemType} · ${selNeed.requested ?? '?'} needed` : 'none yet - pick one above'}</div>
            <label style={{ marginTop: 10 }}>Selected bundle</label>
            <div className="pill">{selBundle ? `${selBundle.pointId ?? '-'} · ${selBundle.qtyTotal ?? '?'} units` : 'none yet - pick one on the left'}</div>
            <label style={{ marginTop: 10 }}>Qty min (0 = whole bundle)</label>
            <input type="number" min={0} value={qtyMin} onChange={(e) => setQtyMin(Number(e.target.value))} />
            <button className="row good" disabled={busy || !ready}>{busy ? 'Claiming...' : 'Claim'}</button>
            {!ready && <div className="hint">Select a need and a bundle to enable the claim.</div>}
          </form>
          <Msg m={msg} />
        </Card>
      </div>

      <Card title="My run" sub="Track · deliver · release. The run id fills in after you claim.">
        <div className="row-actions">
          <input value={trackRunId} onChange={(e) => setTrackRunId(e.target.value)} placeholder="run id" style={{ maxWidth: 280 }} />
          <button className="ghost" onClick={track} disabled={!trackRunId}>Track</button>
          <button className="good" disabled={busy || !trackRunId}
            onClick={() => act(`/runs/${encodeURIComponent(trackRunId)}/delivery`, 'Delivered')}>Mark delivered</button>
          <button className="ghost" disabled={busy || !trackRunId}
            onClick={() => act(`/runs/${encodeURIComponent(trackRunId)}/release`, 'Released')}>Release</button>
        </div>
        {run && <p className="sub" style={{ marginTop: 10 }}>Last claim: <span className="mono">{run.runId}</span> - {run.state}</p>}
        {tracked && <pre className="mono" style={{ whiteSpace: 'pre-wrap', marginTop: 10 }}>{JSON.stringify(tracked, null, 2)}</pre>}
      </Card>
    </div>
  );
}

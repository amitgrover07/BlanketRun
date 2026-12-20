import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, ITEM_TYPES, UrgencyBadge, SlaBadge, needSla, remainingOf, isPartial, StatePill, fetchOpenNeeds, listFrom, Need, Run, Bundle } from './ui';

export default function LeadPanel({ user, onChange }: { user: UserInfo; onChange?: () => void }) {
  // --- register a supply bundle ---
  const [pointId, setPointId] = useState('POINT1');
  const [itemType, setItemType] = useState('BLANKET');
  const [size, setSize] = useState('ADULT');
  const [qty, setQty] = useState(20);
  const [bundleMsg, setBundleMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // --- org-wide open needs (sorted by urgency, then time) & available bundles ---
  const [needs, setNeeds] = useState<Need[]>([]);
  const [bundles, setBundles] = useState<Bundle[]>([]);
  const [fromNeedId, setFromNeedId] = useState('');
  const [needsMsg, setNeedsMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // --- in-flight runs to confirm pickup ---
  const [runs, setRuns] = useState<Run[]>([]);
  const [runId, setRunId] = useState('');
  const [runMsg, setRunMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    setNeedsMsg(null);
    try {
      const [n, r, b] = await Promise.all([fetchOpenNeeds(), apiFetch('/runs/active'), apiFetch('/bundles')]);
      setNeeds(n);
      setRuns(listFrom<Run>(r, 'runs'));
      setBundles(listFrom<Bundle>(b, 'bundles'));
    } catch (e) { setNeedsMsg({ kind: 'err', text: errText(e) }); }
  }, []);

  useEffect(() => { load(); }, [load]);

  function pickNeed(n: Need) {
    setItemType(n.itemType);
    setSize(n.size ?? 'ADULT');
    if (n.requested && n.requested > 0) setQty(n.requested);
    setFromNeedId(n.needId);
    setBundleMsg(null);
  }

  const fromNeed = needs.find((n) => n.needId === fromNeedId);
  const selRun = runs.find((r) => r.runId === runId);
  const canPickup = selRun && selRun.state === 'CLAIMED';

  async function createBundle(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setBundleMsg(null);
    try {
      const res = await apiFetch<{ bundleId: string }>('/bundles', {
        method: 'POST',
        body: { pointId, lines: [{ itemType, size, qty: Number(qty) }] },
      });
      setBundleMsg({ kind: 'ok', text: `Bundle created: ${res.bundleId} - appears on the available board once projection catches up (~2s).` });
      setFromNeedId('');
      await load(); onChange?.();
      setTimeout(() => { load(); onChange?.(); }, 2500);
    } catch (e) { setBundleMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function runAction(label: string, suffix: string) {
    if (!runId) return;
    setBusy(true); setRunMsg(null);
    try {
      const res = await apiFetch<{ state?: string }>(`/runs/${encodeURIComponent(runId)}/${suffix}`, { method: 'POST' });
      setRunMsg({ kind: 'ok', text: `${label}. Run is now ${res.state ?? 'updated'}.` });
      await load(); onChange?.();
    } catch (e) { setRunMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  return (
    <div className="grid">
      <Card title="Step 1 - Pick an open need to supply"
        sub="Sorted by urgency, then oldest first. Click a row to pre-fill the bundle form below.">
        <button className="ghost sm" onClick={load}>Refresh</button>
        <Msg m={needsMsg} />
        <table style={{ marginTop: 12 }}>
          <thead><tr><th></th><th>Urgency</th><th>Age / SLA</th><th>Item</th><th>Size</th><th>Req</th><th>Recv</th><th>Remaining</th><th>Shelter</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={9} className="sub">No open needs right now.</td></tr>}
            {needs.map((n) => {
              const overdue = needSla(n).state === 'OVERDUE';
              return (
              <tr key={n.needId} className={`pick${n.needId === fromNeedId ? ' sel' : ''}${overdue ? ' row-overdue' : ''}`} onClick={() => pickNeed(n)}>
                <td><span className="radio" /></td>
                <td><UrgencyBadge u={n.urgency} /></td>
                <td><SlaBadge n={n} /></td>
                <td>{n.itemType}</td><td>{n.size ?? '-'}</td>
                <td>{n.requested ?? '-'}</td><td>{n.received ?? 0}</td>
                <td><span className={isPartial(n) ? 'rem partial' : 'rem'}>{remainingOf(n)}</span></td>
                <td className="mono">{n.shelterId ?? '-'}</td>
              </tr>
              );
            })}
          </tbody>
        </table>
      </Card>

      <Card title="Step 2 - Register a supply bundle" sub={`Lead · org ${user.orgId}`}>
        <form onSubmit={createBundle} className="grid two">
          <div>
            {fromNeed && (
              <div className="hint" style={{ marginTop: 0 }}>
                Pre-filled from need <b>{fromNeed.itemType} / {fromNeed.size ?? '-'}</b> ({fromNeed.urgency}). Adjust anything below.
              </div>
            )}
            <label>Collection point id</label>
            <input value={pointId} onChange={(e) => setPointId(e.target.value)} />
            <label>Item type</label>
            <select value={itemType} onChange={(e) => { setItemType(e.target.value); setFromNeedId(''); }}>
              {ITEM_TYPES.map((t) => <option key={t}>{t}</option>)}
            </select>
          </div>
          <div>
            <label>Size</label>
            <input value={size} onChange={(e) => { setSize(e.target.value); setFromNeedId(''); }} />
            <label>Quantity</label>
            <input type="number" min={1} max={1000} value={qty} onChange={(e) => setQty(Number(e.target.value))} />
            <button className="row" disabled={busy}>{busy ? 'Creating...' : 'Create bundle'}</button>
          </div>
        </form>
        <Msg m={bundleMsg} />
      </Card>

      <Card title="Available bundles at collection points" sub="Unclaimed supply currently ready for volunteer pickup.">
        <button className="ghost sm" onClick={load}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th>Point</th><th>Code</th><th>Items</th><th>Qty</th><th>Bundle</th></tr></thead>
          <tbody>
            {bundles.length === 0 && <tr><td colSpan={5} className="sub">No available bundles at collection points right now.</td></tr>}
            {bundles.map((b) => (
              <tr key={b.bundleId}>
                <td>{b.pointId ?? '-'}</td>
                <td className="mono">{b.code ?? '-'}</td>
                <td>{b.itemsSummary ?? '-'}</td>
                <td>{b.qtyTotal ?? '-'}</td>
                <td className="mono">{b.bundleId}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      <Card title="Step 3 - Confirm pickup" sub="In-flight runs in your org. Click a CLAIMED run, then confirm the volunteer has picked up the bundle.">
        <button className="ghost sm" onClick={load}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th></th><th>State</th><th>Shelter / Need</th><th>Need Status</th><th>Point / Bundle</th><th>Qty</th></tr></thead>
          <tbody>
            {runs.length === 0 && <tr><td colSpan={6} className="sub">No in-flight runs. They appear after a volunteer claims.</td></tr>}
            {runs.map((r) => {
              const needClosed = r.needStatus === 'CANCELLED' || r.needStatus === 'FULFILLED';
              return (
              <tr key={r.runId} className={`pick${r.runId === runId ? ' sel' : ''}`} onClick={() => setRunId(r.runId)}>
                <td><span className="radio" /></td>
                <td><StatePill s={r.state} /></td>
                <td>{r.needItemType ? `${r.needItemType} (${r.shelterId ?? '-'})` : <span className="mono">{r.needId ?? '-'}</span>}</td>
                <td><span className={`pill${needClosed ? ' warn' : ' ok'}`}>{r.needStatus ?? 'OPEN'}</span></td>
                <td>{r.pointId ? `${r.pointId}${r.bundleCode ? ` · ${r.bundleCode}` : ''}` : <span className="mono">{r.bundleId ?? '-'}</span>}</td>
                <td>{r.qty ?? '-'}</td>
              </tr>
              );
            })}
          </tbody>
        </table>
        {selRun && (selRun.needStatus === 'CANCELLED' || selRun.needStatus === 'FULFILLED') && (
          <div className="msg err" style={{ marginTop: 10 }}>
            Heads up: target need is <b>{selRun.needStatus}</b>. Have the volunteer release or redirect this run.
          </div>
        )}
        <div className="row-actions" style={{ marginTop: 10 }}>
          <span className="sub">Selected: {selRun ? <><span className="mono">{selRun.runId}</span> <StatePill s={selRun.state} /></> : 'none - pick a run above'}</span>
        </div>
        <div className="row-actions" style={{ marginTop: 8 }}>
          <button disabled={busy || !canPickup} onClick={() => runAction('Pickup confirmed', 'pickup')}>Confirm pickup</button>
        </div>
        <Msg m={runMsg} />
      </Card>
    </div>
  );
}

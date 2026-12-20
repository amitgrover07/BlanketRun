import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, ITEM_TYPES, UrgencyBadge, SlaBadge, needSla, unclaimedOf, shortId, fmtShortTime, isPartial, StatePill, fetchOpenNeeds, listFrom, Need, Run, Bundle, CollectionPoint } from './ui';

export default function LeadPanel({ user, onChange }: { user: UserInfo; onChange?: () => void }) {
  // --- register a supply bundle ---
  const [points, setPoints] = useState<CollectionPoint[]>([]);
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
      const [n, r, b, p] = await Promise.all([
        fetchOpenNeeds(),
        apiFetch('/runs/active'),
        apiFetch('/bundles'),
        apiFetch('/points').catch(() => ({ points: [] })),
      ]);
      setNeeds(n);
      setRuns(listFrom<Run>(r, 'runs'));
      setBundles(listFrom<Bundle>(b, 'bundles'));
      const pts = listFrom<CollectionPoint>(p, 'points');
      setPoints(pts);
      if (pts.length > 0 && !pts.some((pt) => pt.pointId === pointId)) {
        setPointId(pts[0].pointId);
      }
    } catch (e) { setNeedsMsg({ kind: 'err', text: errText(e) }); }
  }, [pointId]);

  useEffect(() => { load(); }, [load]);

  function pickNeed(n: Need) {
    setItemType(n.itemType);
    setSize(n.size ?? 'ADULT');
    const u = unclaimedOf(n);
    if (u > 0) setQty(u);
    else if (n.requested && n.requested > 0) setQty(n.requested);
    setFromNeedId(n.needId);
    setBundleMsg(null);
  }

  const fromNeed = needs.find((n) => n.needId === fromNeedId);
  const selRun = runs.find((r) => r.runId === runId);
  const canPickup = selRun && selRun.state === 'CLAIMED';
  const canReturn = selRun && (selRun.state === 'PICKED_UP' || selRun.state === 'REDIRECTED');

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

  async function voidBundle(b: Bundle) {
    if (!b.pointId) return;
    setBusy(true); setBundleMsg(null);
    try {
      await apiFetch(`/bundles/${encodeURIComponent(b.bundleId)}/void`, {
        method: 'POST',
        body: { pointId: b.pointId, reason: 'LEAD_VOID' },
      });
      setBundleMsg({ kind: 'ok', text: `Voided bundle ${b.code ?? shortId(b.bundleId)}. Removing from board (~2s)...` });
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
          <thead><tr><th></th><th>Urgency</th><th>Age / SLA</th><th>Need #</th><th>Item</th><th>Size</th><th>Req</th><th>Claimed</th><th>Recv</th><th>Unclaimed</th><th>Shelter</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={11} className="sub">No open needs right now.</td></tr>}
            {needs.map((n) => {
              const overdue = needSla(n).state === 'OVERDUE';
              const unclaim = unclaimedOf(n);
              return (
              <tr key={n.needId} className={`pick${n.needId === fromNeedId ? ' sel' : ''}${overdue ? ' row-overdue' : ''}`} onClick={() => pickNeed(n)}>
                <td><span className="radio" /></td>
                <td><UrgencyBadge u={n.urgency} /></td>
                <td><SlaBadge n={n} /></td>
                <td className="mono" title={n.needId}>
                  {shortId(n.needId)}
                  <div className="sub" style={{ fontSize: 11 }}>{fmtShortTime(n.createdAt)}</div>
                </td>
                <td>{n.itemType}</td><td>{n.size ?? '-'}</td>
                <td>{n.requested ?? '-'}</td><td>{n.pledged ?? 0}</td><td>{n.received ?? 0}</td>
                <td><span className={isPartial(n) ? 'rem partial' : 'rem'}>{unclaim}{unclaim === 0 ? ' (claimed)' : ''}</span></td>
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
                Pre-filled from need <b>{shortId(fromNeed.needId)}</b> ({fromNeed.shelterId} · <b>{fromNeed.itemType} / {fromNeed.size ?? '-'}</b> · {fromNeed.urgency}). Adjust anything below.
              </div>
            )}
            <label>Collection point</label>
            {points.length > 0 ? (
              <select value={pointId} onChange={(e) => setPointId(e.target.value)}>
                {points.map((p) => (
                  <option key={p.pointId} value={p.pointId}>
                    {p.pointId}{p.name ? ` — ${p.name}` : ''}{p.pointCode ? ` (${p.pointCode})` : ''}
                  </option>
                ))}
              </select>
            ) : (
              <input value={pointId} onChange={(e) => setPointId(e.target.value)} />
            )}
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
          <thead><tr><th>Point</th><th>Code</th><th>Items</th><th>Qty</th><th>Bundle #</th><th>Actions</th></tr></thead>
          <tbody>
            {bundles.length === 0 && <tr><td colSpan={6} className="sub">No available bundles at collection points right now.</td></tr>}
            {bundles.map((b) => (
              <tr key={b.bundleId}>
                <td>{b.pointId ?? '-'}</td>
                <td className="mono">{b.code ?? '-'}</td>
                <td>{b.itemsSummary ?? '-'}</td>
                <td>{b.qtyTotal ?? '-'}</td>
                <td className="mono" title={b.bundleId}>{shortId(b.bundleId)}</td>
                <td>
                  <button type="button" className="ghost sm" disabled={busy} onClick={() => voidBundle(b)}>Void</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      <Card title="Step 3 - Confirm pickup or return" sub="In-flight runs in your org. Confirm pickup when a volunteer collects a CLAIMED bundle, or Confirm return if a volunteer brings back an undeliverable PICKED_UP bundle.">
        <button className="ghost sm" onClick={load}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th></th><th>State</th><th>Need # · Shelter · Item</th><th>Need Status</th><th>Point · Code · Items</th><th>Volunteer</th><th>Qty</th></tr></thead>
          <tbody>
            {runs.length === 0 && <tr><td colSpan={7} className="sub">No in-flight runs. They appear after a volunteer claims.</td></tr>}
            {runs.map((r) => {
              const needClosed = r.needStatus === 'CANCELLED' || r.needStatus === 'FULFILLED';
              return (
              <tr key={r.runId} className={`pick${r.runId === runId ? ' sel' : ''}`} onClick={() => setRunId(r.runId)}>
                <td><span className="radio" /></td>
                <td><StatePill s={r.state} /></td>
                <td title={r.needId}>
                  <span className="mono">{shortId(r.needId)}</span> · {r.needItemType ? `${r.shelterId ?? '-'} · ${r.needItemType}` : '-'}
                </td>
                <td><span className={`pill${needClosed ? ' warn' : ' ok'}`}>{r.needStatus ?? 'OPEN'}</span></td>
                <td title={r.bundleId}>
                  {r.pointId ?? '-'}{r.bundleCode ? ` · ${r.bundleCode}` : ''}{r.itemsSummary ? ` · ${r.itemsSummary}` : ''}
                </td>
                <td className="sub" title={r.volunteerId}>{r.volunteerEmail ?? shortId(r.volunteerId)}</td>
                <td>{r.qty ?? '-'}</td>
              </tr>
              );
            })}
          </tbody>
        </table>
        {selRun && (selRun.needStatus === 'CANCELLED' || selRun.needStatus === 'FULFILLED') && (
          <div className="msg err" style={{ marginTop: 10 }}>
            Heads up: target need is <b>{selRun.needStatus}</b>. Have the volunteer release or redirect this run, or click <b>Confirm return to point</b> if they physically returned the bundle.
          </div>
        )}
        <div className="row-actions" style={{ marginTop: 10 }}>
          <span className="sub">Selected: {selRun ? <><span className="mono">{shortId(selRun.runId)}</span> <StatePill s={selRun.state} /> · {selRun.bundleCode ?? shortId(selRun.bundleId)}</> : 'none - pick a run above'}</span>
        </div>
        <div className="row-actions" style={{ marginTop: 8 }}>
          <button disabled={busy || !canPickup} onClick={() => runAction('Pickup confirmed', 'pickup')}>Confirm pickup</button>
          <button className="ghost" disabled={busy || !canReturn} onClick={() => runAction('Returned to collection point (bundle available again)', 'return')}>Confirm return to point</button>
          {selRun && selRun.state !== 'CLAIMED' && (
            <span className="sub">Already {selRun.state} — volunteer can deliver, redirect, or return it to the point.</span>
          )}
        </div>
        <Msg m={runMsg} />
      </Card>
    </div>
  );
}

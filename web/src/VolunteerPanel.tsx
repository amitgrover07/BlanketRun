import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, fetchOpenNeeds, listFrom, UrgencyBadge, SlaBadge, needSla, remainingOf, isPartial, StatePill, Need, Run, Bundle } from './ui';

export default function VolunteerPanel({ user, onChange }: { user: UserInfo; onChange?: () => void }) {
  const [board, setBoard] = useState<Bundle[]>([]);
  const [needs, setNeeds] = useState<Need[]>([]);
  const [runs, setRuns] = useState<Run[]>([]);
  const [bundleId, setBundleId] = useState('');
  const [needId, setNeedId] = useState('');
  const [qtyMin, setQtyMin] = useState(0);
  const [runId, setRunId] = useState('');          // currently selected run
  const [redirectOpen, setRedirectOpen] = useState(false);
  const [redirectNeedId, setRedirectNeedId] = useState('');
  const [claimMsg, setClaimMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [runMsg, setRunMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const refresh = useCallback(async () => {
    try {
      const [b, n, r] = await Promise.all([apiFetch('/bundles'), fetchOpenNeeds(), apiFetch('/runs/mine')]);
      setBoard(listFrom<Bundle>(b, 'bundles'));
      setNeeds(n);
      setRuns(listFrom<Run>(r, 'runs'));
    } catch (e) { setClaimMsg({ kind: 'err', text: errText(e) }); }
  }, []);

  useEffect(() => { refresh(); }, [refresh]);

  async function claim(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setClaimMsg(null);
    try {
      const res = await apiFetch<Run>('/runs/claims', {
        method: 'POST',
        body: { bundleId, needId, qtyMin: Number(qtyMin) },
      });
      setRunId(res.runId);
      setClaimMsg({ kind: 'ok', text: `Claimed. See it under My runs below (lease until ${res.leaseExpiresAt ?? '-'}).` });
      setBundleId(''); setNeedId('');
      await refresh(); onChange?.();
    } catch (e) { setClaimMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function act(label: string, suffix: string) {
    if (!runId) return;
    setBusy(true); setRunMsg(null);
    try {
      const res = await apiFetch<{ state?: string }>(`/runs/${encodeURIComponent(runId)}/${suffix}`, { method: 'POST' });
      setRunMsg({ kind: 'ok', text: `${label}. Run is now ${res.state ?? 'updated'}.` });
      await refresh(); onChange?.();
    } catch (e) { setRunMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  // Redirect a picked-up run to a different open need. The whole bundle moves (qtyMin 0); the backend
  // rejects a partial redirect. Only valid while the run is PICKED_UP.
  async function redirect(e: React.FormEvent) {
    e.preventDefault();
    if (!runId || !redirectNeedId) return;
    setBusy(true); setRunMsg(null);
    try {
      const res = await apiFetch<{ state?: string; needId?: string }>(
        `/runs/${encodeURIComponent(runId)}/redirect`,
        { method: 'POST', body: { newNeedId: redirectNeedId, qtyMin: 0 } },
      );
      setRunMsg({ kind: 'ok', text: `Redirected to need ${res.needId ?? redirectNeedId}. Run is now ${res.state ?? 'REDIRECTED'}.` });
      setRedirectOpen(false); setRedirectNeedId('');
      await refresh(); onChange?.();
    } catch (e) { setRunMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  const selNeed = needs.find((n) => n.needId === needId);
  const selBundle = board.find((b) => b.bundleId === bundleId);
  const selRun = runs.find((r) => r.runId === runId);
  const ready = !!bundleId && !!needId;
  // Delivery is only valid AFTER the lead confirms pickup: backend allows PICKED_UP or REDIRECTED
  // only (DeliveryService). Release is only valid while CLAIMED (before physical handover).
  // Redirect is valid while PICKED_UP or REDIRECTED (in case a second need changes mid-route).
  const canDeliver = selRun && ['PICKED_UP', 'REDIRECTED'].includes(selRun.state ?? '');
  const canRelease = selRun?.state === 'CLAIMED';
  const canRedirect = selRun && ['PICKED_UP', 'REDIRECTED'].includes(selRun.state ?? '');
  const awaitingPickup = selRun?.state === 'CLAIMED';  // claimed but lead hasn't confirmed pickup yet
  const inFlight = selRun && ['CLAIMED', 'PICKED_UP', 'REDIRECTED'].includes(selRun.state ?? '');
  const needChangedMidRoute = Boolean(inFlight && (selRun.needStatus === 'CANCELLED' || selRun.needStatus === 'FULFILLED'));
  const redirectTargets = needs.filter((n) => n.needId !== selRun?.needId);
  const selNeedRem = selNeed ? remainingOf(selNeed) : 0;
  const bundleExceedsRemaining = Boolean(selNeed && selBundle && qtyMin === 0 && (selBundle.qtyTotal ?? 0) > selNeedRem && selNeedRem > 0);

  return (
    <div className="grid">
      <Card title="Step 1 - Pick an open need"
        sub={`Org ${user.orgId ?? '-'} · sorted by urgency, then oldest first. Click a row to select it.`}>
        <button className="ghost sm" onClick={refresh}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th></th><th>Urgency</th><th>Age / SLA</th><th>Item</th><th>Size</th><th>Req</th><th>Recv</th><th>Remaining</th><th>Shelter</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={9} className="sub">No open needs right now.</td></tr>}
            {needs.map((n) => {
              const overdue = needSla(n).state === 'OVERDUE';
              return (
              <tr key={n.needId} className={`pick${n.needId === needId ? ' sel' : ''}${overdue ? ' row-overdue' : ''}`} onClick={() => setNeedId(n.needId)}>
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

      <div className="grid two">
        <Card title="Step 2 - Pick a supply bundle" sub="Click a bundle to match it to the need.">
          <table>
            <thead><tr><th></th><th>Point</th><th>Code</th><th>Items</th><th>Qty</th><th>Bundle</th></tr></thead>
            <tbody>
              {board.length === 0 && <tr><td colSpan={6} className="sub">No available bundles yet. A lead must register one.</td></tr>}
              {board.map((b) => (
                <tr key={b.bundleId} className={`pick${b.bundleId === bundleId ? ' sel' : ''}`} onClick={() => setBundleId(b.bundleId)}>
                  <td><span className="radio" /></td>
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

        <Card title="Step 3 - Claim" sub="One winner per need. The lease holds your claim while you collect.">
          <form onSubmit={claim}>
            <label>Selected need</label>
            <div className="pill">{selNeed ? `${selNeed.urgency} · ${selNeed.itemType} · ${remainingOf(selNeed)} left (${selNeed.shelterId ?? '-'})` : 'none yet - pick one above'}</div>
            <label style={{ marginTop: 10 }}>Selected bundle</label>
            <div className="pill">{selBundle ? `${selBundle.pointId ?? '-'} · ${selBundle.itemsSummary ?? selBundle.bundleId} · ${selBundle.qtyTotal ?? '?'} units` : 'none yet - pick one on the left'}</div>
            <label style={{ marginTop: 10 }}>Qty min (0 = whole bundle)</label>
            <div className="row-actions">
              <input type="number" min={0} value={qtyMin} onChange={(e) => setQtyMin(Number(e.target.value))} />
              {bundleExceedsRemaining && (
                <button type="button" className="ghost sm" onClick={() => setQtyMin(selNeedRem)}>
                  Match remaining ({selNeedRem})
                </button>
              )}
            </div>
            {bundleExceedsRemaining && (
              <div className="hint">This bundle ({selBundle?.qtyTotal}) is larger than the need's remaining ({selNeedRem}). Click "Match remaining ({selNeedRem})" above to avoid a conflict.</div>
            )}
            <button className="row good" disabled={busy || !ready}>{busy ? 'Claiming...' : 'Claim'}</button>
            {!ready && <div className="hint">Select a need and a bundle to enable the claim.</div>}
          </form>
          <Msg m={claimMsg} />
        </Card>
      </div>

      <Card title="My runs" sub="Your claims, newest first. Click one, then release it - or, once the lead confirms pickup, deliver or redirect it.">
        <button className="ghost sm" onClick={refresh}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th></th><th>State</th><th>Shelter / Need</th><th>Need Status</th><th>Point / Bundle</th><th>Qty</th><th>Lease until</th></tr></thead>
          <tbody>
            {runs.length === 0 && <tr><td colSpan={7} className="sub">No runs yet. Claim a bundle above.</td></tr>}
            {runs.map((r) => {
              const closedMidRoute = ['CLAIMED', 'PICKED_UP', 'REDIRECTED'].includes(r.state ?? '')
                && (r.needStatus === 'CANCELLED' || r.needStatus === 'FULFILLED');
              return (
              <tr key={r.runId} className={`pick${r.runId === runId ? ' sel' : ''}`} onClick={() => setRunId(r.runId)}>
                <td><span className="radio" /></td>
                <td><StatePill s={r.state} /></td>
                <td>{r.needItemType ? `${r.needItemType} (${r.shelterId ?? '-'})` : <span className="mono">{r.needId ?? '-'}</span>}</td>
                <td><span className={`pill${closedMidRoute ? ' warn' : r.needStatus === 'OPEN' ? ' ok' : ''}`}>{r.needStatus ?? '-'}</span></td>
                <td>{r.pointId ? `${r.pointId}${r.itemsSummary ? ` · ${r.itemsSummary}` : ''}` : <span className="mono">{r.bundleId ?? '-'}</span>}</td>
                <td>{r.qty ?? '-'}</td>
                <td className="sub">{r.leaseExpiresAt ? new Date(r.leaseExpiresAt).toLocaleString() : '-'}</td>
              </tr>
              );
            })}
          </tbody>
        </table>
        {needChangedMidRoute && selRun && (
          <div className="msg err" style={{ marginTop: 10 }}>
            Shelter need changed mid-route (<b>{selRun.needStatus}</b>).{' '}
            {canRelease
              ? 'Click Release below so this bundle becomes available for another shelter.'
              : 'Click Redirect below to deliver this bundle to another open shelter need.'}
          </div>
        )}
        <div className="row-actions" style={{ marginTop: 12 }}>
          <span className="sub">Selected: {selRun ? <><span className="mono">{selRun.runId}</span> <StatePill s={selRun.state} /></> : 'none - pick a run above'}</span>
        </div>
        <div className="row-actions" style={{ marginTop: 8 }}>
          <button className="good" disabled={busy || !canDeliver} onClick={() => act('Delivered', 'delivery')}>Mark delivered</button>
          <button className="ghost" disabled={busy || !canRelease} onClick={() => act('Released', 'release')}>Release</button>
          <button className="ghost" disabled={busy || !canRedirect}
            onClick={() => { setRunMsg(null); setRedirectNeedId(''); setRedirectOpen((o) => !o); }}>
            {redirectOpen ? 'Cancel redirect' : 'Redirect'}
          </button>
        </div>
        {awaitingPickup && (
          <div className="hint" style={{ marginTop: 8 }}>
            Waiting for the <b>lead to confirm pickup</b>. You can <b>Mark delivered</b> only after the run
            reaches <b>PICKED_UP</b> (or REDIRECTED). Until then you can only <b>Release</b> it.
          </div>
        )}
        {redirectOpen && canRedirect && (
          <form onSubmit={redirect} style={{ marginTop: 10 }}>
            <div className="hint">Carry this picked-up bundle to a different open need instead. The whole
              bundle moves (partial redirect is not supported).</div>
            <label>New need</label>
            <select value={redirectNeedId} onChange={(e) => setRedirectNeedId(e.target.value)} required>
              <option value="">Select a need...</option>
              {redirectTargets.map((n) => {
                const rem = remainingOf(n);
                const tooSmall = rem < (selRun?.qty ?? 1);
                return (
                <option key={n.needId} value={n.needId} disabled={tooSmall}>
                  {n.urgency} · {n.itemType} · {n.size ?? '-'} · {rem} left · {n.shelterId ?? '-'}{tooSmall ? ' (too small for bundle)' : ''}
                </option>
                );
              })}
            </select>
            <button className="row" disabled={busy || !redirectNeedId}>{busy ? 'Redirecting...' : 'Confirm redirect'}</button>
            {redirectTargets.length === 0 && <div className="hint">No other open need to redirect to right now.</div>}
          </form>
        )}
        <Msg m={runMsg} />
      </Card>
    </div>
  );
}

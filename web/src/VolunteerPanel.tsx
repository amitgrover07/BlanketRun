import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, fetchOpenNeeds, listFrom, UrgencyBadge, SlaBadge, needSla, unclaimedOf, shortId, fmtShortTime, bundleMatchesItem, isPartial, StatePill, Need, Run, Bundle } from './ui';

export default function VolunteerPanel({ user, onChange }: { user: UserInfo; onChange?: () => void }) {
  const [board, setBoard] = useState<Bundle[]>([]);
  const [needs, setNeeds] = useState<Need[]>([]);
  const [runs, setRuns] = useState<Run[]>([]);
  const [bundleId, setBundleId] = useState('');
  const [needId, setNeedId] = useState('');
  const [qtyMin, setQtyMin] = useState(0);
  const [matchOnly, setMatchOnly] = useState(true);
  const [activeOnly, setActiveOnly] = useState(false);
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
  // Delivery is only valid AFTER the lead confirms pickup AND when the need wasn't cancelled:
  // backend blocks CLAIMED (NOT_DELIVERABLE) and CANCELLED needs (NEED_CANCELLED).
  // Release is only valid while CLAIMED (before physical handover).
  // Redirect is valid while PICKED_UP or REDIRECTED (in case a second need changes mid-route).
  const canDeliver = selRun && ['PICKED_UP', 'REDIRECTED'].includes(selRun.state ?? '') && selRun.needStatus !== 'CANCELLED';
  const canRelease = selRun?.state === 'CLAIMED';
  const canRedirect = selRun && ['PICKED_UP', 'REDIRECTED'].includes(selRun.state ?? '');
  const awaitingPickup = selRun?.state === 'CLAIMED';  // claimed but lead hasn't confirmed pickup yet
  const inFlight = selRun && ['CLAIMED', 'PICKED_UP', 'REDIRECTED'].includes(selRun.state ?? '');
  const needChangedMidRoute = Boolean(inFlight && (selRun.needStatus === 'CANCELLED' || selRun.needStatus === 'FULFILLED'));
  const redirectTargets = needs.filter((n) => n.needId !== selRun?.needId);
  const eligibleRedirectTargets = redirectTargets.filter((n) =>
    unclaimedOf(n) >= (selRun?.qty ?? 1) && bundleMatchesItem(selRun?.itemTypes, n.itemType) !== 'MISMATCH');
  const selNeedUnclaimed = selNeed ? unclaimedOf(selNeed) : 0;
  const needAlreadyClaimed = Boolean(selNeed && selNeedUnclaimed <= 0);
  const isItemMismatch = Boolean(selNeed && selBundle && bundleMatchesItem(selBundle.itemTypes, selNeed.itemType) === 'MISMATCH');
  const bundleExceedsRemaining = Boolean(selNeed && selBundle && qtyMin === 0 && (selBundle.qtyTotal ?? 0) > selNeedUnclaimed && selNeedUnclaimed > 0);
  const visibleBoard = (selNeed && matchOnly)
    ? board.filter((b) => bundleMatchesItem(b.itemTypes, selNeed.itemType) === 'MATCH')
    : board;
  const hiddenBoardCount = board.length - visibleBoard.length;
  const activeRunStates = new Set(['CLAIMED', 'PICKED_UP', 'REDIRECTED']);
  const sortedRuns = [...runs].sort((a, b) => {
    const aa = activeRunStates.has(a.state ?? '') ? 0 : 1;
    const bb = activeRunStates.has(b.state ?? '') ? 0 : 1;
    if (aa !== bb) return aa - bb;
    return (b.createdAt ?? '').localeCompare(a.createdAt ?? '');
  });
  const visibleRuns = activeOnly ? sortedRuns.filter((r) => activeRunStates.has(r.state ?? '')) : sortedRuns;
  const affectedRuns = sortedRuns.filter((r) =>
    activeRunStates.has(r.state ?? '') && (r.needStatus === 'CANCELLED' || r.needStatus === 'FULFILLED'));

  return (
    <div className="grid">
      <Card title="Step 1 - Pick an open need"
        sub={`Org ${user.orgId ?? '-'} · sorted by urgency, then oldest first. Click a row to select it.`}>
        <button className="ghost sm" onClick={refresh}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th></th><th>Urgency</th><th>Age / SLA</th><th>Need #</th><th>Item</th><th>Size</th><th>Req</th><th>Claimed</th><th>Recv</th><th>Unclaimed</th><th>Shelter</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={11} className="sub">No open needs right now.</td></tr>}
            {needs.map((n) => {
              const overdue = needSla(n).state === 'OVERDUE';
              const unclaim = unclaimedOf(n);
              const fullyClaimed = unclaim === 0;
              return (
              <tr key={n.needId}
                className={`pick${n.needId === needId ? ' sel' : ''}${overdue ? ' row-overdue' : ''}`}
                style={fullyClaimed ? { opacity: 0.62 } : undefined}
                onClick={() => { setNeedId(n.needId); setQtyMin(0); }}>
                <td><span className="radio" /></td>
                <td><UrgencyBadge u={n.urgency} /></td>
                <td><SlaBadge n={n} /></td>
                <td className="mono" title={n.needId}>
                  {shortId(n.needId)}
                  <div className="sub" style={{ fontSize: 11 }}>{fmtShortTime(n.createdAt)}</div>
                </td>
                <td>{n.itemType}</td><td>{n.size ?? '-'}</td>
                <td>{n.requested ?? '-'}</td><td>{n.pledged ?? 0}</td><td>{n.received ?? 0}</td>
                <td>{fullyClaimed
                  ? <span className="pill">0 · in transit</span>
                  : <span className={isPartial(n) ? 'rem partial' : 'rem'}>{unclaim}</span>}</td>
                <td className="mono">{n.shelterId ?? '-'}</td>
              </tr>
              );
            })}
          </tbody>
        </table>
      </Card>

      <div className="grid two">
        <Card title="Step 2 - Pick a supply bundle" sub={selNeed ? `Filtered to bundles matching ${selNeed.itemType} (${shortId(selNeed.needId)}).` : 'Pick a need above first, then click a matching bundle.'}>
          {selNeed && (
            <label style={{ display: 'flex', alignItems: 'center', gap: 8, marginBottom: 10, cursor: 'pointer', fontWeight: 500 }}>
              <input type="checkbox" style={{ width: 'auto' }} checked={matchOnly} onChange={(e) => setMatchOnly(e.target.checked)} />
              <span>Show only matching <b>{selNeed.itemType}</b> bundles{hiddenBoardCount > 0 ? ` (${hiddenBoardCount} other/legacy hidden)` : ''}</span>
            </label>
          )}
          <table>
            <thead><tr><th></th><th>Point</th><th>Code</th><th>Items</th><th>Fit</th><th>Qty</th><th>Bundle #</th></tr></thead>
            <tbody>
              {visibleBoard.length === 0 && (
                <tr><td colSpan={7} className="sub">
                  {board.length === 0
                    ? 'No available bundles yet. A lead must register one.'
                    : `No matching ${selNeed?.itemType ?? ''} bundles right now. Uncheck the filter above to view all ${board.length} bundle(s).`}
                </td></tr>
              )}
              {visibleBoard.map((b) => {
                const fit = bundleMatchesItem(b.itemTypes, selNeed?.itemType);
                return (
                <tr key={b.bundleId}
                  className={`pick${b.bundleId === bundleId ? ' sel' : ''}`}
                  style={fit === 'MISMATCH' ? { opacity: 0.65 } : undefined}
                  onClick={() => setBundleId(b.bundleId)}>
                  <td><span className="radio" /></td>
                  <td>{b.pointId ?? '-'}</td>
                  <td className="mono">{b.code ?? '-'}</td>
                  <td>{b.itemsSummary ?? '-'}</td>
                  <td>
                    {!selNeed ? <span className="sub">-</span>
                      : fit === 'MATCH' ? <span className="pill ok">Match</span>
                      : fit === 'MISMATCH' ? <span className="pill warn">Wrong item</span>
                      : <span className="pill">Legacy</span>}
                  </td>
                  <td>{b.qtyTotal ?? '-'}</td>
                  <td className="mono" title={b.bundleId}>{shortId(b.bundleId)}</td>
                </tr>
                );
              })}
            </tbody>
          </table>
        </Card>

        <Card title="Step 3 - Claim" sub="One winner per need. The lease holds your claim while you collect.">
          <form onSubmit={claim}>
            <label>Selected need</label>
            <div className="pill">{selNeed ? `${shortId(selNeed.needId)} · ${selNeed.urgency} · ${selNeed.itemType} · ${selNeedUnclaimed} unclaimed (${selNeed.shelterId ?? '-'})` : 'none yet - pick one above'}</div>
            <label style={{ marginTop: 10 }}>Selected bundle</label>
            <div className="pill">{selBundle ? `${selBundle.pointId ?? '-'}${selBundle.code ? ` · ${selBundle.code}` : ''} · ${selBundle.itemsSummary ?? shortId(selBundle.bundleId)} · ${selBundle.qtyTotal ?? '?'} units` : 'none yet - pick one on the left'}</div>
            <label style={{ marginTop: 10 }}>Qty min (0 = whole bundle)</label>
            <div className="row-actions">
              <input type="number" min={0} value={qtyMin} onChange={(e) => setQtyMin(Number(e.target.value))} />
              {bundleExceedsRemaining && (
                <button type="button" className="ghost sm" onClick={() => setQtyMin(selNeedUnclaimed)}>
                  Match remaining ({selNeedUnclaimed})
                </button>
              )}
            </div>
            {needAlreadyClaimed && (
              <div className="msg err">Need {shortId(selNeed?.needId)} is already 100% claimed and in transit (0 unclaimed). Pick another open need.</div>
            )}
            {isItemMismatch && (
              <div className="msg err">
                Item mismatch: need {shortId(selNeed?.needId)} requests <b>{selNeed?.itemType}</b>, but bundle {selBundle?.code ?? shortId(selBundle?.bundleId)} contains <b>{selBundle?.itemsSummary ?? selBundle?.itemTypes}</b>.
              </div>
            )}
            {bundleExceedsRemaining && (
              <div className="hint">This bundle ({selBundle?.qtyTotal}) is larger than the need's unclaimed count ({selNeedUnclaimed}). Click "Match remaining ({selNeedUnclaimed})" above to avoid a conflict.</div>
            )}
            <button className="row good" disabled={busy || !ready || isItemMismatch || needAlreadyClaimed}>{busy ? 'Claiming...' : 'Claim'}</button>
            {!ready && <div className="hint">Select a need and a bundle to enable the claim.</div>}
          </form>
          <Msg m={claimMsg} />
        </Card>
      </div>

      <Card title="My runs" sub="Your active claims first, then history. Shows exact bundle code and need ID so duplicate requests never mix up.">
        <div className="row-actions" style={{ justifyContent: 'space-between' }}>
          <button className="ghost sm" onClick={refresh}>Refresh</button>
          <label style={{ display: 'flex', alignItems: 'center', gap: 6, margin: 0, cursor: 'pointer', fontWeight: 500 }}>
            <input type="checkbox" style={{ width: 'auto' }} checked={activeOnly} onChange={(e) => setActiveOnly(e.target.checked)} />
            <span>Active runs only</span>
          </label>
        </div>
        {!selRun && affectedRuns.length > 0 && (
          <div className="msg err" style={{ marginTop: 10, display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10, flexWrap: 'wrap' }}>
            <span>
              Action needed: {affectedRuns.length} active run{affectedRuns.length > 1 ? 's have' : ' has'} a changed shelter need (<b>{affectedRuns[0].needStatus}</b> on <b>{shortId(affectedRuns[0].needId)}</b>). Select the highlighted row below to <b>Release</b> or <b>Redirect</b>.
            </span>
            <button type="button" className="ghost sm" onClick={() => setRunId(affectedRuns[0].runId)}>
              Select {shortId(affectedRuns[0].needId)}
            </button>
          </div>
        )}
        <table style={{ marginTop: 12 }}>
          <thead><tr><th></th><th>State</th><th>Need # · Shelter · Item</th><th>Need Status</th><th>Point · Code · Items</th><th>Qty</th><th>Lease until</th></tr></thead>
          <tbody>
            {visibleRuns.length === 0 && <tr><td colSpan={7} className="sub">No runs matching this view.</td></tr>}
            {visibleRuns.map((r) => {
              const closedMidRoute = ['CLAIMED', 'PICKED_UP', 'REDIRECTED'].includes(r.state ?? '')
                && (r.needStatus === 'CANCELLED' || r.needStatus === 'FULFILLED');
              return (
              <tr key={r.runId} className={`pick${r.runId === runId ? ' sel' : ''}${closedMidRoute ? ' row-overdue' : ''}`} onClick={() => setRunId(r.runId)}>
                <td><span className="radio" /></td>
                <td><StatePill s={r.state} /></td>
                <td title={r.needId}>
                  <span className="mono">{shortId(r.needId)}</span> · {r.needItemType ? `${r.shelterId ?? '-'} · ${r.needItemType}` : '-'}
                </td>
                <td><span className={`pill${closedMidRoute ? ' warn' : r.needStatus === 'OPEN' ? ' ok' : ''}`}>{r.needStatus ?? '-'}</span></td>
                <td title={r.bundleId}>
                  {r.pointId ?? '-'}{r.bundleCode ? ` · ${r.bundleCode}` : ''}{r.itemsSummary ? ` · ${r.itemsSummary}` : ''}
                </td>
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
              : `Click Redirect below to deliver to another open shelter, or bring it back to ${selRun.pointId ?? 'the collection point'} (${selRun.bundleCode ?? shortId(selRun.bundleId)}) so the Lead can click Confirm return to point.`}
          </div>
        )}
        <div className="row-actions" style={{ marginTop: 12 }}>
          <span className="sub">Selected: {selRun ? <><span className="mono" title={selRun.runId}>{shortId(selRun.runId)}</span> <StatePill s={selRun.state} /> · {selRun.bundleCode ?? shortId(selRun.bundleId)} {'\u2192'} {shortId(selRun.needId)} ({selRun.shelterId ?? '-'})</> : 'none - pick a run above'}</span>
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
                const unclaim = unclaimedOf(n);
                const tooSmall = unclaim < (selRun?.qty ?? 1);
                const wrongItem = bundleMatchesItem(selRun?.itemTypes, n.itemType) === 'MISMATCH';
                return (
                <option key={n.needId} value={n.needId} disabled={tooSmall || wrongItem}>
                  {shortId(n.needId)} · {n.urgency} · {n.itemType} · {n.size ?? '-'} · {unclaim} unclaimed · {n.shelterId ?? '-'}{wrongItem ? ' (wrong item)' : tooSmall ? ' (too small for bundle)' : ''}
                </option>
                );
              })}
            </select>
            <div className="row-actions" style={{ marginTop: 8 }}>
              <button className="row" disabled={busy || !redirectNeedId}>{busy ? 'Redirecting...' : 'Confirm redirect'}</button>
              <button type="button" className="ghost sm" disabled={busy} onClick={refresh}>Refresh open needs</button>
            </div>
            {eligibleRedirectTargets.length === 0 && (
              <div className="msg err" style={{ marginTop: 8 }}>
                No eligible open <b>{selRun?.needItemType ?? selRun?.itemTypes ?? 'matching'}</b> need with at least{' '}
                <b>{selRun?.qty ?? 1}</b> unclaimed units right now. Have another shelter post a matching need and click <b>Refresh open needs</b>, or return the bundle to <b>{selRun?.pointId ?? 'the collection point'}</b> ({selRun?.bundleCode ?? shortId(selRun?.bundleId)}) and ask the Lead to click <b>Confirm return to point</b>.
              </div>
            )}
          </form>
        )}
        <Msg m={runMsg} />
      </Card>
    </div>
  );
}

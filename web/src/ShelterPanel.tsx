import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, ITEM_TYPES, URGENCIES, UrgencyBadge, SlaBadge, needSla, remainingOf, unclaimedOf, shortId, fmtShortTime, isPartial, canPostTonight, TONIGHT_CUTOFF_HOUR_IST, sortNeeds, listFrom, Need } from './ui';

export default function ShelterPanel({ user, onChange }: { user: UserInfo; onChange?: () => void }) {
  const [itemType, setItemType] = useState('BLANKET');
  const [size, setSize] = useState('ADULT');
  const [requested, setRequested] = useState(10);
  const tonightAllowed = canPostTonight();
  const [urgency, setUrgency] = useState(tonightAllowed ? 'TONIGHT' : '48H');
  const [needs, setNeeds] = useState<Need[]>([]);
  const [recv, setRecv] = useState<Record<string, string>>({}); // per-row receive qty
  const [editQty, setEditQty] = useState<Record<string, string>>({}); // per-row requested qty edit
  const [msg, setMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const shelterId = user.shelterId;

  const refresh = useCallback(async () => {
    if (!shelterId) return;
    try {
      const res = await apiFetch(`/needs?shelterId=${encodeURIComponent(shelterId)}`);
      setNeeds(sortNeeds(listFrom<Need>(res, 'needs')));
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
  }, [shelterId]);

  useEffect(() => { refresh(); }, [refresh]);

  async function post(e: React.FormEvent) {
    e.preventDefault();
    if (urgency === 'TONIGHT' && !canPostTonight()) {
      setMsg({ kind: 'err', text: `TONIGHT needs must be posted before ${TONIGHT_CUTOFF_HOUR_IST}:00 IST (4 PM). It is past the cutoff - choose 48H or WEEK.` });
      setUrgency('48H');
      return;
    }
    setBusy(true); setMsg(null);
    try {
      const res = await apiFetch<{ needIds: string[] }>('/needs', {
        method: 'POST',
        body: { shelterId, itemType, size, requested: Number(requested), urgency },
      });
      setMsg({ kind: 'ok', text: `Posted need ${res.needIds?.[0] ?? ''}` });
      await refresh(); onChange?.();
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function receive(n: Need) {
    const qty = Number(recv[n.needId]);
    if (!qty || qty < 1) { setMsg({ kind: 'err', text: 'Enter a quantity to receive.' }); return; }
    setBusy(true); setMsg(null);
    try {
      await apiFetch(`/needs/${encodeURIComponent(n.needId)}/receipts`, { method: 'POST', body: { qty } });
      setMsg({ kind: 'ok', text: `Recorded ${qty} received for ${n.itemType}.` });
      setRecv((r) => ({ ...r, [n.needId]: '' }));
      await refresh(); onChange?.();
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function updateReq(n: Need) {
    const newReq = Number(editQty[n.needId]);
    if (!newReq || newReq < 1 || newReq > 1000) { setMsg({ kind: 'err', text: 'Enter a valid quantity (1-1000).' }); return; }
    setBusy(true); setMsg(null);
    try {
      await apiFetch(`/needs/${encodeURIComponent(n.needId)}`, {
        method: 'PATCH', body: { action: 'update', version: n.version ?? 1, requested: newReq },
      });
      setMsg({ kind: 'ok', text: `Updated ${n.itemType} request to ${newReq}.` });
      setEditQty((r) => ({ ...r, [n.needId]: '' }));
      await refresh(); onChange?.();
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function cancel(n: Need) {
    setBusy(true); setMsg(null);
    try {
      await apiFetch(`/needs/${encodeURIComponent(n.needId)}`, {
        method: 'PATCH', body: { action: 'cancel', version: n.version ?? 1 },
      });
      setMsg({ kind: 'ok', text: `Cancelled ${n.itemType} need.` });
      await refresh(); onChange?.();
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  if (!shelterId) {
    return <Card title="Shelter" sub="Your account has no shelter binding (custom:shelterId).">
      <div className="msg err">Ask an admin to assign you to a shelter.</div>
    </Card>;
  }

  return (
    <div className="grid">
      <div className="grid two">
        <Card title="Post a need" sub={`Shelter ${shelterId} · org ${user.orgId}`}>
          <form onSubmit={post}>
            <label>Item type</label>
            <select value={itemType} onChange={(e) => setItemType(e.target.value)}>
              {ITEM_TYPES.map((t) => <option key={t}>{t}</option>)}
            </select>
            <label>Size</label>
            <input value={size} onChange={(e) => setSize(e.target.value)} placeholder="ADULT / CHILD / M / L" />
            <label>Quantity requested</label>
            <input type="number" min={1} max={1000} value={requested}
              onChange={(e) => setRequested(Number(e.target.value))} />
            <label>Urgency</label>
            <select value={urgency} onChange={(e) => setUrgency(e.target.value)}>
              {URGENCIES.map((u) => (
                <option key={u} value={u} disabled={u === 'TONIGHT' && !tonightAllowed}>
                  {u}{u === 'TONIGHT' && !tonightAllowed ? ' (after 4 PM IST - unavailable)' : ''}
                </option>
              ))}
            </select>
            {!tonightAllowed && (
              <div className="sub" style={{ marginTop: 4 }}>
                TONIGHT closes at {TONIGHT_CUTOFF_HOUR_IST}:00 IST (needs due by midnight IST). Use 48H or WEEK now.
              </div>
            )}
            <button className="row" disabled={busy}>{busy ? 'Posting...' : 'Post need'}</button>
          </form>
          <Msg m={msg} />
        </Card>

        <Card title="Tips" sub="How your needs flow">
          <ul className="sub" style={{ margin: 0, paddingLeft: 18, lineHeight: 1.8 }}>
            <li>Post a need - it shows below and on the org board.</li>
            <li>When items arrive, enter the count and click <b>Receive</b>; "Recv" and the dashboard update.</li>
            <li>No longer needed? <b>Cancel</b> removes it from every board.</li>
            <li>Urgency <b>TONIGHT</b> is shown in red and sorts to the top. It is due by <b>midnight IST</b> and can only be posted before <b>4 PM IST</b>.</li>
          </ul>
        </Card>
      </div>

      <Card title="Your needs" sub="Live from the shelter read model - receive or cancel inline">
        <button className="ghost sm" onClick={refresh}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th>Need #</th><th>Item</th><th>Size</th><th>Req</th><th>Claimed</th><th>Recv</th><th>Unclaimed</th><th>Urgency</th><th>Age / SLA</th><th>Status</th><th>Actions</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={11} className="sub">No needs yet.</td></tr>}
            {needs.map((n) => {
              const status = n.status ?? 'OPEN';
              const open = status === 'OPEN';
              const overdue = open && needSla(n).state === 'OVERDUE';
              const rem = remainingOf(n);
              const unclaim = unclaimedOf(n);
              return (
                <tr key={n.needId} className={overdue ? 'row-overdue' : undefined}>
                  <td className="mono" title={`${n.needId} · ${fmtShortTime(n.createdAt)}`}>{shortId(n.needId)}</td>
                  <td>{n.itemType}</td><td>{n.size ?? '-'}</td>
                  <td>{n.requested ?? '-'}</td>
                  <td>{n.pledged ?? 0}</td>
                  <td>{n.received ?? 0}</td>
                  <td>{open
                    ? <span className={isPartial(n) ? 'rem partial' : 'rem'}>{unclaim} left</span>
                    : <span className="sub">{rem === 0 ? 'met' : rem}</span>}</td>
                  <td><UrgencyBadge u={n.urgency} /></td>
                  <td>{open ? <SlaBadge n={n} /> : <span className="sub">-</span>}</td>
                  <td><span className={`pill${open ? '' : status === 'FULFILLED' ? ' ok' : ' warn'}`}>{status}</span></td>
                  <td>
                    {open ? (
                      <div className="row-actions">
                        <input type="number" min={1} style={{ width: 64 }} placeholder="recv"
                          value={recv[n.needId] ?? ''}
                          onChange={(e) => setRecv((r) => ({ ...r, [n.needId]: e.target.value }))} />
                        <button className="good sm" disabled={busy} onClick={() => receive(n)}>Receive</button>
                        <input type="number" min={1} max={1000} style={{ width: 64 }} placeholder={String(n.requested ?? 'req')}
                          value={editQty[n.needId] ?? ''}
                          onChange={(e) => setEditQty((r) => ({ ...r, [n.needId]: e.target.value }))} />
                        <button className="ghost sm" disabled={busy} onClick={() => updateReq(n)}>Update qty</button>
                        <button className="ghost sm" disabled={busy} onClick={() => cancel(n)}>Cancel</button>
                      </div>
                    ) : <span className="sub">-</span>}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </Card>
    </div>
  );
}

import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, ITEM_TYPES, UrgencyBadge, fetchOpenNeeds, Need } from './ui';

export default function LeadPanel({ user, onChange }: { user: UserInfo; onChange?: () => void }) {
  // --- register a supply bundle ---
  const [pointId, setPointId] = useState('POINT1');
  const [itemType, setItemType] = useState('BLANKET');
  const [size, setSize] = useState('ADULT');
  const [qty, setQty] = useState(20);
  const [bundleMsg, setBundleMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // --- org-wide open needs (sorted by urgency, then time) ---
  const [needs, setNeeds] = useState<Need[]>([]);
  const [needsMsg, setNeedsMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // --- confirm pickup on a claimed run ---
  const [runId, setRunId] = useState('');
  const [pickupMsg, setPickupMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const loadNeeds = useCallback(async () => {
    setNeedsMsg(null);
    try { setNeeds(await fetchOpenNeeds()); }
    catch (e) { setNeedsMsg({ kind: 'err', text: errText(e) }); }
  }, []);

  useEffect(() => { loadNeeds(); }, [loadNeeds]);

  async function createBundle(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setBundleMsg(null);
    try {
      const res = await apiFetch<{ bundleId: string }>('/bundles', {
        method: 'POST',
        body: { pointId, lines: [{ itemType, size, qty: Number(qty) }] },
      });
      setBundleMsg({ kind: 'ok', text: `Bundle created: ${res.bundleId} - appears on the volunteer board once the projection catches up (a few seconds).` });
      onChange?.();
    } catch (e) { setBundleMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function confirmPickup(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setPickupMsg(null);
    try {
      const res = await apiFetch<{ state: string }>(`/runs/${encodeURIComponent(runId)}/pickup`, { method: 'POST' });
      setPickupMsg({ kind: 'ok', text: `Run ${runId} → ${res.state}` });
      onChange?.();
    } catch (e) { setPickupMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  return (
    <div className="grid">
      <Card title="Open needs across the org" sub="Sorted by urgency, then oldest first - match supply bundles to the top rows">
        <button className="ghost sm" onClick={loadNeeds}>Refresh</button>
        <Msg m={needsMsg} />
        <table style={{ marginTop: 12 }}>
          <thead><tr><th>Urgency</th><th>Item</th><th>Size</th><th>Req</th><th>Recv</th><th>Shelter</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={6} className="sub">No open needs right now.</td></tr>}
            {needs.map((n) => (
              <tr key={n.needId}>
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
        <Card title="Register a supply bundle" sub={`Lead · org ${user.orgId}`}>
          <form onSubmit={createBundle}>
            <label>Collection point id</label>
            <input value={pointId} onChange={(e) => setPointId(e.target.value)} />
            <label>Item type</label>
            <select value={itemType} onChange={(e) => setItemType(e.target.value)}>
              {ITEM_TYPES.map((t) => <option key={t}>{t}</option>)}
            </select>
            <label>Size</label>
            <input value={size} onChange={(e) => setSize(e.target.value)} />
            <label>Quantity</label>
            <input type="number" min={1} max={1000} value={qty} onChange={(e) => setQty(Number(e.target.value))} />
            <button className="row" disabled={busy}>{busy ? 'Creating…' : 'Create bundle'}</button>
          </form>
          <Msg m={bundleMsg} />
        </Card>

        <Card title="Confirm pickup" sub="CLAIMED → PICKED_UP (lead verifies handover)">
          <form onSubmit={confirmPickup} className="row-actions">
            <input value={runId} onChange={(e) => setRunId(e.target.value)} placeholder="run id" />
            <button disabled={busy || !runId}>Confirm pickup</button>
          </form>
          <Msg m={pickupMsg} />
        </Card>
      </div>
    </div>
  );
}

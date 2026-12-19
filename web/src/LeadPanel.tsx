import { useState } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, ITEM_TYPES } from './ui';

interface Need {
  needId: string; itemType: string; size?: string; urgency: string;
  status?: string; requested?: number; received?: number;
}

export default function LeadPanel({ user }: { user: UserInfo }) {
  // --- register a supply bundle ---
  const [pointId, setPointId] = useState('POINT1');
  const [itemType, setItemType] = useState('BLANKET');
  const [size, setSize] = useState('ADULT');
  const [qty, setQty] = useState(20);
  const [bundleMsg, setBundleMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // --- view a shelter's needs ---
  const [queryShelter, setQueryShelter] = useState('SH1');
  const [needs, setNeeds] = useState<Need[]>([]);
  const [needsMsg, setNeedsMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // --- confirm pickup on a claimed run ---
  const [runId, setRunId] = useState('');
  const [pickupMsg, setPickupMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busy, setBusy] = useState(false);

  async function createBundle(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setBundleMsg(null);
    try {
      const res = await apiFetch<{ bundleId: string }>('/bundles', {
        method: 'POST',
        body: { pointId, lines: [{ itemType, size, qty: Number(qty) }] },
      });
      setBundleMsg({ kind: 'ok', text: `Bundle created: ${res.bundleId} — it appears on the volunteer board once the projection catches up (a few seconds).` });
    } catch (e) { setBundleMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function loadNeeds(e: React.FormEvent) {
    e.preventDefault();
    setNeedsMsg(null);
    try {
      const res = await apiFetch<Need[] | { items: Need[] }>(`/needs?shelterId=${encodeURIComponent(queryShelter)}`);
      setNeeds(Array.isArray(res) ? res : (res.items ?? []));
    } catch (e) { setNeedsMsg({ kind: 'err', text: errText(e) }); }
  }

  async function confirmPickup(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setPickupMsg(null);
    try {
      const res = await apiFetch<{ state: string }>(`/runs/${encodeURIComponent(runId)}/pickup`, { method: 'POST' });
      setPickupMsg({ kind: 'ok', text: `Run ${runId} → ${res.state}` });
    } catch (e) { setPickupMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  return (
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

      <div className="grid">
        <Card title="View shelter needs" sub="Org-scoped lookup">
          <form onSubmit={loadNeeds} className="row-actions">
            <input value={queryShelter} onChange={(e) => setQueryShelter(e.target.value)} placeholder="shelterId" />
            <button className="ghost">Load</button>
          </form>
          <Msg m={needsMsg} />
          <table style={{ marginTop: 12 }}>
            <thead><tr><th>needId</th><th>Item</th><th>Req</th><th>Urgency</th></tr></thead>
            <tbody>
              {needs.length === 0 && <tr><td colSpan={4} className="sub">No needs loaded.</td></tr>}
              {needs.map((n) => (
                <tr key={n.needId}>
                  <td className="mono">{n.needId}</td><td>{n.itemType}</td>
                  <td>{n.requested ?? '—'}</td><td>{n.urgency}</td>
                </tr>
              ))}
            </tbody>
          </table>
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

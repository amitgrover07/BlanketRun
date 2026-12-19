import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, ITEM_TYPES, URGENCIES } from './ui';

interface Need {
  needId: string; itemType: string; size?: string; urgency: string;
  status?: string; requested?: number; received?: number;
}

export default function ShelterPanel({ user }: { user: UserInfo }) {
  const [itemType, setItemType] = useState('BLANKET');
  const [size, setSize] = useState('ADULT');
  const [requested, setRequested] = useState(10);
  const [urgency, setUrgency] = useState('TONIGHT');
  const [needs, setNeeds] = useState<Need[]>([]);
  const [msg, setMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busy, setBusy] = useState(false);

  const shelterId = user.shelterId;

  const refresh = useCallback(async () => {
    if (!shelterId) return;
    try {
      const res = await apiFetch<Need[] | { items: Need[] }>(`/needs?shelterId=${encodeURIComponent(shelterId)}`);
      setNeeds(Array.isArray(res) ? res : (res.items ?? []));
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
  }, [shelterId]);

  useEffect(() => { refresh(); }, [refresh]);

  async function post(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setMsg(null);
    try {
      const res = await apiFetch<{ needIds: string[] }>('/needs', {
        method: 'POST',
        body: { shelterId, itemType, size, requested: Number(requested), urgency },
      });
      setMsg({ kind: 'ok', text: `Posted need ${res.needIds?.[0] ?? ''}` });
      await refresh();
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  if (!shelterId) {
    return <Card title="Shelter" sub="Your account has no shelter binding (custom:shelterId).">
      <div className="msg err">Ask an admin to assign you to a shelter.</div>
    </Card>;
  }

  return (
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
            {URGENCIES.map((u) => <option key={u}>{u}</option>)}
          </select>
          <button className="row" disabled={busy}>{busy ? 'Posting…' : 'Post need'}</button>
        </form>
        <Msg m={msg} />
      </Card>

      <Card title="Your needs" sub="Live from the shelter read model">
        <button className="ghost" onClick={refresh}>Refresh</button>
        <table style={{ marginTop: 12 }}>
          <thead><tr><th>Item</th><th>Size</th><th>Req</th><th>Recv</th><th>Urgency</th><th>Status</th></tr></thead>
          <tbody>
            {needs.length === 0 && <tr><td colSpan={6} className="sub">No needs yet.</td></tr>}
            {needs.map((n) => (
              <tr key={n.needId}>
                <td>{n.itemType}</td><td>{n.size ?? '—'}</td>
                <td>{n.requested ?? '—'}</td><td>{n.received ?? 0}</td>
                <td>{n.urgency}</td><td><span className="pill">{n.status ?? '—'}</span></td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
    </div>
  );
}

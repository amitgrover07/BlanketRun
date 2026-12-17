import { useEffect, useState } from 'react';
import { db } from './offline/db';
import { Outbox } from './offline/outbox';

// Demo shell for the volunteer flow: a ranked run list, an atomic claim, and an offline-tolerant
// delivery confirmation that queues when offline. Wired to a mock here; swap makeApi() for the
// deployed API. The hard guarantees live server-side (see services/runs).
const MOCK_RUNS = [
  { runId: 'r1', from: 'Lajpat Nagar', to: 'Kashmere Gate shelter', items: '25 blankets', km: 4, urgency: 'TONIGHT' },
  { runId: 'r2', from: 'Karol Bagh', to: 'Yamuna Pushta', items: '10 jackets', km: 6, urgency: '48H' },
];

const outbox = new Outbox(
  db,
  async (cmds) => cmds.map((c) => ({ id: c.id, status: 'APPLIED' as const })), // mock sync
  (reason) => alert(reason),
);

export default function App() {
  const [online, setOnline] = useState(navigator.onLine);
  const [queued, setQueued] = useState(0);

  useEffect(() => {
    const on = () => { setOnline(true); void outbox.flush().then(refresh); };
    const off = () => setOnline(false);
    window.addEventListener('online', on);
    window.addEventListener('offline', off);
    refresh();
    return () => { window.removeEventListener('online', on); window.removeEventListener('offline', off); };
  }, []);

  async function refresh() { setQueued((await outbox.pending()).length); }

  async function confirmDelivery(runId: string) {
    await outbox.enqueue('CONFIRM_DELIVERY', runId, { qty: 25, at: new Date().toISOString() });
    if (navigator.onLine) await outbox.flush();
    await refresh();
  }

  return (
    <main style={{ fontFamily: 'system-ui', maxWidth: 560, margin: '0 auto', padding: 16 }}>
      <h1 style={{ fontSize: 20 }}>Blanket Run</h1>
      <p style={{ color: online ? '#16a34a' : '#dc2626' }}>
        {online ? 'Online' : 'Offline'} · {queued} queued delivery confirmation(s)
      </p>
      <ul style={{ listStyle: 'none', padding: 0 }}>
        {MOCK_RUNS.map((r) => (
          <li key={r.runId} style={{ border: '1px solid #e5e7eb', borderRadius: 12, padding: 12, marginBottom: 10 }}>
            <strong>{r.items}</strong> · {r.urgency}<br />
            {r.from} → {r.to} ({r.km} km)
            <div style={{ marginTop: 8 }}>
              <button onClick={() => confirmDelivery(r.runId)} style={{ padding: '8px 14px', borderRadius: 8 }}>
                Confirm delivery
              </button>
            </div>
          </li>
        ))}
      </ul>
    </main>
  );
}

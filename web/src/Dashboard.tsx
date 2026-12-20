import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo, hasGroup } from './session';
import { Card, StatTile, Msg, errText, fetchOpenNeeds, listFrom, needSla, Need } from './ui';

interface Bundle { bundleId: string; pointId?: string; qtyTotal?: number; }

/** Role-aware summary. `tick` bump re-loads (panels raise it after writes). */
export default function Dashboard({ user, tick }: { user: UserInfo; tick: number }) {
  const isShelter = hasGroup(user, 'SHELTER');
  const [open, setOpen] = useState<Need[]>([]);
  const [mine, setMine] = useState<Need[]>([]);
  const [bundles, setBundles] = useState<Bundle[]>([]);
  const [msg, setMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  const load = useCallback(async () => {
    setMsg(null);
    try {
      if (isShelter && user.shelterId) {
        const res = await apiFetch(`/needs?shelterId=${encodeURIComponent(user.shelterId)}`);
        setMine(listFrom<Need>(res, 'needs'));
      }
      if (!isShelter) {
        setOpen(await fetchOpenNeeds());
        setBundles(listFrom<Bundle>(await apiFetch('/bundles'), 'bundles'));
      }
    } catch (e) { setMsg({ kind: 'err', text: errText(e) }); }
  }, [isShelter, user.shelterId]);

  useEffect(() => { load(); }, [load, tick]);

  const isOpen = (n: Need) => (n.status ?? 'OPEN') === 'OPEN';
  const tonightOpen = open.filter((n) => n.urgency === 'TONIGHT').length;
  const openOverdue = open.filter((n) => needSla(n).state === 'OVERDUE').length;
  const bundleQty = bundles.reduce((s, b) => s + (b.qtyTotal ?? 0), 0);

  const mineOpen = mine.filter(isOpen).length;
  const mineTonight = mine.filter((n) => n.urgency === 'TONIGHT' && isOpen(n)).length;
  const mineOverdue = mine.filter((n) => isOpen(n) && needSla(n).state === 'OVERDUE').length;
  const mineRecv = mine.reduce((s, n) => s + (n.received ?? 0), 0);

  return (
    <Card title="Dashboard" sub={isShelter ? `Shelter ${user.shelterId ?? '-'} overview` : `Live demand · org ${user.orgId ?? '-'}`}>
      <div className="row-actions" style={{ marginBottom: 12 }}>
        <button className="ghost sm" onClick={load}>Refresh</button>
      </div>
      {isShelter ? (
        <div className="tiles">
          <StatTile n={mine.length} label="Needs posted" />
          <StatTile n={mineOpen} label="Still open" tone="accent" />
          <StatTile n={mineTonight} label="Open · tonight" tone="hot" />
          <StatTile n={mineOverdue} label="Overdue (SLA)" tone="hot" />
          <StatTile n={mineRecv} label="Units received" />
        </div>
      ) : (
        <div className="tiles">
          <StatTile n={open.length} label="Open needs" tone="accent" />
          <StatTile n={tonightOpen} label="Needed tonight" tone="hot" />
          <StatTile n={openOverdue} label="Overdue (SLA)" tone="hot" />
          <StatTile n={bundles.length} label="Available bundles" />
          <StatTile n={bundleQty} label="Units on offer" />
        </div>
      )}
      <Msg m={msg} />
    </Card>
  );
}

import { useEffect, useState, useCallback } from 'react';
import { apiFetch } from './api';
import { UserInfo } from './session';
import { Card, Msg, errText, listFrom } from './ui';

interface Shelter { shelterId: string; name?: string; type?: string; cityId?: string; }
interface Point { pointId: string; name?: string; pointCode?: string; cityId?: string; }
interface AdminUser {
  email: string; sub?: string; status?: string; shelterId?: string;
  enabled?: boolean; groups?: string[];
  activeClaims?: number; maxClaims?: number; volRecordMissing?: boolean;
}

const ROLES = ['VOLUNTEER', 'LEAD', 'SHELTER', 'ADMIN'];
const EDITABLE_ROLES = ['VOLUNTEER', 'LEAD', 'SHELTER'];
const SHELTER_TYPES = ['GENERAL', 'WOMEN', 'FAMILY', 'CHILDREN', 'MEN'];

export default function AdminPanel({ user }: { user: UserInfo }) {
  const [shelters, setShelters] = useState<Shelter[]>([]);
  const [points, setPoints] = useState<Point[]>([]);
  const [users, setUsers] = useState<AdminUser[]>([]);

  // shelter form
  const [shId, setShId] = useState('');
  const [shName, setShName] = useState('');
  const [shType, setShType] = useState('GENERAL');
  const [shMsg, setShMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // point form
  const [ptId, setPtId] = useState('');
  const [ptName, setPtName] = useState('');
  const [ptCode, setPtCode] = useState('');
  const [ptMsg, setPtMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // user form
  const [email, setEmail] = useState('');
  const [role, setRole] = useState('VOLUNTEER');
  const [bindShelter, setBindShelter] = useState('');
  const [maxClaims, setMaxClaims] = useState(3);
  const [usrMsg, setUsrMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [created, setCreated] = useState<{ email: string; password: string; emailed: boolean; role: string } | null>(null);

  // inline edit & delete confirmation state
  const [editEmail, setEditEmail] = useState<string | null>(null);
  const [editRole, setEditRole] = useState('VOLUNTEER');
  const [editShelter, setEditShelter] = useState('');
  const [editMaxClaims, setEditMaxClaims] = useState(3);
  const [editSyncClaims, setEditSyncClaims] = useState(false);
  const [confirmDelEmail, setConfirmDelEmail] = useState<string | null>(null);

  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      const [s, p, u] = await Promise.all([
        apiFetch('/admin/shelters'), apiFetch('/admin/points'), apiFetch('/admin/users'),
      ]);
      setShelters(listFrom<Shelter>(s, 'shelters'));
      setPoints(listFrom<Point>(p, 'points'));
      setUsers(listFrom<AdminUser>(u, 'users'));
    } catch (e) { setUsrMsg({ kind: 'err', text: errText(e) }); }
  }, []);

  useEffect(() => { load(); }, [load]);

  async function addShelter(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setShMsg(null);
    try {
      await apiFetch('/admin/shelters', { method: 'POST', body: { shelterId: shId, name: shName, type: shType } });
      setShMsg({ kind: 'ok', text: `Shelter ${shId} created.` });
      setShId(''); setShName(''); await load();
    } catch (e) { setShMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function addPoint(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setPtMsg(null);
    try {
      await apiFetch('/admin/points', { method: 'POST', body: { pointId: ptId, name: ptName, pointCode: ptCode } });
      setPtMsg({ kind: 'ok', text: `Collection point ${ptId} created.` });
      setPtId(''); setPtName(''); setPtCode(''); await load();
    } catch (e) { setPtMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function addUser(e: React.FormEvent) {
    e.preventDefault(); setBusy(true); setUsrMsg(null); setCreated(null);
    try {
      const body: Record<string, unknown> = { email, role };
      if (role === 'SHELTER') body.shelterId = bindShelter;
      if (role === 'VOLUNTEER') body.maxClaims = Number(maxClaims);
      const res = await apiFetch<{ email: string; tempPassword: string; emailed: boolean }>('/admin/users', { method: 'POST', body });
      setCreated({ email: res.email, password: res.tempPassword, emailed: res.emailed, role });
      setUsrMsg({ kind: 'ok', text: res.emailed
        ? `User ${res.email} created as ${role}. An invitation email with their sign-in details was sent.`
        : `Admin ${res.email} created. For security the password is NOT emailed - copy it below and hand it over securely.` });
      setEmail(''); await load();
    } catch (e) { setUsrMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  function startEdit(u: AdminUser) {
    setUsrMsg(null);
    setConfirmDelEmail(null);
    setEditEmail(u.email);
    const currentRole = u.groups?.find((g) => EDITABLE_ROLES.includes(g)) ?? 'VOLUNTEER';
    setEditRole(currentRole);
    setEditShelter(u.shelterId ?? '');
    setEditMaxClaims(u.maxClaims ?? 3);
    setEditSyncClaims(false);
  }

  async function saveEdit() {
    if (!editEmail) return;
    setBusy(true); setUsrMsg(null);
    try {
      const body: Record<string, unknown> = { email: editEmail, role: editRole };
      if (editRole === 'SHELTER') body.shelterId = editShelter;
      if (editRole === 'VOLUNTEER') {
        body.maxClaims = Number(editMaxClaims);
        if (editSyncClaims) body.syncActiveClaims = true;
      }
      const res = await apiFetch<{ activeClaims?: number; maxClaims?: number }>('/admin/users', { method: 'PATCH', body });
      const label = editRole === 'SHELTER'
        ? `${editRole} (${editShelter})`
        : editRole === 'VOLUNTEER' && res.maxClaims !== undefined
          ? `${editRole} (${res.activeClaims ?? 0}/${res.maxClaims} claims)`
          : editRole;
      setUsrMsg({
        kind: 'ok',
        text: `Updated ${editEmail} to ${label}. Ask them to sign out and sign back in for the new role/shelter to take effect.`,
      });
      setEditEmail(null);
      await load();
    } catch (e) { setUsrMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  async function deleteUser(targetEmail: string) {
    setBusy(true); setUsrMsg(null);
    try {
      await apiFetch(`/admin/users?email=${encodeURIComponent(targetEmail)}`, { method: 'DELETE' });
      setConfirmDelEmail(null);
      if (editEmail === targetEmail) setEditEmail(null);
      setUsrMsg({ kind: 'ok', text: `Deleted user ${targetEmail}.` });
      await load();
    } catch (e) { setUsrMsg({ kind: 'err', text: errText(e) }); }
    finally { setBusy(false); }
  }

  return (
    <div className="grid">
      <Card title="Admin console" sub={`Provision your organisation (org ${user.orgId ?? '-'}, city ${user.cityId ?? '-'}). New users are created APPROVED in your org.`}>
        <div className="tiles">
          <div className="tile"><div className="n">{shelters.length}</div><div className="l">Shelters</div></div>
          <div className="tile"><div className="n">{points.length}</div><div className="l">Collection points</div></div>
          <div className="tile accent"><div className="n">{users.length}</div><div className="l">Users</div></div>
          <div className="tile"><div className="n">{user.cityId ?? '-'}</div><div className="l">City</div></div>
        </div>
        <button className="ghost sm" style={{ marginTop: 12 }} onClick={load}>Refresh all</button>
      </Card>

      <div className="grid two">
        <Card title="Add a shelter" sub="A shelter can post needs. Bind SHELTER users to its id.">
          <form onSubmit={addShelter}>
            <label>Shelter id</label>
            <input value={shId} onChange={(e) => setShId(e.target.value)} placeholder="e.g. SH1" />
            <label>Name</label>
            <input value={shName} onChange={(e) => setShName(e.target.value)} placeholder="e.g. Night Shelter, Kashmere Gate" />
            <label>Type</label>
            <select value={shType} onChange={(e) => setShType(e.target.value)}>{SHELTER_TYPES.map((t) => <option key={t}>{t}</option>)}</select>
            <button className="row" disabled={busy || !shId || !shName}>Create shelter</button>
          </form>
          <Msg m={shMsg} />
          <table style={{ marginTop: 12 }}>
            <thead><tr><th>Shelter</th><th>Name</th><th>Type</th></tr></thead>
            <tbody>
              {shelters.length === 0 && <tr><td colSpan={3} className="sub">None yet.</td></tr>}
              {shelters.map((s) => <tr key={s.shelterId}><td className="mono">{s.shelterId}</td><td>{s.name ?? '-'}</td><td>{s.type ?? '-'}</td></tr>)}
            </tbody>
          </table>
        </Card>

        <Card title="Add a collection point" sub="A point is where leads stage supply bundles.">
          <form onSubmit={addPoint}>
            <label>Point id</label>
            <input value={ptId} onChange={(e) => setPtId(e.target.value)} placeholder="e.g. POINT1" />
            <label>Name</label>
            <input value={ptName} onChange={(e) => setPtName(e.target.value)} placeholder="e.g. Hub - Connaught Place" />
            <label>Short code (optional)</label>
            <input value={ptCode} onChange={(e) => setPtCode(e.target.value)} placeholder="e.g. CP1" />
            <button className="row" disabled={busy || !ptId || !ptName}>Create point</button>
          </form>
          <Msg m={ptMsg} />
          <table style={{ marginTop: 12 }}>
            <thead><tr><th>Point</th><th>Name</th><th>Code</th></tr></thead>
            <tbody>
              {points.length === 0 && <tr><td colSpan={3} className="sub">None yet.</td></tr>}
              {points.map((p) => <tr key={p.pointId}><td className="mono">{p.pointId}</td><td>{p.name ?? '-'}</td><td>{p.pointCode ?? '-'}</td></tr>)}
            </tbody>
          </table>
        </Card>
      </div>

      <Card title="Add a person (user)" sub="Create a named login with a role. Share the one-time password with them; they sign in and change it.">
        <form onSubmit={addUser} className="grid two">
          <div>
            <label>Email</label>
            <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} placeholder="person@example.com" />
            <label>Role</label>
            <select value={role} onChange={(e) => setRole(e.target.value)}>{ROLES.map((r) => <option key={r}>{r}</option>)}</select>
          </div>
          <div>
            {role === 'SHELTER' && (<>
              <label>Bind to shelter</label>
              <select value={bindShelter} onChange={(e) => setBindShelter(e.target.value)}>
                <option value="">- pick a shelter -</option>
                {shelters.map((s) => <option key={s.shelterId} value={s.shelterId}>{s.shelterId} - {s.name}</option>)}
              </select>
            </>)}
            {role === 'VOLUNTEER' && (<>
              <label>Max concurrent claims</label>
              <input type="number" min={1} max={20} value={maxClaims} onChange={(e) => setMaxClaims(Number(e.target.value))} />
            </>)}
            <button className="row good" disabled={busy || !email || (role === 'SHELTER' && !bindShelter)}>Create user</button>
          </div>
        </form>
        <Msg m={usrMsg} />
        {created && (
          <div className="msg ok" style={{ marginTop: 10 }}>
            {created.emailed ? (
              <>
                <b>{created.email}</b> created. An invitation email with their username and a temporary
                password was sent to them. They must change the password at first sign-in.
                <div style={{ marginTop: 6 }}>
                  Fallback (if the email does not arrive) &mdash; temporary password, shown once, copy it now:
                </div>
              </>
            ) : (
              <>
                <b>{created.email}</b> created as ADMIN. The temporary password is <b>not emailed</b> &mdash;
                an emailed admin credential could be used to enroll MFA and bypass it. Copy it now (shown
                once) and hand it to the new admin securely, in person or over another trusted channel.
                They must change it and set up an authenticator app at first sign-in.
                <div style={{ marginTop: 6 }}>Temporary password:</div>
              </>
            )}
            <div className="mono" style={{ marginTop: 6, fontSize: 14 }}>{created.password}</div>
          </div>
        )}
        <table style={{ marginTop: 14 }}>
          <thead><tr><th>Email</th><th>Role(s)</th><th>Shelter / Claims</th><th>Status</th><th>Actions</th></tr></thead>
          <tbody>
            {users.length === 0 && <tr><td colSpan={5} className="sub">No users yet.</td></tr>}
            {users.map((u) => {
              const isSelf = !!(u.sub && u.sub === user.sub)
                || !!(user.email && u.email.toLowerCase() === user.email.toLowerCase());
              const isAdmin = (u.groups ?? []).includes('ADMIN');
              const isVol = (u.groups ?? []).includes('VOLUNTEER');
              const atLimit = isVol && (u.activeClaims ?? 0) >= (u.maxClaims ?? 3);
              const editing = editEmail === u.email;
              const confirmingDel = confirmDelEmail === u.email;
              return (
                <tr key={u.email}>
                  <td>{u.email}</td>
                  <td>
                    {editing ? (
                      <select value={editRole} onChange={(e) => setEditRole(e.target.value)} disabled={busy}>
                        {EDITABLE_ROLES.map((r) => <option key={r} value={r}>{r}</option>)}
                      </select>
                    ) : ((u.groups ?? []).join(', ') || '-')}
                  </td>
                  <td className="mono">
                    {editing ? (
                      editRole === 'SHELTER' ? (
                        <select value={editShelter} onChange={(e) => setEditShelter(e.target.value)} disabled={busy}>
                          <option value="">- pick shelter -</option>
                          {shelters.map((s) => (
                            <option key={s.shelterId} value={s.shelterId}>{s.shelterId} - {s.name}</option>
                          ))}
                        </select>
                      ) : editRole === 'VOLUNTEER' ? (
                        <div style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
                          <div style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                            <span className="sub" style={{ margin: 0, whiteSpace: 'nowrap' }}>Max claims</span>
                            <input
                              type="number" min={1} max={20} style={{ width: 72 }}
                              value={editMaxClaims} onChange={(e) => setEditMaxClaims(Number(e.target.value))}
                              disabled={busy}
                            />
                          </div>
                          <label style={{ display: 'flex', alignItems: 'center', gap: 6, margin: 0, fontSize: 11, cursor: 'pointer' }}>
                            <input
                              type="checkbox" style={{ width: 'auto' }}
                              checked={editSyncClaims} onChange={(e) => setEditSyncClaims(e.target.checked)}
                              disabled={busy}
                            />
                            <span>Sync active claims (recount active runs)</span>
                          </label>
                        </div>
                      ) : '-'
                    ) : u.volRecordMissing ? (
                      <span className="pill warn">Missing VOL# (Edit &amp; Save)</span>
                    ) : isVol ? (
                      <span className={atLimit ? 'pill warn' : 'pill'}>
                        Claims: {u.activeClaims ?? 0} / {u.maxClaims ?? 3}
                      </span>
                    ) : (u.shelterId || '-')}
                  </td>
                  <td><span className={`pill${u.status === 'APPROVED' ? ' ok' : ' warn'}`}>{u.status ?? '-'}</span></td>
                  <td>
                    {editing ? (
                      <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                        <button
                          type="button" className="good sm" onClick={saveEdit}
                          disabled={busy || (editRole === 'SHELTER' && !editShelter)}
                        >Save</button>
                        <button
                          type="button" className="ghost sm" onClick={() => setEditEmail(null)} disabled={busy}
                        >Cancel</button>
                      </div>
                    ) : confirmingDel ? (
                      <div style={{ display: 'flex', gap: 6, alignItems: 'center', flexWrap: 'wrap' }}>
                        <button
                          type="button" className="danger sm" onClick={() => deleteUser(u.email)} disabled={busy}
                        >Confirm delete</button>
                        <button
                          type="button" className="ghost sm" onClick={() => setConfirmDelEmail(null)} disabled={busy}
                        >Cancel</button>
                      </div>
                    ) : (
                      <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
                        <button
                          type="button" className="ghost sm"
                          disabled={busy || isAdmin}
                          title={isAdmin ? 'ADMIN pool accounts cannot change roles here' : 'Change role or shelter'}
                          onClick={() => startEdit(u)}
                        >Edit</button>
                        <button
                          type="button" className="ghost sm"
                          disabled={busy || isSelf}
                          title={isSelf ? 'You cannot delete your own active admin account' : 'Delete user'}
                          onClick={() => { setUsrMsg(null); setEditEmail(null); setConfirmDelEmail(u.email); }}
                        >Delete</button>
                      </div>
                    )}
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

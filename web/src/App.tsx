import { useEffect, useState, useCallback } from 'react';
import { getCurrentUser, signOut } from 'aws-amplify/auth';
import Login from './Login';
import Dashboard from './Dashboard';
import ShelterPanel from './ShelterPanel';
import LeadPanel from './LeadPanel';
import VolunteerPanel from './VolunteerPanel';
import AdminPanel from './AdminPanel';
import { currentUser, hasGroup, UserInfo } from './session';
import { AppConfig } from './config';
import { AuthMode, configureAuth, getMode, setMode, adminPoolAvailable } from './amplify';

export default function App({ cfg }: { cfg: AppConfig }) {
  const [loading, setLoading] = useState(true);
  const [user, setUser] = useState<UserInfo | null>(null);
  const [mode, setModeState] = useState<AuthMode>(getMode());
  const [tick, setTick] = useState(0);
  const bump = useCallback(() => setTick((t) => t + 1), []);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      await getCurrentUser(); // throws if not signed in
      setUser(await currentUser());
    } catch {
      setUser(null);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => { load(); }, [load]);

  // Switch Cognito pools on the login screen (staff <-> admin). Reconfigures Amplify before any auth.
  const switchMode = useCallback((m: AuthMode) => {
    setMode(m); configureAuth(cfg, m); setModeState(m);
  }, [cfg]);

  // Sign out, then always return to the main (staff) pool so the next visitor sees the staff login.
  const doSignOut = useCallback(async () => {
    try { await signOut(); } catch { /* ignore */ }
    switchMode('main');
    load();
  }, [switchMode, load]);

  if (loading) return <p className="center-note">Loading…</p>;
  if (!user) return (
    <Login onSignedIn={load} mode={mode} onSwitchMode={switchMode} adminAvailable={adminPoolAvailable(cfg)} />
  );

  const role = user.groups[0] ?? 'NONE';
  const approved = user.status === 'APPROVED';

  return (
    <>
      <header className="app-header">
        <div className="brand">Blanket<span>Run</span></div>
        <div className="who">
          <b>{user.email ?? user.sub}</b> · <span className="pill">{role}</span>
          {user.orgId && <> · org {user.orgId}</>}
          {' '}
          <button className="ghost" style={{ marginLeft: 10, padding: '4px 10px' }}
            onClick={doSignOut}>Sign out</button>
        </div>
      </header>

      <div className="container">
        {!approved && (
          <div className="msg err" style={{ marginBottom: 16 }}>
            Account status is <b>{user.status ?? 'unset'}</b>, not APPROVED - most actions will be rejected until an admin approves this user.
          </div>
        )}
        {approved && (hasGroup(user, 'SHELTER') || hasGroup(user, 'LEAD') || hasGroup(user, 'VOLUNTEER')) && (
          <div style={{ marginBottom: 18 }}><Dashboard user={user} tick={tick} /></div>
        )}
        {hasGroup(user, 'SHELTER') && <ShelterPanel user={user} onChange={bump} />}
        {hasGroup(user, 'LEAD') && <LeadPanel user={user} onChange={bump} />}
        {hasGroup(user, 'VOLUNTEER') && <VolunteerPanel user={user} onChange={bump} />}
        {hasGroup(user, 'ADMIN') && <AdminPanel user={user} />}
        {role === 'NONE' && (
          <div className="card"><h2>No role</h2><div className="sub">This account is in no group. An admin must add it to SHELTER, LEAD, or VOLUNTEER.</div></div>
        )}
      </div>
    </>
  );
}

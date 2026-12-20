import { useEffect, useState, useCallback } from 'react';
import { getCurrentUser, signOut } from 'aws-amplify/auth';
import Login from './Login';
import Dashboard from './Dashboard';
import ShelterPanel from './ShelterPanel';
import LeadPanel from './LeadPanel';
import VolunteerPanel from './VolunteerPanel';
import AdminPanel from './AdminPanel';
import MfaSetup from './MfaSetup';
import { currentUser, hasGroup, UserInfo } from './session';

export default function App() {
  const [loading, setLoading] = useState(true);
  const [user, setUser] = useState<UserInfo | null>(null);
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

  if (loading) return <p className="center-note">Loading…</p>;
  if (!user) return <Login onSignedIn={load} />;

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
            onClick={async () => { await signOut(); load(); }}>Sign out</button>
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
        {/* MFA enrollment: required to gain admin access (pre-token trigger strips ADMIN until TOTP
            is enrolled). Offered to every signed-in user; harmless/optional for non-admins. */}
        <MfaSetup email={user.email} onReauth={load} />
        {role === 'NONE' && (
          <div className="card"><h2>No role</h2><div className="sub">This account is in no group, or your admin access needs MFA. Enroll an authenticator app above, then sign out and back in. Otherwise an admin must add this account to a group.</div></div>
        )}
      </div>
    </>
  );
}

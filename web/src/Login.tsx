import { useState } from 'react';
import { signIn, confirmSignIn } from 'aws-amplify/auth';

export default function Login({ onSignedIn }: { onSignedIn: () => void }) {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  // When an admin-provisioned account signs in with its temporary password, Cognito requires a new
  // password before the session is issued. We switch the form into "set a new password" mode.
  const [newPwMode, setNewPwMode] = useState(false);
  const [newPw, setNewPw] = useState('');
  const [newPw2, setNewPw2] = useState('');

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setErr(null);
    try {
      const { isSignedIn, nextStep } = await signIn({ username: email, password });
      if (isSignedIn) { onSignedIn(); return; }
      if (nextStep.signInStep === 'CONFIRM_SIGN_IN_WITH_NEW_PASSWORD_REQUIRED') {
        setNewPwMode(true);   // prompt for a new password, then confirmSignIn
        return;
      }
      setErr(`Additional step required: ${nextStep.signInStep}`);
    } catch (e: unknown) {
      setErr((e as Error).message ?? 'Sign-in failed');
    } finally {
      setBusy(false);
    }
  }

  async function submitNewPassword(e: React.FormEvent) {
    e.preventDefault();
    if (newPw !== newPw2) { setErr('Passwords do not match'); return; }
    setBusy(true); setErr(null);
    try {
      const { isSignedIn, nextStep } = await confirmSignIn({ challengeResponse: newPw });
      if (isSignedIn) { onSignedIn(); return; }
      setErr(`Additional step required: ${nextStep.signInStep}`);
    } catch (e: unknown) {
      setErr((e as Error).message ?? 'Could not set the new password');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="login-wrap">
      <div className="card">
        <h2>Blanket Run</h2>
        <div className="sub">Warm-item donation logistics - Delhi</div>
        {!newPwMode ? (
          <form onSubmit={submit}>
            <label>Email</label>
            <input type="email" value={email} autoComplete="username"
              onChange={(e) => setEmail(e.target.value)} required />
            <label>Password</label>
            <input type="password" value={password} autoComplete="current-password"
              onChange={(e) => setPassword(e.target.value)} required />
            <button className="row" type="submit" disabled={busy}>
              {busy ? 'Signing in…' : 'Sign in'}
            </button>
          </form>
        ) : (
          <form onSubmit={submitNewPassword}>
            <div className="hint">First sign-in: choose a new password to replace the temporary one.</div>
            <label>New password</label>
            <input type="password" value={newPw} autoComplete="new-password"
              onChange={(e) => setNewPw(e.target.value)} required />
            <label>Confirm new password</label>
            <input type="password" value={newPw2} autoComplete="new-password"
              onChange={(e) => setNewPw2(e.target.value)} required />
            <button className="row" type="submit" disabled={busy}>
              {busy ? 'Saving…' : 'Set password and sign in'}
            </button>
          </form>
        )}
        {err && <div className="msg err">{err}</div>}
      </div>
    </div>
  );
}

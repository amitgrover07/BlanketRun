import { useState } from 'react';
import { signIn } from 'aws-amplify/auth';

export default function Login({ onSignedIn }: { onSignedIn: () => void }) {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);

  async function submit(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setErr(null);
    try {
      const { isSignedIn, nextStep } = await signIn({ username: email, password });
      if (isSignedIn) { onSignedIn(); return; }
      setErr(`Additional step required: ${nextStep.signInStep}`);
    } catch (e: unknown) {
      setErr((e as Error).message ?? 'Sign-in failed');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="login-wrap">
      <div className="card">
        <h2>Blanket Run</h2>
        <div className="sub">Warm-item donation logistics - Delhi</div>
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
        {err && <div className="msg err">{err}</div>}
      </div>
    </div>
  );
}

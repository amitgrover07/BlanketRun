import { useState } from 'react';
import { signIn, confirmSignIn } from 'aws-amplify/auth';
import type { AuthMode } from './amplify';

type Step = 'signin' | 'newPassword' | 'totpSetup' | 'totpCode';

/**
 * Sign-in for both pools. The main pool is a plain SRP sign-in. The admin pool has MFA REQUIRED, so
 * Cognito drives a multi-step flow: first sign-in -> set a new password (temporary -> permanent) ->
 * set up TOTP (scan secret, enter a code) -> signed in; later sign-ins -> enter a TOTP code. We route
 * on the nextStep that signIn/confirmSignIn return.
 */
export default function Login({
  onSignedIn, mode, onSwitchMode, adminAvailable,
}: {
  onSignedIn: () => void;
  mode: AuthMode;
  onSwitchMode: (m: AuthMode) => void;
  adminAvailable: boolean;
}) {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [newPw, setNewPw] = useState('');
  const [newPw2, setNewPw2] = useState('');
  const [code, setCode] = useState('');
  const [totpSecret, setTotpSecret] = useState<string | null>(null);
  const [totpUri, setTotpUri] = useState<string | null>(null);
  const [step, setStep] = useState<Step>('signin');
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);

  // eslint-disable-next-line @typescript-eslint/no-explicit-any
  function route(nextStep: any) {
    const s = nextStep?.signInStep;
    if (s === 'DONE') { onSignedIn(); return; }
    if (s === 'CONFIRM_SIGN_IN_WITH_NEW_PASSWORD_REQUIRED') { setCode(''); setStep('newPassword'); return; }
    if (s === 'CONTINUE_SIGN_IN_WITH_TOTP_SETUP') {
      const d = nextStep.totpSetupDetails;
      setTotpSecret(d?.sharedSecret ?? null);
      try { setTotpUri(d?.getSetupUri('Blanket Run', email).toString() ?? null); } catch { setTotpUri(null); }
      setCode(''); setStep('totpSetup'); return;
    }
    if (s === 'CONFIRM_SIGN_IN_WITH_TOTP_CODE') { setCode(''); setStep('totpCode'); return; }
    setErr(`Additional step required: ${s}`);
  }

  async function run(fn: () => Promise<{ isSignedIn: boolean; nextStep: unknown }>) {
    setBusy(true); setErr(null);
    try {
      const { isSignedIn, nextStep } = await fn();
      if (isSignedIn) { onSignedIn(); return; }
      route(nextStep);
    } catch (e: unknown) {
      setErr((e as Error).message ?? 'Sign-in failed');
    } finally {
      setBusy(false);
    }
  }

  const doSignIn = (e: React.FormEvent) => { e.preventDefault(); run(() => signIn({ username: email, password })); };
  const doNewPassword = (e: React.FormEvent) => {
    e.preventDefault();
    if (newPw !== newPw2) { setErr('Passwords do not match'); return; }
    run(() => confirmSignIn({ challengeResponse: newPw }));
  };
  const doCode = (e: React.FormEvent) => { e.preventDefault(); run(() => confirmSignIn({ challengeResponse: code.trim() })); };

  function toggleMode() {
    const next: AuthMode = mode === 'admin' ? 'main' : 'admin';
    // reset the whole form when switching pools
    setStep('signin'); setErr(null); setPassword(''); setNewPw(''); setNewPw2(''); setCode('');
    setTotpSecret(null); setTotpUri(null);
    onSwitchMode(next);
  }

  const isAdmin = mode === 'admin';

  return (
    <div className="login-wrap">
      <div className="card">
        <h2>Blanket Run{isAdmin && ' - Admin'}</h2>
        <div className="sub">Warm-item donation logistics - Delhi</div>

        {step === 'signin' && (
          <form onSubmit={doSignIn}>
            <label>Email</label>
            <input type="email" value={email} autoComplete="username"
              onChange={(e) => setEmail(e.target.value)} required />
            <label>Password</label>
            <input type="password" value={password} autoComplete="current-password"
              onChange={(e) => setPassword(e.target.value)} required />
            <button className="row" type="submit" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>
          </form>
        )}

        {step === 'newPassword' && (
          <form onSubmit={doNewPassword}>
            <div className="hint">First sign-in: choose a new password to replace the temporary one.</div>
            <label>New password</label>
            <input type="password" value={newPw} autoComplete="new-password"
              onChange={(e) => setNewPw(e.target.value)} required />
            <label>Confirm new password</label>
            <input type="password" value={newPw2} autoComplete="new-password"
              onChange={(e) => setNewPw2(e.target.value)} required />
            <button className="row" type="submit" disabled={busy}>{busy ? 'Saving…' : 'Set password'}</button>
          </form>
        )}

        {step === 'totpSetup' && (
          <form onSubmit={doCode}>
            <div className="hint">Admin accounts require an authenticator app. Add this account to your app,
              then enter the 6-digit code.</div>
            {totpSecret && (<>
              <p className="sub" style={{ margin: '8px 0 2px' }}>Secret key (if you cannot scan):</p>
              <code className="mono" style={{ wordBreak: 'break-all' }}>{totpSecret}</code>
            </>)}
            {totpUri && <p style={{ marginTop: 8 }}><a href={totpUri}>Open in authenticator app</a></p>}
            <label>6-digit code</label>
            <input inputMode="numeric" pattern="[0-9]*" maxLength={6} value={code}
              onChange={(e) => setCode(e.target.value)} required />
            <button className="row" type="submit" disabled={busy}>{busy ? 'Verifying…' : 'Verify and sign in'}</button>
          </form>
        )}

        {step === 'totpCode' && (
          <form onSubmit={doCode}>
            <div className="hint">Enter the 6-digit code from your authenticator app.</div>
            <label>6-digit code</label>
            <input inputMode="numeric" pattern="[0-9]*" maxLength={6} value={code}
              onChange={(e) => setCode(e.target.value)} required />
            <button className="row" type="submit" disabled={busy}>{busy ? 'Verifying…' : 'Sign in'}</button>
          </form>
        )}

        {adminAvailable && step === 'signin' && (
          <button className="ghost sm" style={{ marginTop: 12 }} onClick={toggleMode}>
            {isAdmin ? 'Back to staff sign-in' : 'Admin sign-in'}
          </button>
        )}

        {err && <div className="msg err">{err}</div>}
      </div>
    </div>
  );
}

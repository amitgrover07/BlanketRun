import { useState } from 'react';
import { setUpTOTP, verifyTOTPSetup, updateMFAPreference, signOut } from 'aws-amplify/auth';

/**
 * TOTP (authenticator-app) enrollment for the signed-in user. Required for ADMIN accounts: a
 * pre-token-generation trigger withholds the ADMIN group claim until TOTP is enrolled, so an admin
 * must enroll here and then sign in again (with the second factor) before the Admin console appears.
 * Optional for other roles.
 *
 * After enabling MFA we force a GLOBAL sign-out. In the normal flow this guarantees the admin's next
 * session is actually MFA-authenticated (TOTP is now PREFERRED, so Cognito challenges on sign-in),
 * matching the intent of "admin requires MFA". NOTE: this is a UX/defence-in-depth step for the
 * honest flow, not a hard security boundary - see the residual-risk note in PreTokenGenLambda.
 */
export default function MfaSetup({ email, onReauth }: { email?: string; onReauth?: () => void }) {
  const [secret, setSecret] = useState<string | null>(null);
  const [uri, setUri] = useState<string | null>(null);
  const [code, setCode] = useState('');
  const [done, setDone] = useState(false);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState<string | null>(null);
  const [open, setOpen] = useState(false);

  async function begin() {
    setBusy(true); setErr(null);
    try {
      const details = await setUpTOTP();
      setSecret(details.sharedSecret);
      setUri(details.getSetupUri('Blanket Run', email ?? 'account').toString());
    } catch (e: unknown) {
      setErr((e as Error).message ?? 'Could not start MFA setup');
    } finally {
      setBusy(false);
    }
  }

  async function verify(e: React.FormEvent) {
    e.preventDefault();
    setBusy(true); setErr(null);
    try {
      await verifyTOTPSetup({ code: code.trim() });
      await updateMFAPreference({ totp: 'PREFERRED' });
      setDone(true);
      // Force re-authentication so the next session is MFA-challenged (global revokes refresh tokens).
      // Do NOT fail open: if revocation fails, keep the user here with a clear instruction rather than
      // silently proceeding as though they had re-authenticated.
      let revoked = false;
      for (let attempt = 0; attempt < 2 && !revoked; attempt++) {
        try { await signOut({ global: true }); revoked = true; } catch { /* retry once */ }
      }
      if (revoked) {
        onReauth?.();   // return to the login screen; next sign-in is MFA-challenged
      } else {
        setErr('MFA is enabled, but we could not sign you out automatically. Use the "Sign out" '
          + 'button at the top, then sign in again to activate admin access.');
      }
    } catch (e: unknown) {
      setErr((e as Error).message ?? 'Code did not verify - try the next one from your app');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="card" style={{ marginBottom: 18 }}>
      <div className="section-title" style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
        <span>Authenticator app (MFA)</span>
        <button className="ghost sm" onClick={() => setOpen((o) => !o)}>{open ? 'Hide' : 'Set up'}</button>
      </div>
      <div className="sub">Required for admin access. Enroll an authenticator app, then sign out and back in.</div>

      {open && !done && (
        <div style={{ marginTop: 12 }}>
          {!secret ? (
            <button disabled={busy} onClick={begin}>{busy ? 'Starting…' : 'Start setup'}</button>
          ) : (
            <>
              <div className="hint">1. Add this account to your authenticator app (Google Authenticator, etc.).</div>
              <p className="sub" style={{ margin: '8px 0 2px' }}>Secret key (if you cannot scan):</p>
              <code className="mono" style={{ wordBreak: 'break-all' }}>{secret}</code>
              {uri && <p style={{ marginTop: 8 }}><a href={uri}>Open in authenticator app</a></p>}
              <form onSubmit={verify} style={{ marginTop: 12 }}>
                <label>2. Enter the 6-digit code from the app</label>
                <input inputMode="numeric" pattern="[0-9]*" maxLength={6} value={code}
                  onChange={(e) => setCode(e.target.value)} required />
                <button className="row" type="submit" disabled={busy}>{busy ? 'Verifying…' : 'Verify and enable'}</button>
              </form>
            </>
          )}
        </div>
      )}

      {done && (
        <div className="msg" style={{ marginTop: 10, color: '#0d804d' }}>
          MFA enabled. Sign out and sign back in to activate admin access.
        </div>
      )}
      {err && <div className="msg err" style={{ marginTop: 10 }}>{err}</div>}
    </div>
  );
}

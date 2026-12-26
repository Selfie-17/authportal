import React, { useEffect, useState } from 'react';
import AuthLayout, { AuthSubmitButton } from '../components/AuthLayout';
import InputField from '../components/InputField';
import { authService } from '../services/authService';

export default function ResetPasswordPage() {
  const [token] = useState(() => new URLSearchParams(window.location.hash.slice(1)).get('token'));
  const [password, setPassword] = useState('');
  const [confirmation, setConfirmation] = useState('');
  const [done, setDone] = useState(false);
  const [error, setError] = useState(token ? '' : 'This reset link is incomplete. Request a new one.');
  const [busy, setBusy] = useState(false);

  // Keep the token out of the browser history.
  useEffect(() => window.history.replaceState(null, '', window.location.pathname), []);

  async function submit(event) {
    event.preventDefault();
    if (password !== confirmation) {
      setError('The two passwords do not match.');
      return;
    }
    setBusy(true);
    setError('');
    try {
      await authService.resetPassword(token, password);
      authService.clearAuth();
      setDone(true);
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <AuthLayout title="Choose a new password">
      {done ? (
        <div className="alert-success" role="status">Your password was changed. Sign in with the new password.</div>
      ) : (
        <form className="auth-form" onSubmit={submit}>
          {error && <div className="alert-error" role="alert">{error}</div>}
          <InputField
            label="New password"
            id="reset-password"
            name="password"
            type="password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            helperText="Use at least 8 characters."
            autoComplete="new-password"
            required
            disabled={busy || !token}
          />
          <InputField
            label="Repeat new password"
            id="reset-confirmation"
            name="confirmation"
            type="password"
            value={confirmation}
            onChange={(event) => setConfirmation(event.target.value)}
            autoComplete="new-password"
            required
            disabled={busy || !token}
          />
          <AuthSubmitButton busy={busy} label="Change password" busyLabel="Changing…" />
        </form>
      )}
    </AuthLayout>
  );
}

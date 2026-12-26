import React, { useState } from 'react';
import AuthLayout, { AuthSubmitButton } from '../components/AuthLayout';
import InputField from '../components/InputField';
import { authService } from '../services/authService';

export default function ForgotPasswordPage() {
  const [email, setEmail] = useState('');
  const [sent, setSent] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function submit(event) {
    event.preventDefault();
    setBusy(true);
    setError('');
    try {
      setSent((await authService.requestPasswordReset(email.trim())).message);
    } catch (failure) {
      setError(failure.errors?.email || failure.message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <AuthLayout title="Reset your password" description="Get a reset link by email.">
      {sent ? (
        <div className="alert-success" role="status">{sent}</div>
      ) : (
        <form className="auth-form" onSubmit={submit}>
          {error && <div className="alert-error" role="alert">{error}</div>}
          <InputField
            label="Institutional email"
            id="forgot-email"
            name="email"
            type="email"
            value={email}
            onChange={(event) => setEmail(event.target.value)}
            placeholder="Enter your email address"
            autoComplete="email"
            required
            disabled={busy}
          />
          <AuthSubmitButton busy={busy} label="Send reset link" busyLabel="Sending…" />
        </form>
      )}
    </AuthLayout>
  );
}

import React from 'react';
import { useSearchParams } from 'react-router-dom';
import AuthLayout from '../components/AuthLayout';
import LoginForm from '../components/LoginForm';

/**
 * Login Page view integrating form, Google button, and institutional layout.
 */
export default function LoginPage() {
  const [searchParams] = useSearchParams();
  const oauthError = searchParams.get('message') || (searchParams.get('error') ? 'Google authentication failed. Please verify your institutional account or contact administrator.' : null);

  return (
    <AuthLayout
      title="Welcome back"
      description="Sign in with your institutional account."
      footerText="Don't have an account?"
      footerLinkText="Create an account"
      footerLinkTo="/register"
    >
      {oauthError && (
        <div className="alert-error" role="alert">
          <div>
            <strong>Sign-in failed</strong>
            <p style={{ margin: '0.25rem 0 0', fontSize: '0.875rem' }}>{oauthError}</p>
          </div>
        </div>
      )}
      <LoginForm />
    </AuthLayout>
  );
}

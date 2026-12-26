import React from 'react';
import { Link, useMatch } from 'react-router-dom';
import GoogleButton from './GoogleButton';

export function AuthSubmitButton({ busy, label, busyLabel }) {
  return (
    <button type="submit" className="btn-primary" disabled={busy}>
      {busy && <span className="spinner" aria-hidden="true" />}
      {busy ? busyLabel : label}
      {!busy && (
        <svg width="19" height="19" viewBox="0 0 24 24" fill="none" stroke="currentColor"
          strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M4 12h16m-7-7 7 7-7 7" />
        </svg>
      )}
    </button>
  );
}

export default function AuthLayout({
  title,
  description,
  google = false,
  children,
}) {
  const isLogin = Boolean(useMatch('/login'));
  return (
    <div className="auth-container">
      <header className={isLogin ? 'auth-header login-gradient' : 'auth-header'}>
        <Link to="/login" className="auth-brand" aria-label="RGUKT Lab Portal home">
          <img src="/portal.svg#light" width="72" height="63" alt="" />
          <span className="auth-brand-name">RGUKT <span>Lab Portal</span></span>
          <span className="auth-subtitle">Rajiv Gandhi University of Knowledge Technologies</span>
        </Link>
      </header>
      <main className="auth-content">
        <div className="auth-card-wrapper">
          <h1 className="auth-card-title">{title}</h1>
          {description && <p className="auth-card-desc">{description}</p>}
          {children}
          {google ? (
            <>
              <div className="auth-divider">or</div>
              <GoogleButton />
            </>
          ) : (
            <p className="auth-footer"><Link to="/login">Back to sign in</Link></p>
          )}
        </div>
      </main>
    </div>
  );
}

import React from 'react';

/** Shown in place of a list that could not be loaded, so a failure never looks like an empty list. */
export default function LoadFailure({ message, onRetry }) {
  return (
    <div role="alert" style={{ textAlign: 'center', padding: '3.5rem 1rem', color: '#64748b' }}>
      <h4 style={{ color: '#1e293b', marginBottom: '0.25rem' }}>This list could not be loaded</h4>
      <p style={{ fontSize: '0.85rem', marginBottom: '1rem' }}>{message}</p>
      <button type="button" className="btn-secondary" onClick={onRetry}>Try again</button>
    </div>
  );
}

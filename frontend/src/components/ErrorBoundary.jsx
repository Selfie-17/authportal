import React from 'react';

/** Failed downloads of page files: normal after the portal was updated while a tab stayed open. */
const isOldVersion = (error) => /dynamically imported module|importing a module script|preload CSS|Loading chunk/i.test(error?.message || '');

/** Replaces the blank page React leaves after an unexpected error. */
export default class ErrorBoundary extends React.Component {
  state = { error: null };

  static getDerivedStateFromError(error) {
    return { error };
  }

  componentDidCatch(error, info) {
    console.error('Page error', error, info.componentStack);
  }

  componentDidUpdate(previous) {
    // Going to another page clears the error.
    if (this.state.error && previous.resetKey !== this.props.resetKey) this.setState({ error: null });
  }

  render() {
    if (!this.state.error) return this.props.children;
    const updated = isOldVersion(this.state.error);
    return (
      <main role="alert" style={{ minHeight: '100vh', display: 'grid', placeContent: 'center', textAlign: 'center', padding: '1.5rem', color: '#334155' }}>
        <h1 style={{ fontSize: '1.25rem', marginBottom: '0.5rem' }}>
          {updated ? 'This page could not be downloaded' : 'Something went wrong on this page'}
        </h1>
        <p style={{ marginBottom: '1rem' }}>
          {updated
            ? 'The portal may have been updated, or the connection was lost. Reload to continue.'
            : 'Your saved work is not affected. Reload the page, or go back to the home page.'}
        </p>
        <div style={{ display: 'flex', gap: '0.75rem', justifyContent: 'center' }}>
          <button type="button" className="btn-primary" onClick={() => window.location.reload()}>Reload</button>
          <a className="btn-secondary" href="/">Home</a>
        </div>
      </main>
    );
  }
}

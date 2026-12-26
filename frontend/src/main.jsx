import React from 'react';
import ReactDOM from 'react-dom/client';
import App from './App.jsx';
import ErrorBoundary from './components/ErrorBoundary.jsx';
import './styles/index.css';
import { watchSession } from './services/session';
import { watchUnsaved } from './utils/unsaved';

watchSession();
watchUnsaved();

// After an update, an open tab asks for page files that no longer exist. Reload once to get the new ones.
window.addEventListener('vite:preloadError', (event) => {
  const last = Number(sessionStorage.getItem('reloadedForUpdate') || 0);
  if (Date.now() - last < 60_000) return; // still failing: the error page is shown instead
  sessionStorage.setItem('reloadedForUpdate', String(Date.now()));
  event.preventDefault();
  window.location.reload();
});

ReactDOM.createRoot(document.getElementById('root')).render(
  <React.StrictMode>
    <ErrorBoundary>
      <App />
    </ErrorBoundary>
  </React.StrictMode>
);

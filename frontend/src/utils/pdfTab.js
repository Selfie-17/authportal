import { escapeHtml } from './safeHtml';

/** Opens the tab at once, during the click, so that popup blockers allow it. */
export function openPdfTab(name) {
  const tab = window.open('about:blank', '_blank');
  tab?.document.write(
    `<!DOCTYPE html><html><head><title>Loading ${escapeHtml(name)}...</title><style>body{font-family:system-ui,sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;margin:0;background:#f8fafc;color:#334155;}</style></head><body><div style="text-align:center;"><div style="font-size:2.5rem;margin-bottom:1rem;">📄</div><h3 style="margin:0 0 0.5rem;">Loading Student PDF Report...</h3><p style="color:#64748b;font-size:0.9rem;margin:0;">Streaming securely from storage...</p></div></body></html>`
  );
  return tab;
}

export function showPdfTabError(tab, message) {
  if (!tab || tab.closed) return;
  tab.document.body.innerHTML = `<div style="text-align:center;padding:2rem;font-family:system-ui,sans-serif;color:#dc2626;"><h3>Failed to Load PDF</h3><p>${escapeHtml(message)}</p></div>`;
}

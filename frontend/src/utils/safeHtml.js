import DOMPurify from 'dompurify';

/**
 * Makes HTML from reports, PDF text or typed messages safe to show. Call it last,
 * after highlighting and formulas, so that nothing unsafe can be put together afterwards.
 */
export function safeHtml(html) {
  return DOMPurify.sanitize(html || '', {
    USE_PROFILES: { html: true, mathMl: true, svg: true },
    FORBID_TAGS: ['style', 'form', 'input', 'button', 'textarea', 'select', 'audio', 'video'],
    // KaTeX keeps the original formula in an annotation.
    ADD_TAGS: ['semantics', 'annotation'],
  });
}

export function escapeHtml(text) {
  return String(text ?? '').replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
}

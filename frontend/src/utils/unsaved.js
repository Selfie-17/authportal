/**
 * Changes the server has not confirmed yet, by record. They live only in the memory of this page: academic
 * content is never written to the browser's storage, so closing or reloading the page ends them, after a warning.
 */
const changes = new Map();
const senders = new Set();

export const unsaved = {
  keep: (key, change) => { changes.set(key, change); },
  get: (key) => changes.get(key),
  /** With `change`, only if nothing newer has replaced it. */
  drop: (key, change) => { if (change === undefined || changes.get(key) === change) changes.delete(key); },
  any: () => changes.size > 0,
  clear: () => changes.clear(),
  /** Registers what must be sent at once when the page is about to close. Returns the function that ends it. */
  onLeave: (send) => { senders.add(send); return () => senders.delete(send); },
};

const sendAll = () => senders.forEach((send) => send());

/** Warns before the page is closed or reloaded with unsaved changes. */
export function watchUnsaved(target = window) {
  target.addEventListener('beforeunload', (event) => {
    sendAll();
    if (unsaved.any()) event.preventDefault();
  });
  target.addEventListener('pagehide', sendAll);
}

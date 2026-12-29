import { useEffect, useState } from 'react';

/** Counts up every minute while the page is visible, and when someone comes back to it after a while. */
export function useBackgroundTick(everyMs = 60_000) {
  const [tick, setTick] = useState(0);
  useEffect(() => {
    let last = Date.now();
    const count = () => {
      if (document.hidden) return;
      last = Date.now();
      setTick((n) => n + 1);
    };
    const back = () => { if (Date.now() - last > everyMs / 2) count(); };
    const timer = setInterval(count, everyMs);
    document.addEventListener('visibilitychange', back);
    return () => { clearInterval(timer); document.removeEventListener('visibilitychange', back); };
  }, [everyMs]);
  return tick;
}

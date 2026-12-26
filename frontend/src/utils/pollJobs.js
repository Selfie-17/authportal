/**
 * Loads a job list and keeps it fresh while something is still running.
 * After a failed request it tries again, waiting longer each time (up to a minute), until it recovers.
 * Returns a function that stops it.
 */
export function pollJobs({ load, isRunning, onData, onError, everyMs = 10000 }) {
  const controller = new AbortController();
  let timer;
  let failures = 0;
  let running = true;

  async function tick() {
    if (document.hidden) {
      timer = setTimeout(tick, everyMs);
      return;
    }
    try {
      const jobs = await load(controller.signal);
      if (controller.signal.aborted) return;
      failures = 0;
      running = jobs.some(isRunning);
      onData(jobs);
    } catch (error) {
      if (controller.signal.aborted) return;
      failures += 1;
      onError(error);
    }
    if (failures) timer = setTimeout(tick, Math.min(60000, everyMs * 2 ** (failures - 1)));
    else if (running) timer = setTimeout(tick, everyMs);
  }

  tick();
  return () => {
    controller.abort();
    clearTimeout(timer);
  };
}

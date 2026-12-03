import { useEffect, useState } from 'react';
import { parseUtc } from '../../shared/time';

type Translate = (key: string, options?: Record<string, unknown>) => string;

/**
 * Seconds an Agent has spent on a message: from the trigger message to `until` (the reply's
 * send time), or to now while `running`. Both ends are stored message times, so a finished
 * reply shows the same duration after a reload. Unknown when the trigger is not loaded.
 */
export function useElapsed(since?: string, until?: string, running = false) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!running || until || !since) return;
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [running, until, since]);
  if (!since || (!until && !running)) return undefined;
  const end = until ? parseUtc(until).getTime() : now;
  return Math.max(0, Math.floor((end - parseUtc(since).getTime()) / 1000));
}

export function formatDuration(seconds: number, t: Translate) {
  if (seconds < 60) return t('duration.seconds', { s: seconds });
  if (seconds < 3600)
    return t('duration.minutes', { m: Math.floor(seconds / 60), s: seconds % 60 });
  return t('duration.hours', {
    h: Math.floor(seconds / 3600),
    m: Math.floor((seconds % 3600) / 60),
  });
}

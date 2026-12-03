export function parseUtc(value: string): Date {
  if (!/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(value))
    throw new Error('Invalid UTC timestamp');
  const date = new Date(value.replace(' ', 'T') + 'Z');
  if (
    !Number.isFinite(date.getTime()) ||
    date.toISOString().slice(0, 19).replace('T', ' ') !== value
  )
    throw new Error('Invalid UTC calendar date');
  return date;
}
export function formatTime(value: string, timeZone: string): string {
  const parts = new Intl.DateTimeFormat('en-GB', {
    timeZone,
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(parseUtc(value));
  const get = (type: Intl.DateTimeFormatPartTypes) =>
    parts.find((part) => part.type === type)?.value;
  return `${get('year')}-${get('month')}-${get('day')} ${get('hour')}:${get('minute')}:${get('second')}`;
}

type Translate = (key: string) => string;
const utcNow = (now: Date) => now.toISOString().slice(0, 19).replace('T', ' ');
/** Calendar day of `value` relative to today in the display zone: 0 today, 1 yesterday. */
function daysAgo(value: string, timeZone: string, now: Date) {
  const day = (stamp: string) =>
    Date.parse(formatTime(stamp, timeZone).slice(0, 10) + 'T00:00:00Z');
  return Math.round((day(utcNow(now)) - day(value)) / 86_400_000);
}

/** Conversation-list time: clock time today, then "Yesterday", then the date. */
/** List time: HH:mm today, "Yesterday", the weekday within a week, then the date. */
export function shortTime(
  value: string,
  timeZone: string,
  t: Translate,
  language: string,
  now = new Date(),
) {
  const local = formatTime(value, timeZone);
  const age = daysAgo(value, timeZone, now);
  if (age === 0) return local.slice(11, 16);
  if (age === 1) return t('Yesterday');
  if (age > 1 && age < 7)
    return new Intl.DateTimeFormat(language, { timeZone: 'UTC', weekday: 'short' }).format(
      new Date(local.slice(0, 10) + 'T00:00:00Z'),
    );
  return local.slice(0, 4) === formatTime(utcNow(now), timeZone).slice(0, 4)
    ? local.slice(5, 10)
    : local.slice(0, 10);
}

/** Calendar day heading without clock time, for example "Today", "Yesterday", or "November 10". */
export function dayOnlyLabel(
  value: string,
  timeZone: string,
  t: Translate,
  language: string,
  now = new Date(),
) {
  const local = formatTime(value, timeZone);
  const sameYear = local.slice(0, 4) === formatTime(utcNow(now), timeZone).slice(0, 4);
  const date = new Intl.DateTimeFormat(language, {
    timeZone: 'UTC',
    month: 'long',
    day: 'numeric',
    ...(sameYear ? {} : { year: 'numeric' }),
  }).format(new Date(local.slice(0, 10) + 'T00:00:00Z'));
  const age = daysAgo(value, timeZone, now);
  return age === 0 ? t('Today') : age === 1 ? t('Yesterday') : date;
}

/** Day separator in a conversation with the time of its first message, for example "Today 10:24". */
export function dayLabel(
  value: string,
  timeZone: string,
  t: Translate,
  language: string,
  now = new Date(),
) {
  const local = formatTime(value, timeZone);
  return `${dayOnlyLabel(value, timeZone, t, language, now)} ${local.slice(11, 16)}`;
}

/** Message time: HH:mm today, MM-dd HH:mm earlier this year, otherwise with the year. */
export function messageTime(value: string, timeZone: string, now = new Date()) {
  const local = formatTime(value, timeZone);
  const today = formatTime(utcNow(now), timeZone);
  if (local.slice(0, 10) === today.slice(0, 10)) return local.slice(11, 16);
  if (local.slice(0, 4) === today.slice(0, 4)) return local.slice(5, 16);
  return local.slice(0, 16);
}

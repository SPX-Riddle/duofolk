import { expect, it } from 'vitest';
import { dayLabel, messageTime, shortTime } from './time';

const t = (key: string) => ({ Today: '今天', Yesterday: '昨天' })[key] ?? key;
const now = new Date('2026-11-10T03:00:00Z'); // 11:00 in Shanghai

it('shortens list times by calendar day in the display zone', () => {
  expect(shortTime('2026-11-10 01:05:00', 'Asia/Shanghai', t, 'zh-CN', now)).toBe('09:05');
  expect(shortTime('2026-11-09 15:59:00', 'Asia/Shanghai', t, 'zh-CN', now)).toBe('昨天');
  expect(shortTime('2026-11-06 08:00:00', 'Asia/Shanghai', t, 'zh-CN', now)).toBe('周五');
  expect(shortTime('2026-11-06 08:00:00', 'Asia/Shanghai', t, 'en', now)).toBe('Fri');
  expect(shortTime('2026-11-01 08:00:00', 'Asia/Shanghai', t, 'zh-CN', now)).toBe('11-01');
  expect(shortTime('2025-12-31 08:00:00', 'Asia/Shanghai', t, 'zh-CN', now)).toBe('2025-12-31');
});

it('labels day separators with today, yesterday and the localized date', () => {
  expect(dayLabel('2026-11-10 01:00:00', 'Asia/Shanghai', t, 'zh-CN', now)).toBe('今天 09:00');
  expect(dayLabel('2026-11-09 01:00:00', 'Asia/Shanghai', t, 'en', now)).toBe('昨天 09:00');
  expect(dayLabel('2025-03-02 01:00:00', 'Asia/Shanghai', t, 'en', now)).toBe(
    'March 2, 2025 09:00',
  );
});

it('shortens message times to the clock today and adds the date or year when needed', () => {
  expect(messageTime('2026-11-10 01:05:00', 'Asia/Shanghai', now)).toBe('09:05');
  expect(messageTime('2026-11-09 15:59:00', 'Asia/Shanghai', now)).toBe('11-09 23:59');
  expect(messageTime('2025-12-31 08:00:00', 'Asia/Shanghai', now)).toBe('2025-12-31 16:00');
});

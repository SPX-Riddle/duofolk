import { describe, expect, it } from 'vitest';
import { readConfig, normalizeBasePath, parseConfigScript, validateLimits, config } from './config';
import { parseUtc, formatTime } from './shared/time';
describe('deployment configuration', () => {
  it.each(['', '/', '/chat', '/nested/chat/'])('normalizes prefix %s', (path) => {
    const cfg = readConfig({ basePath: path });
    expect(cfg.apiBaseUrl).toBe(path.replace(/\/$/, ''));
  });
  it.each(['//evil.example', 'https://evil.example', '/x/../admin', '/x?y', '/x\\y', '/x//y'])(
    'rejects malformed prefix %s',
    (path) => expect(() => normalizeBasePath(path)).toThrow(),
  );
  it('rejects a long malformed prefix in linear time', () => {
    const started = performance.now();
    expect(() => normalizeBasePath('/' + 'a'.repeat(50_000) + '!')).toThrow();
    expect(performance.now() - started).toBeLessThan(1000);
  });
  it('fails closed for cross-origin API and invalid limits', () => {
    expect(() => readConfig({ apiBaseUrl: 'https://evil.example' })).toThrow();
    expect(() => validateLimits({ ...config.limits, maxTextCodePoints: 16001 })).toThrow();
    expect(() => validateLimits({ ...config.limits, webSyncIntervalSeconds: 9 })).toThrow();
    expect(() => validateLimits({ ...config.limits, pingIntervalSeconds: 100 })).toThrow();
  });
  it('parses JSON config without executing script', () => {
    expect(
      parseConfigScript('window.__DUOFOLK_CONFIG__ = {"basePath":"/a/b","version":"2"};').version,
    ).toBe('2');
    expect(() => parseConfigScript('window.__DUOFOLK_CONFIG__ = {}; alert(1);')).toThrow();
    expect(() => parseConfigScript('window.__DUOFOLK_CONFIG__ = {version: "2"};')).toThrow();
  });
});
describe('UTC wire dates', () => {
  it.each([
    '2026-02-29 10:00:00',
    '2026-04-31 10:00:00',
    '2026-11-04T10:00:00Z',
    '2026-11-04 24:00:00',
    'invalid',
  ])('rejects %s', (value) => expect(() => parseUtc(value)).toThrow());
  it('uses the instance zone independent of the browser', () => {
    expect(formatTime('2026-11-04 10:03:05', 'Asia/Shanghai')).toBe('2026-11-04 18:03:05');
    expect(formatTime('2026-11-04 10:03:05', 'UTC')).toBe('2026-11-04 10:03:05');
    expect(parseUtc('2024-02-29 00:00:00').toISOString()).toBe('2024-02-29T00:00:00.000Z');
  });
});

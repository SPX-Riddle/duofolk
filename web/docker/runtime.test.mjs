import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile, writeFile, mkdir, mkdtemp, rm } from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { runtimeConfig, renderWeb, contentPolicy, limits } from './runtime.mjs';
test('runtime configuration supports root and nested deployments and bounded overrides', () => {
  const root = runtimeConfig({ PUBLIC_BASE_URL: 'https://example.test' }, limits, '0.1.0');
  assert.equal(root.basePath, '');
  assert.equal(root.displayTimeZone, 'Asia/Shanghai');
  assert.equal(root.registrationMode, 'open');
  const nested = runtimeConfig(
    {
      PUBLIC_BASE_URL: 'http://localhost:8080/team/chat',
      DISPLAY_TIME_ZONE: 'America/New_York',
      MAX_FILE_BYTES: '1024',
      WEB_SYNC_INTERVAL_SECONDS: '10',
    },
    limits,
    '0.1.0-rc.1',
  );
  assert.equal(nested.apiBaseUrl, '/team/chat');
  assert.equal(nested.limits.maxFileBytes, 1024);
  assert.equal(nested.limits.webSyncIntervalSeconds, 10);
  for (const overrides of [
    { PUBLIC_BASE_URL: '' },
    { DISPLAY_TIME_ZONE: 'bad/zone' },
    { REGISTRATION_MODE: 'wrong' },
    { MAX_FILE_BYTES: '20971521' },
    { WEB_SYNC_INTERVAL_SECONDS: '9' },
    { MAX_TEXT_CODE_POINTS: '1.1' },
  ]) {
    assert.throws(() =>
      runtimeConfig({ PUBLIC_BASE_URL: 'http://localhost:8080', ...overrides }, limits, '0.1.0'),
    );
  }
});
test('CSP permits only the instance socket and explicit storage origins', () => {
  assert.ok(contentPolicy('http://localhost:8080/chat').includes('ws://localhost:8080'));
  const policy = contentPolicy('https://example.test', 'https://storage.example.test');
  assert.ok(policy.includes('wss://example.test'));
  assert.ok(policy.includes('https://storage.example.test'));
  // The stylesheet embeds small SVG icons as data URLs; scripts stay restricted to the instance.
  assert.ok(policy.includes("img-src 'self' blob: data:"));
  assert.ok(policy.includes("script-src 'self';"));
  for (const bad of [
    'https://example.test/',
    'https://a:b@example.test',
    'https://example.test/x',
    'https://example.test;script-src *',
  ])
    assert.throws(() => contentPolicy('https://example.test', bad));
});
test('rendering replaces every HTML prefix and writes non-executable JSON config and installers', async (t) => {
  const temp = await mkdtemp(path.join(os.tmpdir(), 'duofolk-web-config-'));
  t.after(() => rm(temp, { recursive: true, force: true }));
  const source = path.join(temp, 'source'),
    output = path.join(temp, 'output');
  await mkdir(source);
  await mkdir(path.join(source, 'assets'));
  await mkdir(path.join(source, 'connector'));
  await writeFile(path.join(source, 'version'), '0.1.0-rc.1\n');
  await writeFile(
    path.join(source, 'index.html'),
    '<script src="__DUOFOLK_BASE_PATH__/config.js"></script><script src="__DUOFOLK_BASE_PATH__/assets/main.js"></script>',
  );
  const env = { PUBLIC_BASE_URL: 'http://localhost:8080/team/chat' };
  await renderWeb(source, output, env);
  await renderWeb(source, output, env);
  const html = await readFile(path.join(output, 'team/chat/index.html'), 'utf8');
  assert.ok(!html.includes('__DUOFOLK'));
  assert.ok(html.includes('/team/chat/assets/main.js'));
  const config = await readFile(path.join(output, 'team/chat/config.js'), 'utf8');
  assert.equal(
    JSON.parse(config.replace(/^window\.__DUOFOLK_CONFIG__ = /, '').replace(/;\s*$/, '')).basePath,
    '/team/chat',
  );
  assert.ok(
    (await readFile(path.join(output, 'team/chat/connect.md'), 'utf8')).includes(
      env.PUBLIC_BASE_URL,
    ),
  );
});

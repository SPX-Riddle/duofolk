import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
import { instanceURL, renderInstallers } from './installers.mjs';

test('root, nested prefixes, ports and IPv6 render literal instance addresses', async (t) => {
  const out = await mkdtemp(path.join(os.tmpdir(), 'duofolk-render-'));
  t.after(() => rm(out, { recursive: true, force: true }));
  for (const url of [
    'http://localhost:8080',
    'https://example.test/chat',
    'http://example.test/team/chat/',
    'http://[::1]:8080/chat',
  ]) {
    await renderInstallers(url, out);
    for (const file of ['install.sh', 'install.ps1', 'connect.md']) {
      const text = await readFile(path.join(out, file), 'utf8');
      assert.ok(text.includes(instanceURL(url)));
      assert.ok(!text.includes('{{BASE_URL}}'));
      assert.ok(!text.includes('skill-command'), `${file} exposes validation annotations`);
    }
  }
});
test('URLs cannot inject code into rendered installers', () => {
  for (const url of [
    'file:///tmp',
    "https://x.test/';print(1)",
    'https://x.test/$HOME',
    'https://x.test/$(id)',
    'https://x.test/`id`',
    'https://x.test/?next=1',
    'https://a:b@x.test',
    'https://x.test/#x',
    'https://x.test/a%2Fb',
    'https://x.test/a/../b',
    'https://x.test/\n',
    'https://x.test//a',
  ]) {
    assert.throws(() => instanceURL(url), undefined, url);
  }
});

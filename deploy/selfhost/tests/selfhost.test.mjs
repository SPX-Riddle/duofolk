import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { readFile, writeFile, mkdtemp, rm, stat } from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';
const root = new URL('../../../', import.meta.url).pathname;

test('entrypoints derive the prefix and reject unsafe or contradictory configuration', () => {
  for (const [url, expected] of [
    ['http://localhost:8080', ''],
    ['https://example.test/', ''],
    ['http://localhost:8080/team/chat', '/team/chat'],
    ['http://[::1]:8080/team', '/team'],
  ]) {
    const output = execFileSync(
      'sh',
      ['-c', '. deploy/selfhost/nginx/base-url.sh; printf "%s" "$DUOFOLK_BASE_PATH"'],
      { cwd: root, env: { ...process.env, PUBLIC_BASE_URL: url, BASE_PATH: '' }, encoding: 'utf8' },
    );
    assert.equal(output, expected);
  }
  for (const url of [
    '',
    'ftp://host/path',
    'http://user:pass@host/path',
    'http://host/a;bad',
    'http://host/../a',
    'http://host/a//b',
    'http://host/path?x=1',
    'http://host/$(id)',
  ]) {
    const result = spawnSync('sh', ['-c', '. deploy/selfhost/nginx/base-url.sh'], {
      cwd: root,
      env: { ...process.env, PUBLIC_BASE_URL: url, BASE_PATH: '' },
    });
    assert.notEqual(result.status, 0, url);
  }
  assert.notEqual(
    spawnSync('sh', ['-c', '. deploy/selfhost/nginx/base-url.sh'], {
      cwd: root,
      env: { ...process.env, PUBLIC_BASE_URL: 'http://host/chat', BASE_PATH: '/other' },
    }).status,
    0,
  );
});
// prepare-env.sh creates random values and keys in a Docker container.
test('setup generates the internal secrets once and keeps configured values on rerun', async (t) => {
  const dir = await mkdtemp(path.join(os.tmpdir(), 'duofolk-setup-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  await writeFile(
    path.join(dir, '.env.example'),
    'PUBLIC_BASE_URL=\nS3_ACCESS_KEY=\nS3_SECRET_KEY=\nINTERNAL_SECRET=\nROCKETMQ_ACCESS_KEY=\nROCKETMQ_SECRET_KEY=\nMYSQL_PASSWORD=\nREDIS_PASSWORD=\nES_PASSWORD=\nADMIN_INITIAL_PASSWORD=keep-this-configured-value\n',
  );
  execFileSync('sh', ['deploy/selfhost/prepare-env.sh', dir], { cwd: root });
  const first = await readFile(path.join(dir, '.env'), 'utf8');
  for (const key of [
    'INTERNAL_SECRET',
    'MYSQL_PASSWORD',
    'REDIS_PASSWORD',
    'ES_PASSWORD',
    'ROCKETMQ_ACCESS_KEY',
    'ROCKETMQ_SECRET_KEY',
    'S3_ACCESS_KEY',
    'S3_SECRET_KEY',
  ]) {
    assert.match(first, new RegExp(`^${key}=[a-f0-9]{64}$`, 'm'));
  }
  execFileSync('sh', ['deploy/selfhost/prepare-env.sh', dir], { cwd: root });
  assert.equal(await readFile(path.join(dir, '.env'), 'utf8'), first);
  assert.ok(first.includes('ADMIN_INITIAL_PASSWORD=keep-this-configured-value'));
  assert.equal((await stat(path.join(dir, '.env'))).mode & 0o777, 0o600);
  assert.equal((await stat(path.join(dir, '.secrets/s3.json'))).mode & 0o777, 0o600);
  const s3 = JSON.parse(await readFile(path.join(dir, '.secrets/s3.json'), 'utf8'));
  assert.deepEqual(s3.identities.find((i) => i.name === 'anonymous').actions, ['Read:avatars']);
  assert.match(s3.identities.find((i) => i.name === 'server').credentials[0].secretKey, /^[a-f0-9]{64}$/);
  const keys = JSON.parse(await readFile(path.join(dir, '.secrets/connector-keys/public.json'), 'utf8'));
  assert.equal(Buffer.from(keys.instance, 'base64').length, 32);
  assert.equal((await stat(path.join(dir, '.secrets/connector-signing.key'))).mode & 0o777, 0o600);
});

test('SeaweedFS health stays unready until filer and S3 are both reachable', async (t) => {
  const dir = await mkdtemp(path.join(os.tmpdir(), 'duofolk-storage-health-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  await writeFile(
    path.join(dir, 'wget'),
    '#!/bin/sh\ncase "$*" in *8888*) test "$FILER_READY" = 1;; *) exit 0;; esac\n',
    { mode: 0o700 },
  );
  await writeFile(path.join(dir, 'nc'), '#!/bin/sh\ntest "$S3_READY" = 1\n', { mode: 0o700 });
  const probe = (filer, s3) =>
    spawnSync('sh', ['deploy/selfhost/seaweedfs/health.sh'], {
      cwd: root,
      env: { ...process.env, PATH: dir + ':' + process.env.PATH, FILER_READY: filer, S3_READY: s3 },
    }).status;
  assert.notEqual(probe('0', '0'), 0);
  assert.notEqual(probe('1', '0'), 0);
  assert.equal(probe('1', '1'), 0);
});

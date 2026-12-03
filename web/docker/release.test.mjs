import test from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync } from 'node:crypto';
import { mkdtemp, writeFile, rm, mkdir, readdir, readFile } from 'node:fs/promises';
import { gunzipSync } from 'node:zlib';
import path from 'node:path';
import os from 'node:os';
import { prepareRelease, packageRelease } from './release.mjs';
import { makeManifest, platforms, signature, verifySignature } from './artifacts.mjs';

test('web packaging includes only signed artifacts and excludes private or unexpected input files', async (t) => {
  const directory = await mkdtemp(path.join(os.tmpdir(), 'duofolk-image-release-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const source = path.join(directory, 'source');
  await mkdir(source);
  const { publicKey, privateKey } = generateKeyPairSync('ed25519');
  const keys = {
    test: publicKey.export({ type: 'spki', format: 'der' }).subarray(-32).toString('base64'),
  };
  const privateBytes = privateKey
    .export({ type: 'pkcs8', format: 'der' })
    .subarray(-32)
    .toString('base64');
  for (const p of platforms)
    await writeFile(
      path.join(source, `duofolk-0.1.0-${p}${p.startsWith('windows') ? '.exe' : ''}`),
      'fixture ' + p,
    );
  await writeFile(path.join(source, 'duofolk-skill-0.1.0.tar.gz'), 'fixture');
  const raw = Buffer.from(
    JSON.stringify(await makeManifest(source, '0.1.0', '2026-11-05 00:00:00')),
  );
  await writeFile(path.join(source, 'manifest.json'), raw);
  await writeFile(
    path.join(source, 'manifest.json.sig'),
    signature(raw, privateBytes, 'test', keys),
  );
  await writeFile(path.join(source, 'public.json'), JSON.stringify(keys));
  await writeFile(path.join(source, 'private.key'), 'must not ship');
  await writeFile(path.join(source, 'unexpected.txt'), 'must not ship');
  const destination = path.join(directory, 'clean');
  await prepareRelease(source, destination);
  const files = await readdir(destination);
  assert.equal(files.length, 10);
  assert.ok(!files.includes('private.key'));
  assert.ok(!files.includes('public.json'));
  assert.ok(!files.includes('unexpected.txt'));
  await writeFile(path.join(source, 'duofolk-0.1.0-linux-amd64'), 'tampered');
  await assert.rejects(prepareRelease(source, path.join(directory, 'bad')), /mismatch/);
});

test('instance packaging versions the skill and signs a manifest the image accepts', async (t) => {
  const directory = await mkdtemp(path.join(os.tmpdir(), 'duofolk-image-package-'));
  t.after(() => rm(directory, { recursive: true, force: true }));
  const artifacts = path.join(directory, 'artifacts');
  const skill = path.join(directory, 'skill');
  await mkdir(artifacts);
  await mkdir(path.join(skill, 'references'), { recursive: true });
  await writeFile(path.join(skill, 'SKILL.md'), '---\nname: duofolk\nversion: 0.0.0-dev\n---\n');
  for (const name of ['connector.md', 'friends.md', 'http.md', 'messages.md'])
    await writeFile(path.join(skill, 'references', name), name);
  for (const p of platforms)
    await writeFile(
      path.join(artifacts, `duofolk-0.2.0-${p}${p.startsWith('windows') ? '.exe' : ''}`),
      'build ' + p,
    );
  const { publicKey, privateKey } = generateKeyPairSync('ed25519');
  const keys = {
    instance: publicKey.export({ type: 'spki', format: 'der' }).subarray(-32).toString('base64'),
  };
  const seed = privateKey.export({ type: 'pkcs8', format: 'der' }).subarray(-32).toString('base64');
  await packageRelease({
    artifacts,
    skill,
    version: '0.2.0',
    keys,
    privateKey: seed,
    keyId: 'instance',
  });
  const raw = await readFile(path.join(artifacts, 'manifest.json'));
  verifySignature(raw, await readFile(path.join(artifacts, 'manifest.json.sig')), keys);
  assert.equal(JSON.parse(raw).skill.file, 'duofolk-skill-0.2.0.tar.gz');
  const skillArchive = gunzipSync(
    await readFile(path.join(artifacts, 'duofolk-skill-0.2.0.tar.gz')),
  );
  assert.ok(skillArchive.includes(Buffer.from('version: 0.2.0')));
  await prepareRelease(artifacts, path.join(directory, 'out'));
  assert.equal(await readFile(path.join(directory, 'out', 'version'), 'utf8'), '0.2.0\n');
});

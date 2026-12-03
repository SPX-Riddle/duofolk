import test from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync, createHash } from 'node:crypto';
import { mkdtemp, mkdir, writeFile, rm, readFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import {
  releaseVersion,
  validateKeys,
  signature,
  appendSignature,
  verifySignature,
  makeManifest,
  verifyArtifacts,
  skillArchive,
  platforms,
  checksums,
} from './artifacts.mjs';

test('release versions include prereleases and reject paths and noncanonical versions', () => {
  for (const version of ['0.0.1', '1.2.3-rc.1', '1.0.0-alpha-beta.10'])
    assert.equal(releaseVersion(version), version);
  for (const version of ['01.0.0', '../1.0.0', 'v1.2.3', '1.2', '1.2.3-rc.01', '1.2.3\n'])
    assert.throws(() => releaseVersion(version));
});
function pair() {
  const { publicKey, privateKey } = generateKeyPairSync('ed25519');
  return {
    private: privateKey.export({ format: 'der', type: 'pkcs8' }).subarray(-32).toString('base64'),
    public: publicKey.export({ format: 'der', type: 'spki' }).subarray(-32).toString('base64'),
  };
}
test('production keyrings reject development keys, missing keys and malformed public keys', () => {
  const key = pair();
  assert.throws(() => validateKeys({}));
  assert.throws(() => validateKeys({ development: key.public }));
  assert.throws(() => validateKeys({ prod: 'abc' }));
  assert.deepEqual(validateKeys({ development: key.public }, true), { development: key.public });
});
test('signature checks raw bytes, trusted identity and matching private key', () => {
  const key = pair(),
    other = pair(),
    keys = { test: key.public };
  const raw = Buffer.from('{"version":"1.2.3"}\n');
  const envelope = signature(raw, key.private, 'test', keys);
  verifySignature(raw, envelope, keys);
  assert.throws(() => verifySignature(Buffer.concat([raw, Buffer.from(' ')]), envelope, keys));
  assert.throws(() => verifySignature(raw, envelope, { unknown: other.public }));
  assert.throws(() => signature(raw, other.private, 'test', keys));
  assert.throws(() => signature(raw, key.private, 'missing', keys));
});
test('rotation preserves the old signature and adds a separately trusted key', () => {
  const old = pair(),
    next = pair(),
    keys = { old: old.public, next: next.public };
  const raw = Buffer.from('{}\n');
  const first = signature(raw, old.private, 'old', keys);
  const second = signature(raw, next.private, 'next', keys);
  const combined = appendSignature(raw, first, second, keys);
  verifySignature(raw, combined, { old: old.public });
  verifySignature(raw, combined, { next: next.public });
  assert.throws(() => appendSignature(raw, first, first, keys), /already/);
  assert.throws(() => appendSignature(Buffer.from('{}'), first, second, keys), /Untrusted/);
});
async function temporary(t) {
  const dir = await mkdtemp(path.join(os.tmpdir(), 'duofolk-artifacts-'));
  t.after(() => rm(dir, { recursive: true, force: true }));
  return dir;
}
test('manifest requires six artifacts, records bytes and refuses tampered artifacts', async (t) => {
  const dir = await temporary(t),
    version = '0.0.1-rc.1';
  for (const platform of platforms)
    await writeFile(
      path.join(
        dir,
        `duofolk-${version}-${platform}${platform.startsWith('windows') ? '.exe' : ''}`,
      ),
      platform,
    );
  await writeFile(path.join(dir, `duofolk-skill-${version}.tar.gz`), 'skill');
  const manifest = await makeManifest(dir, version, '2026-11-05 03:00:00');
  await assert.rejects(makeManifest(dir, version, '2026-02-30 03:00:00'), /UTC/);
  await verifyArtifacts(dir, manifest);
  assert.equal(
    manifest.connector['linux-amd64'].sha256,
    createHash('sha256').update('linux-amd64').digest('hex'),
  );
  await writeFile(path.join(dir, manifest.skill.file), 'wrong');
  await assert.rejects(verifyArtifacts(dir, manifest), /mismatch/);
  manifest.skill.file = '../private.key';
  await assert.rejects(verifyArtifacts(dir, manifest), /Unsafe/);
  await rm(path.join(dir, manifest.connector['linux-amd64'].file));
  await assert.rejects(makeManifest(dir, version, '2026-11-05 03:00:00'));
});
test('skill tar is deterministic and contains only five staged files under duofolk', async (t) => {
  const dir = await temporary(t);
  await mkdir(path.join(dir, 'references'));
  for (const file of [
    'SKILL.md',
    'references/connector.md',
    'references/friends.md',
    'references/http.md',
    'references/messages.md',
  ])
    await writeFile(path.join(dir, file), `original ${file}`);
  await writeFile(path.join(dir, 'private.key'), 'must not ship');
  const data = await skillArchive(dir);
  assert.deepEqual(data, await skillArchive(dir));
  const archive = path.join(dir, 'skill.tar.gz');
  await writeFile(archive, data);
  const listed = execFileSync('tar', ['-tzf', archive], { encoding: 'utf8' }).trim().split('\n');
  assert.equal(listed.length, 5);
  assert.ok(listed.every((name) => name.startsWith('duofolk/') && !name.includes('private')));
  await mkdir(path.join(dir, 'unpacked'));
  execFileSync('tar', ['-xzf', archive, '-C', path.join(dir, 'unpacked')]);
  assert.equal(
    await readFile(path.join(dir, 'unpacked/duofolk/SKILL.md'), 'utf8'),
    'original SKILL.md',
  );
});
test('checksums include signatures and are stable across repeat generation', async (t) => {
  const dir = await temporary(t);
  await writeFile(path.join(dir, 'manifest.json'), '{}\n');
  await writeFile(path.join(dir, 'manifest.json.sig'), '{"signatures":[]}\n');
  await checksums(dir);
  const first = await readFile(path.join(dir, 'SHA256SUMS'), 'utf8');
  await checksums(dir);
  assert.equal(await readFile(path.join(dir, 'SHA256SUMS'), 'utf8'), first);
  assert.equal(first.trim().split('\n').length, 2);
  assert.ok(first.includes('manifest.json.sig'));
});

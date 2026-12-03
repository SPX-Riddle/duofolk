import { createHash, createPrivateKey, createPublicKey, sign, verify } from 'node:crypto';
import { readFile, writeFile, stat, readdir } from 'node:fs/promises';
import path from 'node:path';
import { gzipSync } from 'node:zlib';

export const platforms = [
  'darwin-amd64',
  'darwin-arm64',
  'linux-amd64',
  'linux-arm64',
  'windows-amd64',
  'windows-arm64',
];
export function releaseVersion(value) {
  if (
    !/^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-[\da-zA-Z-]+(?:\.[\da-zA-Z-]+)*)?$/.test(value)
  )
    throw new Error('Invalid release version');
  const prerelease = value.slice(value.indexOf('-') + 1);
  if (value.includes('-') && prerelease.split('.').some((p) => /^0\d+$/.test(p)))
    throw new Error('Invalid numeric prerelease identifier');
  return value;
}
export function validateKeys(keys, development = false) {
  if (!keys || Array.isArray(keys) || Object.keys(keys).length === 0)
    throw new Error('An explicit public keyring is required');
  for (const [id, key] of Object.entries(keys)) {
    if (!/^[A-Za-z0-9_-]+$/.test(id) || (!development && /dev/i.test(id)))
      throw new Error('Development or invalid signing key ID');
    if (
      typeof key !== 'string' ||
      Buffer.from(key, 'base64').length !== 32 ||
      Buffer.from(key, 'base64').toString('base64') !== key
    )
      throw new Error('Invalid public key');
  }
  return keys;
}
export function privateKey(encoded) {
  const raw = Buffer.from(encoded.trim(), 'base64');
  if (![32, 64].includes(raw.length))
    throw new Error('Expected a base64 Ed25519 seed or private key');
  return createPrivateKey({
    key: Buffer.concat([
      Buffer.from('302e020100300506032b657004220420', 'hex'),
      raw.subarray(0, 32),
    ]),
    format: 'der',
    type: 'pkcs8',
  });
}
function publicKey(encoded) {
  return createPublicKey({
    key: Buffer.concat([
      Buffer.from('302a300506032b6570032100', 'hex'),
      Buffer.from(encoded, 'base64'),
    ]),
    format: 'der',
    type: 'spki',
  });
}
export function signature(raw, encodedPrivate, keyId, keys) {
  const key = privateKey(encodedPrivate);
  const actual = createPublicKey(key)
    .export({ format: 'der', type: 'spki' })
    .subarray(-32)
    .toString('base64');
  if (keys[keyId] !== actual)
    throw new Error('Signing key does not match the embedded public keyring');
  return Buffer.from(
    JSON.stringify({ signatures: [{ keyId, sig: sign(null, raw, key).toString('base64') }] }) +
      '\n',
  );
}
export function verifySignature(raw, envelope, keys) {
  const parsed = JSON.parse(envelope);
  if (
    !parsed.signatures?.some(
      (s) =>
        keys[s.keyId] && verify(null, raw, publicKey(keys[s.keyId]), Buffer.from(s.sig, 'base64')),
    )
  )
    throw new Error('Untrusted manifest signature');
}
export function appendSignature(raw, existing, addition, keys) {
  verifySignature(raw, existing, keys);
  verifySignature(raw, addition, keys);
  const signatures = JSON.parse(existing).signatures;
  const next = JSON.parse(addition).signatures[0];
  if (signatures.some((s) => s.keyId === next.keyId))
    throw new Error('This key has already signed the manifest');
  return Buffer.from(JSON.stringify({ signatures: [...signatures, next] }) + '\n');
}
export async function artifact(directory, file) {
  if (!/^[a-zA-Z0-9._-]+$/.test(file) || file.startsWith('.'))
    throw new Error('Unsafe artifact name');
  const data = await readFile(path.join(directory, file));
  if (!data.length || data.length > 256 * 1024 * 1024) throw new Error('Invalid artifact size');
  return { file, size: data.length, sha256: createHash('sha256').update(data).digest('hex') };
}
export async function makeManifest(directory, version, publishedAt) {
  releaseVersion(version);
  const timestamp = Date.parse(publishedAt.replace(' ', 'T') + 'Z');
  if (
    !/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(publishedAt) ||
    Number.isNaN(timestamp) ||
    new Date(timestamp).toISOString().slice(0, 19).replace('T', ' ') !== publishedAt
  )
    throw new Error('publishedAt must be valid UTC seconds');
  const connector = {};
  for (const platform of platforms)
    connector[platform] = await artifact(
      directory,
      `duofolk-${version}-${platform}${platform.startsWith('windows') ? '.exe' : ''}`,
    );
  return {
    version,
    publishedAt,
    connector,
    skill: await artifact(directory, `duofolk-skill-${version}.tar.gz`),
  };
}
export async function verifyArtifacts(directory, manifest) {
  releaseVersion(manifest.version);
  if (Object.keys(manifest.connector).sort().join() !== [...platforms].sort().join())
    throw new Error('All six connector targets are required');
  for (const expected of [...Object.values(manifest.connector), manifest.skill]) {
    const actual = await artifact(directory, expected.file);
    if (actual.size !== expected.size || actual.sha256 !== expected.sha256)
      throw new Error(`Artifact mismatch: ${expected.file}`);
  }
}
// The skill archive has only regular files, fixed ownership and timestamps, and no host paths.
export async function skillArchive(directory) {
  const files = [
    'SKILL.md',
    'references/connector.md',
    'references/friends.md',
    'references/http.md',
    'references/messages.md',
  ];
  const entries = [];
  for (const file of files) {
    const source = path.join(directory, file);
    if (!(await stat(source)).isFile()) throw new Error('Skill entry must be a file');
    entries.push({ name: `duofolk/${file}`, bytes: await readFile(source), mode: 0o644 });
  }
  return archive(entries);
}
export function archive(entries) {
  const chunks = [];
  for (const { name, bytes, mode } of entries) {
    if (Buffer.byteLength(name) > 100 || name.startsWith('/') || name.split('/').includes('..'))
      throw new Error('Unsafe archive entry');
    const header = Buffer.alloc(512);
    header.write(name, 0, 100);
    const octal = (n, offset, width) =>
      header.write(n.toString(8).padStart(width - 1, '0') + '\0', offset, width);
    octal(mode, 100, 8);
    octal(0, 108, 8);
    octal(0, 116, 8);
    octal(bytes.length, 124, 12);
    octal(0, 136, 12);
    header.fill(32, 148, 156);
    header.write('0', 156);
    header.write('ustar\0', 257);
    header.write('00', 263);
    const checksum = header.reduce((sum, byte) => sum + byte, 0);
    header.write(checksum.toString(8).padStart(6, '0') + '\0 ', 148, 8);
    chunks.push(header, bytes, Buffer.alloc((512 - (bytes.length % 512)) % 512));
  }
  return gzipSync(Buffer.concat([...chunks, Buffer.alloc(1024)]), { level: 9 });
}
export async function checksums(directory) {
  const lines = [];
  for (const file of (await readdir(directory)).sort()) {
    if (file === 'SHA256SUMS' || !(await stat(path.join(directory, file))).isFile()) continue;
    const data = await readFile(path.join(directory, file));
    lines.push(`${createHash('sha256').update(data).digest('hex')}  ${file}`);
  }
  await writeFile(path.join(directory, 'SHA256SUMS'), lines.join('\n') + '\n');
}

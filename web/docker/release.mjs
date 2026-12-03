// Packages the connector downloads served by this instance: a versioned skill archive, a manifest
// signed with the instance key, and the verified files laid out for nginx.
import { readFile, mkdir, mkdtemp, copyFile, writeFile, lstat, rm } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { parseArgs } from 'node:util';
import { pathToFileURL } from 'node:url';
import {
  makeManifest,
  releaseVersion,
  signature,
  skillArchive,
  verifySignature,
  verifyArtifacts,
  validateKeys,
} from './artifacts.mjs';

const references = ['connector.md', 'friends.md', 'http.md', 'messages.md'];

/** Copies the skill with its release version; the source keeps the development version. */
export async function stageSkill(source, destination, version) {
  releaseVersion(version);
  await mkdir(path.join(destination, 'references'), { recursive: true });
  const entry = await readFile(path.join(source, 'SKILL.md'), 'utf8');
  if (!/^version: .*$/m.test(entry)) throw new Error('SKILL.md has no version field');
  await writeFile(
    path.join(destination, 'SKILL.md'),
    entry.replace(/^version: .*$/m, `version: ${version}`),
  );
  for (const name of references)
    await copyFile(
      path.join(source, 'references', name),
      path.join(destination, 'references', name),
    );
}

const utcSeconds = (date) => date.toISOString().slice(0, 19).replace('T', ' ');

/** Adds the skill archive, manifest, signature and keyring to a directory of connector builds. */
export async function packageRelease({
  artifacts,
  skill,
  version,
  keys,
  privateKey,
  keyId,
  now = new Date(),
}) {
  const keyring = validateKeys(keys);
  const staging = await mkdtemp(path.join(os.tmpdir(), 'duofolk-skill-'));
  try {
    await stageSkill(skill, staging, version);
    await writeFile(
      path.join(artifacts, `duofolk-skill-${version}.tar.gz`),
      await skillArchive(staging),
    );
  } finally {
    await rm(staging, { recursive: true, force: true });
  }
  const raw = Buffer.from(
    JSON.stringify(await makeManifest(artifacts, version, utcSeconds(now)), null, 2) + '\n',
  );
  await writeFile(path.join(artifacts, 'manifest.json'), raw);
  await writeFile(
    path.join(artifacts, 'manifest.json.sig'),
    signature(raw, privateKey, keyId, keyring),
  );
  await writeFile(path.join(artifacts, 'public.json'), JSON.stringify(keyring) + '\n');
}

export async function prepareRelease(source, destination, development = false) {
  const keys = validateKeys(
    JSON.parse(await readFile(path.join(source, 'public.json'))),
    development,
  );
  const raw = await readFile(path.join(source, 'manifest.json'));
  verifySignature(raw, await readFile(path.join(source, 'manifest.json.sig')), keys);
  const manifest = JSON.parse(raw);
  await verifyArtifacts(source, manifest);
  const names = [
    'manifest.json',
    'manifest.json.sig',
    manifest.skill.file,
    ...Object.values(manifest.connector).map((a) => a.file),
  ];
  await mkdir(destination);
  for (const name of names) {
    if (!(await lstat(path.join(source, name))).isFile())
      throw new Error('Release files must not be symbolic links');
    await copyFile(path.join(source, name), path.join(destination, name));
  }
  await writeFile(path.join(destination, 'version'), manifest.version + '\n');
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const { values } = parseArgs({
    options: {
      version: { type: 'string' },
      artifacts: { type: 'string' },
      skill: { type: 'string' },
      keys: { type: 'string' },
      'private-key': { type: 'string' },
      out: { type: 'string' },
    },
  });
  for (const name of ['version', 'artifacts', 'skill', 'keys', 'private-key', 'out'])
    if (!values[name]) throw new Error(`--${name} is required`);
  const keys = JSON.parse(await readFile(values.keys, 'utf8'));
  const keyIds = Object.keys(keys);
  if (keyIds.length !== 1) throw new Error('The instance keyring must contain exactly one key');
  await packageRelease({
    artifacts: values.artifacts,
    skill: values.skill,
    version: values.version,
    keys,
    privateKey: await readFile(values['private-key'], 'utf8'),
    keyId: keyIds[0],
  });
  await prepareRelease(values.artifacts, values.out);
}

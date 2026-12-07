#!/usr/bin/env node
// Runs the connector built into a web image through the real installers against a loopback fixture.
// Export the downloads with: docker cp "$(docker create duofolk-web:<version>)":/opt/web/connector <dir>
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { spawn } from 'node:child_process';
import { readFile, writeFile, mkdtemp, rm, stat } from 'node:fs/promises';
import { parseArgs } from 'node:util';
import path from 'node:path';
import os from 'node:os';
import { renderInstallers } from '../../../web/docker/installers.mjs';
import { verifyArtifacts, verifySignature, validateKeys } from '../../../web/docker/artifacts.mjs';

const { values } = parseArgs({
  options: {
    artifacts: { type: 'string' },
    keys: { type: 'string' },
    development: { type: 'boolean', default: false },
  },
});
if (!values.artifacts || !values.keys) throw new Error('--artifacts and --keys are required');
const directory = path.resolve(values.artifacts);
const keys = validateKeys(JSON.parse(await readFile(values.keys, 'utf8')), values.development);
const raw = await readFile(path.join(directory, 'manifest.json'));
const signature = await readFile(path.join(directory, 'manifest.json.sig'));
const manifest = JSON.parse(raw);
verifySignature(raw, signature, keys);
await verifyArtifacts(directory, manifest);
const temporary = await mkdtemp(path.join(os.tmpdir(), 'duofolk-installer-'));
let mode = 'normal';
const server = createServer(async (req, res) => {
  const match = /^\/team\/chat\/connector\/([A-Za-z0-9._-]+)$/.exec(req.url);
  if (!match) {
    res.writeHead(404).end();
    return;
  }
  const name = match[1];
  try {
    let data = await readFile(path.join(directory, name));
    if (mode === 'bad-signature' && name === 'manifest.json.sig')
      data = Buffer.from('{"signatures":[]}');
    if (mode === 'bad-binary' && name.startsWith('duofolk-') && !name.includes('skill'))
      data = Buffer.from('tampered');
    if (mode === 'bad-manifest' && name === 'manifest.json')
      data = Buffer.from(
        JSON.stringify({ ...manifest, skill: { ...manifest.skill, file: 'tampered.tar.gz' } }),
      );
    if (mode === 'redirect') {
      res.writeHead(302, { Location: '/other-origin' }).end();
      return;
    }
    res.writeHead(200, { 'Content-Type': 'application/octet-stream' }).end(data);
  } catch {
    res.writeHead(404).end();
  }
});
await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
const base = `http://127.0.0.1:${server.address().port}/team/chat`;
function run(command, args, environment = {}) {
  return new Promise((resolve, reject) => {
    const child = spawn(command, args, {
      env: { ...process.env, ...environment },
      timeout: 180_000,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let output = '';
    child.stdout.on('data', (b) => {
      output += b;
    });
    child.stderr.on('data', (b) => {
      output += b;
    });
    child.on('error', reject);
    child.on('exit', (code) => resolve({ code, output }));
  });
}
const executable = os.platform() === 'win32' ? 'duofolk.exe' : 'duofolk';
async function install(root) {
  const env = { DUOFOLK_HOME: root, DUOFOLK_NO_MODIFY_PATH: '1' };
  return os.platform() === 'win32'
    ? run(
        'powershell.exe',
        ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(temporary, 'install.ps1')],
        env,
      )
    : run('sh', [path.join(temporary, 'install.sh')], env);
}
const checks = [];
try {
  await renderInstallers(base, temporary);
  const home = path.join(temporary, 'fresh');
  const result = await install(home);
  assert.equal(result.code, 0, result.output);
  const versionResult = await run(path.join(home, 'bin', executable), ['--json', 'version']);
  assert.equal(versionResult.code, 0, versionResult.output);
  const version = JSON.parse(versionResult.output);
  assert.equal(version.version, manifest.version);
  assert.equal(version.development, values.development);
  const config = await readFile(path.join(home, 'config.toml'), 'utf8');
  assert.ok(config.includes(base));
  const binary = await readFile(path.join(home, 'bin', executable));
  checks.push('fresh installation verifies the real signed binary under a nested prefix');
  const changed = config.replace('auto_update = true', 'auto_update = false');
  await writeFile(path.join(home, 'config.toml'), changed);
  const again = await install(home);
  assert.equal(again.code, 0, again.output);
  assert.equal(await readFile(path.join(home, 'config.toml'), 'utf8'), changed);
  assert.deepEqual(await readFile(path.join(home, 'bin', executable)), binary);
  checks.push('repeat installation preserves install ID, configuration and binary bytes');
  if (os.platform() !== 'win32') {
    assert.equal((await stat(path.join(home, 'config.toml'))).mode & 0o777, 0o600);
    assert.equal((await stat(path.join(home, 'bin', executable))).mode & 0o777, 0o700);
    checks.push('Unix configuration and binary permissions are private');
  }
  for (const fault of ['bad-signature', 'bad-binary', 'bad-manifest', 'redirect']) {
    mode = fault;
    const root = path.join(temporary, fault);
    const rejected = await install(root);
    assert.notEqual(rejected.code, 0, `${fault} was accepted`);
    await assert.rejects(stat(path.join(root, 'bin', executable)), { code: 'ENOENT' });
    await assert.rejects(stat(path.join(root, 'config.toml')), { code: 'ENOENT' });
    checks.push(`${fault} rejected without publishing an installation`);
  }
  mode = 'bad-signature';
  const rejectedRepeat = await install(home);
  assert.notEqual(rejectedRepeat.code, 0);
  assert.equal(await readFile(path.join(home, 'config.toml'), 'utf8'), changed);
  assert.deepEqual(await readFile(path.join(home, 'bin', executable)), binary);
  checks.push('failed repeated installation preserves the existing binary and configuration');
  console.log(
    JSON.stringify(
      { platform: `${os.platform()}-${os.arch()}`, version: manifest.version, checks },
      null,
      2,
    ),
  );
} finally {
  server.closeAllConnections();
  await new Promise((resolve) => server.close(resolve));
  await rm(temporary, { recursive: true, force: true });
}

import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { aggregateSbom, generateSbom } from './sbom.mjs';

const artifact = (groupId, artifactId, version = '1.2.3', children = [], extras = {}) => ({
  groupId, artifactId, version, type: 'jar', children, ...extras,
});
const parent = () => artifact('com.example', 'server', '0.0.1-SNAPSHOT', [], { type: 'pom' });

test('aggregates all reactor modules, scopes and nested dependencies without resolving internal artifacts', () => {
  const transitive = artifact('org.example', 'transitive');
  const compile = artifact('org.example', 'compile', '2.0.0', [transitive], { scope: 'compile' });
  const scopes = ['runtime', 'provided', 'system', 'test'].map(scope =>
    artifact('org.example', scope, '3.0.0', [], { scope }));
  const common = artifact('com.example', 'common', '0.0.1-SNAPSHOT', [compile, ...scopes]);
  const service = artifact('com.example', 'chat', '0.0.1-SNAPSHOT', [common]);
  const bom = aggregateSbom([parent(), common, service]);
  for (const name of ['common', 'chat', 'compile', 'transitive', ...scopes.map(node => node.artifactId)]) {
    assert.ok(bom.components.some(component => component.name === name), name);
  }
  assert.equal(bom.bomFormat, 'CycloneDX');
  assert.equal(bom.specVersion, '1.6');
  assert.equal(bom.metadata.component.type, 'application');
  assert.ok(bom.components.every(component => component.scope !== 'excluded'));
  const root = bom.dependencies.find(entry => entry.ref === bom.metadata.component['bom-ref']);
  assert.equal(root.dependsOn.length, 2);
});

test('deduplicates components while merging dependency edges from different modules', () => {
  const first = artifact('org.example', 'shared', '1.0', [artifact('org.example', 'left')]);
  const second = artifact('org.example', 'shared', '1.0', [artifact('org.example', 'right')]);
  const bom = aggregateSbom([
    parent(), artifact('com.example', 'first', '1', [first]), artifact('com.example', 'second', '1', [second]),
  ]);
  assert.equal(bom.components.filter(component => component.name === 'shared').length, 1);
  const shared = bom.components.find(component => component.name === 'shared');
  assert.equal(bom.dependencies.find(entry => entry.ref === shared.purl).dependsOn.length, 2);
});

test('keeps exact versions and distinguishes classifier artifacts', () => {
  const jars = [
    artifact('org.example', 'library', '1.0+patch'),
    artifact('org.example', 'library', '1.0+patch', [], { type: 'test-jar', classifier: 'tests' }),
  ];
  const bom = aggregateSbom([parent(), artifact('com.example', 'common', '1', jars)]);
  const variants = bom.components.filter(component => component.name === 'library');
  assert.equal(variants.length, 2);
  assert.ok(variants.every(component => component.purl.includes('@1.0%2Bpatch')));
  assert.ok(variants.some(component => component.purl.endsWith('?classifier=tests&type=test-jar')));
});

test('does not emit an empty or unresolved scan inventory', () => {
  assert.throws(() => aggregateSbom([]), /Missing/);
  assert.throws(() => aggregateSbom([parent(), artifact('com.example', 'common')]), /No third-party/);
  for (const version of ['', '${revision}', '[1.0,2.0)', '1.0 2.0']) {
    assert.throws(() => aggregateSbom([parent(), artifact('org.example', 'bad', version)]), /Maven/);
  }
  assert.throws(() => aggregateSbom([parent(), { ...artifact('org.example', 'bad'), children: {} }]), /children/);
});

async function fixture(t) {
  const root = await mkdtemp(path.join(os.tmpdir(), 'duofolk-sbom-'));
  t.after(() => rm(root, { recursive: true, force: true }));
  await writeFile(path.join(root, 'pom.xml'), '<project><modules><module>common</module><module>chat</module></modules></project>');
  for (const [module, tree] of [
    ['.', parent()],
    ['common', artifact('com.example', 'common', '1', [artifact('org.example', 'test-library', '2', [], { scope: 'test' })])],
    ['chat', artifact('com.example', 'chat', '1', [artifact('org.example', 'runtime-library')])],
  ]) {
    await mkdir(path.join(root, module, 'target'), { recursive: true });
    await writeFile(path.join(root, module, 'target/security-dependencies.json'), JSON.stringify(tree));
  }
  return root;
}

test('writes a deterministic complete SBOM from every declared module', async t => {
  const root = await fixture(t);
  const output = await generateSbom(root);
  const first = await readFile(output, 'utf8');
  const bom = JSON.parse(first);
  assert.ok(bom.components.some(component => component.name === 'test-library'));
  await generateSbom(root);
  assert.equal(await readFile(output, 'utf8'), first);
});

test('fails when any declared module inventory is missing or malformed', async t => {
  const root = await fixture(t);
  const inventory = path.join(root, 'chat/target/security-dependencies.json');
  await rm(inventory);
  await assert.rejects(generateSbom(root), /ENOENT/);
  await writeFile(inventory, '{broken');
  await assert.rejects(generateSbom(root), SyntaxError);
});

test('rejects absent, duplicate or unsafe reactor declarations', async t => {
  const root = await fixture(t);
  for (const body of [
    '<project/>',
    '<modules><module>common</module><module>common</module></modules>',
    '<modules><module>../elsewhere</module></modules>',
  ]) {
    await writeFile(path.join(root, 'pom.xml'), body);
    await assert.rejects(generateSbom(root), /reactor/);
  }
});

test('CI scans only the resolved SBOM with a pinned and checksum-verified scanner', async () => {
  const workflow = await readFile(new URL('../../.github/workflows/server.yml', import.meta.url), 'utf8');
  assert.match(workflow, /maven-dependency-plugin:3\.9\.0:tree/);
  assert.match(workflow, /-DoutputType=json -DoutputFile=target\/security-dependencies\.json/);
  assert.match(workflow, /node --test server\/security\/sbom\.test\.mjs/);
  assert.match(workflow, /releases\/download\/v2\.7\.1\/osv-scanner_linux_amd64/);
  assert.match(workflow, /sha256sum --check/);
  assert.match(workflow, /scan source --lockfile server\/target\/security\.bom\.cdx\.json/);
  assert.doesNotMatch(workflow, /osv-scanner@latest|scan source --recursive server|continue-on-error/);
  assert.match(workflow, /server\/target\/security\.bom\.cdx\.json/);
  assert.match(workflow, /server\/target\/security-osv\.json/);
});

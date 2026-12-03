import path from 'node:path';
import { createValidators, root, jsonFiles, readJson } from './validation.mjs';

const validators = createValidators();
const registry = readJson(path.join(root, 'errors.json'));
const product = readJson(path.join(root, 'product.json'));
const limits = readJson(path.join(root, 'limits.json'));
let failures = 0;
function check(label, errors) {
  if (errors.length) { console.error(label, errors); failures++; }
}
for (const name of ['product', 'limits', 'errors']) {
  check(name, validators.validate(`${name}.schema.json`, readJson(path.join(root, `${name}.json`))));
}
check('registry version', limits.version === product.protocol && registry.version === product.protocol
  ? [] : ['product, limits and error registries must have the same protocol version']);
const ownerStarts = { common: 10000, user: 20000, chat: 30000, delivery: 30000, admin: 40000, connector: 50000, agent: 50000 };
const codes = new Set(), names = new Set();
for (const error of registry.errors) {
  check(error.name, !codes.has(error.code) && !names.has(error.name)
    && error.code >= ownerStarts[error.owner] && error.code < ownerStarts[error.owner] + 10000
    ? [] : ['duplicate name/code or code outside owner range']);
  codes.add(error.code); names.add(error.name);
}
check('error code schema', JSON.stringify([...codes].sort()) === JSON.stringify(
  readJson(path.join(root, 'common/error-code.schema.json')).enum.slice().sort())
  ? [] : ['error-code schema must match the error registry']);
const credentialKinds = new Set(['public', 'humanSession', 'agentToken', 'adminSession']);
for (const schema of validators.schemas.filter(s => s.$id.startsWith('http/'))) {
  check(schema.$id, Array.isArray(schema['x-credentials']) && schema['x-credentials'].length > 0
    && schema['x-credentials'].every(kind => credentialKinds.has(kind))
    && (!schema['x-skill'] || schema['x-credentials'].includes('agentToken'))
    ? [] : ['missing/invalid credential declaration']);
}
const examples = jsonFiles(path.join(root, 'examples'));
const covered = new Set();
for (const file of examples) {
  const relative = path.relative(path.join(root, 'examples'), file).replaceAll('\\', '/');
  const schemaId = relative.replace(/^flow\//, '').replace(/\.json$/, '.schema.json');
  const value = readJson(file);
  covered.add(schemaId);
  check(relative, validators.validate(schemaId, value));
  if (schemaId.startsWith('http/')) {
    const responses = value.responses;
    check(`${relative} response coverage`, responses.some(r => r.status === 200 && r.body.code === 200)
      && responses.some(r => r.status === 200 && codes.has(r.body.code))
      && responses.some(r => r.status === 401) && responses.some(r => r.status === 503)
      ? [] : ['success, business rejection, HTTP 401 and HTTP 503 examples are required']);
  }
}
for (const schema of validators.schemas.filter(s => /^(agent|web|http)\/v1\//.test(s.$id))) {
  check(schema.$id, covered.has(schema.$id) ? [] : ['missing nominal example']);
}
const invalidSchemas = {
  type: 'agent/v1/hello', 'missing-required': 'agent/v1/turn-result',
  'unknown-field': 'agent/v1/hello', 'invalid-date': 'agent/v1/turn',
  'invalid-outcome': 'agent/v1/turn-result', 'invalid-codepoints': 'web/v1/send-message',
  'id-number': 'common/id', 'timestamp-format': 'common/timestamp',
  'client-request-too-long': 'common/client-request-id',
};
const invalid = jsonFiles(path.join(root, 'tests/invalid'));
for (const file of invalid) {
  const name = path.basename(file, '.json'), fixture = readJson(file);
  const schemaId = fixture.schema || `${invalidSchemas[name]}.schema.json`;
  const value = fixture.schema ? fixture.value : fixture;
  check(`must reject ${name}`, validators.validate(schemaId, value).length ? [] : ['invalid fixture accepted']);
}
const valid = jsonFiles(path.join(root, 'tests/valid'));
for (const file of valid) {
  const { schema, value } = readJson(file);
  check(path.relative(root, file), validators.validate(schema, value));
}
if (failures) { console.error(`protocol validation failed (${failures})`); process.exit(1); }
console.log(`protocol validation passed: ${examples.length} examples, ${valid.length} additional valid fixtures, ${invalid.length} invalid fixtures, ${registry.errors.length} error codes`);

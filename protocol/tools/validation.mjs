import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import Ajv2020 from 'ajv/dist/2020.js';
import addFormats from 'ajv-formats';

export const root = fileURLToPath(new URL('../', import.meta.url));
export const jsonFiles = directory => fs.readdirSync(directory, { recursive: true })
  .filter(file => file.endsWith('.json') && !file.startsWith('node_modules/'))
  .map(file => path.join(directory, file)).sort();
export const readJson = file => JSON.parse(fs.readFileSync(file, 'utf8'));

export function validTimestamp(value) {
  if (!/^\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01]) ([01]\d|2[0-3]):[0-5]\d:[0-5]\d$/.test(value)) return false;
  // setUTCFullYear also handles years 0000..0099 without Date.UTC's 1900 offset.
  const [year, month, day, hour, minute, second] = value.match(/\d+/g).map(Number);
  const date = new Date(0);
  date.setUTCFullYear(year, month - 1, day);
  date.setUTCHours(hour, minute, second, 0);
  return date.getUTCFullYear() === year && date.getUTCMonth() === month - 1
    && date.getUTCDate() === day;
}

function strictSchema(value) {
  if (Array.isArray(value)) return value.map(strictSchema);
  if (!value || typeof value !== 'object') return value;
  const result = Object.fromEntries(Object.entries(value).map(([key, item]) => [key, strictSchema(item)]));
  // Close declared DTOs only in the example validator. Maps remain extensible.
  // Ajv resolves relative refs, JSON pointers and conditional branches itself.
  if (value.type === 'object' && value.properties) {
    delete result.additionalProperties;
    result.unevaluatedProperties = false;
  }
  return result;
}

export function createValidators() {
  const schemas = jsonFiles(root).filter(file => file.endsWith('.schema.json')).map(readJson);
  const create = strictExamples => {
    const ajv = new Ajv2020({ strict: false, allErrors: true });
    addFormats(ajv);
    ajv.addFormat('utc-timestamp', { type: 'string', validate: validTimestamp });
    ajv.addKeyword({
      keyword: 'x-maxUtf8Bytes', type: 'string', schemaType: 'number',
      validate: (maximum, value) => Buffer.byteLength(value, 'utf8') <= maximum,
    });
    for (const schema of schemas) ajv.addSchema(strictExamples ? strictSchema(schema) : schema);
    for (const schema of schemas) ajv.getSchema(schema.$id);
    return ajv;
  };
  const wire = create(false), examples = create(true);
  const limits = readJson(path.join(root, 'limits.json'));
  return {
    schemas, wire, examples,
    validate(schemaId, data, { strict = true } = {}) {
      const validate = (strict ? examples : wire).getSchema(schemaId);
      if (!validate) throw new Error(`Missing schema: ${schemaId}`);
      const errors = validate(data) ? [] : structuredClone(validate.errors);
      if (/^(agent|web)\/v1\//.test(schemaId)
          && Buffer.byteLength(JSON.stringify(data), 'utf8') > limits.frame.maxBytes) {
        errors.push({ message: `serialized frame exceeds ${limits.frame.maxBytes} UTF-8 bytes` });
      }
      return errors;
    },
  };
}

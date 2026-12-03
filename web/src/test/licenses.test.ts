// Production dependencies must use a license compatible with Apache-2.0 distribution.
import { execFileSync } from 'node:child_process';
import { expect, it } from 'vitest';

const allowed = new Set([
  'MIT',
  'ISC',
  'Apache-2.0',
  'BSD-2-Clause',
  'BSD-3-Clause',
  '0BSD',
  'CC0-1.0',
  'BlueOak-1.0.0',
  '(MIT OR CC0-1.0)',
  '(MIT AND Zlib)',
]);

function pnpm(args: string[]): string {
  const script = process.env.npm_execpath;
  return script?.includes('pnpm')
    ? execFileSync(process.execPath, [script, ...args], { encoding: 'utf8' })
    : execFileSync('pnpm', args, { encoding: 'utf8' });
}

it('production dependencies use allowed licenses', () => {
  const report = JSON.parse(pnpm(['licenses', 'list', '--prod', '--json'])) as Record<
    string,
    unknown
  >;
  expect(Object.keys(report).filter((license) => !allowed.has(license))).toEqual([]);
}, 60_000);

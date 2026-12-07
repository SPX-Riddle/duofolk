#!/usr/bin/env node
// Fails when tracked files contain paths or values that belong only to a private deployment:
// private IPv4 addresses, macOS temporary paths, and maintainer-only directories.
// Secrets are checked separately by Gitleaks.
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';

const self = '.github/scripts/leak-guard.mjs';
const privatePaths = ['AGENTS.md', 'docs/', 'deploy/dev/', 'deploy/prod/', 'deploy/tools/'];
const privateAddress =
  /\b(?:10(?:\.\d{1,3}){3}|192\.168(?:\.\d{1,3}){2}|172\.(?:1[6-9]|2\d|3[01])(?:\.\d{1,3}){2})\b/;
// The documented Docker network of the self-hosted stack, and the ones its test runners use.
const allowedAddresses = new Map([
  ['deploy/selfhost/.env.example', /^DOCKER_(?:SUBNET|GATEWAY)=172\.30\.0\.[01](?:\/24)?$/],
  ['deploy/selfhost/tests/selfhost.sh', /DOCKER_SUBNET=172\.29\.0\.0\/24#.*DOCKER_GATEWAY=172\.29\.0\.1#/],
  ['web/e2e/run.sh', /DOCKER_SUBNET=172\.28\.0\.0\/24#.*DOCKER_GATEWAY=172\.28\.0\.1#/],
]);
const checks = [
  ['private IPv4 address', (line, file) => privateAddress.test(line) && !allowedAddresses.get(file)?.test(line)],
  ['machine-local path', (line) => /\/var\/folders\/|\/private\/var\/folders\//.test(line)],
  ['reference to a maintainer-only path', (line) => /\b(?:deploy\/(?:dev|prod|tools)\/|AGENTS\.md)/.test(line)],
];

const files = execFileSync('git', ['ls-files', '-z'], { encoding: 'utf8' }).split('\0').filter(Boolean);
const findings = [];
for (const file of files) {
  if (privatePaths.some((prefix) => file === prefix || file.startsWith(prefix))) {
    findings.push(`${file}: maintainer-only path`);
    continue;
  }
  if (file === self) continue;
  const bytes = readFileSync(file);
  if (bytes.includes(0)) continue;
  bytes
    .toString('utf8')
    .split(/\r?\n/)
    .forEach((line, index) => {
      for (const [reason, matches] of checks) {
        if (matches(line, file)) findings.push(`${file}:${index + 1}: ${reason}`);
      }
    });
}
if (findings.length > 0) {
  console.error(findings.join('\n'));
  console.error(`\n${findings.length} finding(s). Keep deployment-specific values out of this repository.`);
  process.exit(1);
}
console.log(`Checked ${files.length} tracked files.`);

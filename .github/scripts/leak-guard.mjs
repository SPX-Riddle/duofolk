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
const localPath = /\/var\/folders\/|\/private\/var\/folders\//;
const maintainerPath = /\b(?:deploy\/(?:dev|prod|tools)\/|AGENTS\.md)/;
const maintainerLink = /\]\([^)]*(?:deploy\/(?:dev|prod|tools)\/|AGENTS\.md)/;
// Prose and protocol examples may show a private address or a pasted log as an illustration; in
// code and configuration the same text is a real reference. Documentation ranges such as
// 192.0.2.0/24 are never matched in the first place.
const prose = (file) => file.endsWith('.md') || file.startsWith('protocol/examples/');
// The documented Docker network of the self-hosted stack, and the ones its test runners use.
const allowedAddresses = new Map([
  ['deploy/selfhost/.env.example', /^DOCKER_(?:SUBNET|GATEWAY)=172\.30\.0\.[01](?:\/24)?$/],
  ['deploy/selfhost/tests/selfhost.sh', /DOCKER_SUBNET=172\.29\.0\.0\/24#.*DOCKER_GATEWAY=172\.29\.0\.1#/],
  ['web/e2e/run.sh', /DOCKER_SUBNET=172\.28\.0\.0\/24#.*DOCKER_GATEWAY=172\.28\.0\.1#/],
]);
const checks = [
  {
    reason: 'private IPv4 address',
    matches: (line, file) =>
      privateAddress.test(line) && !allowedAddresses.get(file)?.test(line) && !prose(file),
    advice: 'Use a documentation address such as 192.0.2.10, or read the address from configuration.',
  },
  {
    reason: 'machine-local path',
    matches: (line, file) => localPath.test(line) && !prose(file),
    advice: 'Replace the path with a placeholder such as <build-dir>, or derive it at run time.',
  },
  {
    reason: 'reference to a maintainer-only path',
    matches: (line, file) => maintainerPath.test(line) && (prose(file) ? maintainerLink.test(line) : true),
    advice: 'These paths exist only in the maintainers\' internal repository and are not in this one.',
  },
];

const files = execFileSync('git', ['ls-files', '-z'], { encoding: 'utf8' }).split('\0').filter(Boolean);
const findings = [];
for (const file of files) {
  if (privatePaths.some((prefix) => file === prefix || file.startsWith(prefix))) {
    findings.push({ where: file, reason: 'maintainer-only path' });
    continue;
  }
  // This script has to contain the patterns it rejects.
  if (file === self) continue;
  const bytes = readFileSync(file);
  if (bytes.includes(0)) continue;
  bytes
    .toString('utf8')
    .split(/\r?\n/)
    .forEach((line, index) => {
      for (const { reason, matches } of checks) {
        if (matches(line, file)) findings.push({ where: `${file}:${index + 1}`, reason });
      }
    });
}
if (findings.length > 0) {
  for (const { reason, advice } of checks) {
    const hits = findings.filter((finding) => finding.reason === reason);
    if (hits.length === 0) continue;
    console.error(`${reason}:`);
    for (const hit of hits) console.error(`  ${hit.where}`);
    console.error(`  ${advice}\n`);
  }
  console.error(`\n${findings.length} finding(s). Keep deployment-specific values out of this repository.`);
  process.exit(1);
}
console.log(`Checked ${files.length} tracked files.`);

#!/usr/bin/env node
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import path from 'node:path';
import { parseArgs } from 'node:util';
import { pathToFileURL } from 'node:url';

export function instanceURL(value) {
  let url;
  try {
    url = new URL(value);
  } catch {
    throw new Error('PUBLIC_BASE_URL must be an absolute HTTP(S) URL');
  }
  if (
    !['http:', 'https:'].includes(url.protocol) ||
    url.username ||
    url.password ||
    url.search ||
    url.hash ||
    !/^[a-zA-Z0-9.:[\]-]+$/.test(url.host) ||
    (url.pathname !== '/' && !/^\/(?:[a-zA-Z0-9_-]+\/?)+$/.test(url.pathname))
  ) {
    throw new Error(
      'PUBLIC_BASE_URL must have a plain hostname and path, without credentials, query or fragment',
    );
  }
  // Reject characters normalized away by URL parsing before they can enter shell, Python or PowerShell.
  const normalized = url.href.replace(/\/$/, '');
  if (value.replace(/\/$/, '') !== normalized)
    throw new Error('PUBLIC_BASE_URL must be a canonical URL');
  return normalized;
}
export async function renderInstallers(baseURL, output) {
  const base = instanceURL(baseURL);
  await mkdir(output, { recursive: true });
  for (const name of ['connect.md', 'install.sh', 'install.ps1']) {
    const template = await readFile(
      new URL(`../../connector/install/${name}.tmpl`, import.meta.url),
      'utf8',
    );
    // Command annotations are for repository validation; Agents only need the guide text.
    const text = template
      .replaceAll('{{BASE_URL}}', base)
      .replace(/\n *<!-- skill-command: .* -->\n/g, '\n');
    await writeFile(path.join(output, name), text);
  }
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const { values } = parseArgs({
    options: { 'base-url': { type: 'string' }, out: { type: 'string' } },
  });
  if (!values['base-url'] || !values.out) throw new Error('--base-url and --out are required');
  await renderInstallers(values['base-url'], path.resolve(values.out));
}

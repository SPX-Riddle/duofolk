import { readFile, writeFile, mkdir, symlink, rm } from 'node:fs/promises';
import path from 'node:path';
import { pathToFileURL } from 'node:url';
import { instanceURL, renderInstallers } from './installers.mjs';

// Protocol ceilings (protocol/limits.json); deployments may only lower them.
export const limits = {
  frame: { maxBytes: 1048576 },
  message: {
    maxTextCodePoints: 16000,
    maxAttachments: 5,
    maxFullTextAttachments: 1,
    maxFileBytes: 20971520,
  },
  web: { syncIntervalSeconds: { default: 30, min: 10, max: 300 } },
};

export function runtimeConfig(env, limits, version) {
  const url = new URL(instanceURL(env.PUBLIC_BASE_URL ?? ''));
  const basePath = url.pathname.replace(/\/$/, '');
  const zone = env.DISPLAY_TIME_ZONE || 'Asia/Shanghai';
  try {
    new Intl.DateTimeFormat('en', { timeZone: zone });
  } catch {
    throw new Error('Invalid DISPLAY_TIME_ZONE');
  }
  const registrationMode = env.REGISTRATION_MODE || 'open';
  if (!['open', 'invite', 'closed'].includes(registrationMode))
    throw new Error('Invalid REGISTRATION_MODE');
  const integer = (name, fallback, min, max) => {
    const value = env[name] === undefined || env[name] === '' ? fallback : Number(env[name]);
    if (!Number.isInteger(value) || value < min || value > max) throw new Error(`Invalid ${name}`);
    return value;
  };
  return {
    basePath,
    apiBaseUrl: basePath,
    wsBaseUrl: '',
    displayTimeZone: zone,
    registrationMode,
    version,
    limits: {
      maxFrameBytes: limits.frame.maxBytes,
      pingIntervalSeconds: 30,
      idleTimeoutSeconds: 75,
      maxTextCodePoints: integer(
        'MAX_TEXT_CODE_POINTS',
        limits.message.maxTextCodePoints,
        1,
        limits.message.maxTextCodePoints,
      ),
      maxFileBytes: integer(
        'MAX_FILE_BYTES',
        limits.message.maxFileBytes,
        1,
        limits.message.maxFileBytes,
      ),
      maxAttachments: limits.message.maxAttachments,
      maxFullTextAttachments: limits.message.maxFullTextAttachments,
      webSyncIntervalSeconds: integer(
        'WEB_SYNC_INTERVAL_SECONDS',
        limits.web.syncIntervalSeconds.default,
        limits.web.syncIntervalSeconds.min,
        limits.web.syncIntervalSeconds.max,
      ),
    },
  };
}
export function contentPolicy(base, extraOrigins = '') {
  const url = new URL(instanceURL(base));
  const origins = extraOrigins
    .split(',')
    .filter(Boolean)
    .map((value) => {
      const origin = new URL(value);
      if (!['http:', 'https:'].includes(origin.protocol) || origin.origin !== value)
        throw new Error('S3_PUBLIC_ORIGINS must contain exact HTTP(S) origins');
      return origin.origin;
    });
  return `default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' blob: data: ${origins.join(' ')}; connect-src 'self' ${url.protocol === 'https:' ? 'wss' : 'ws'}://${url.host} ${origins.join(' ')}; object-src 'none'; base-uri 'self'; frame-ancestors 'none'`;
}
export async function renderWeb(source, output, env) {
  const version = (await readFile(path.join(source, 'version'), 'utf8')).trim();
  const config = runtimeConfig(env, limits, version);
  const destination = path.join(output, config.basePath);
  await mkdir(destination, { recursive: true });
  for (const name of ['assets', 'connector']) {
    const target = path.join(destination, name);
    await rm(target, { force: true });
    await symlink(path.join(source, name), target);
  }
  const html = await readFile(path.join(source, 'index.html'), 'utf8');
  if (!html.includes('__DUOFOLK_BASE_PATH__'))
    throw new Error('Web build has no deployment path markers');
  await writeFile(
    path.join(destination, 'index.html'),
    html.replaceAll('__DUOFOLK_BASE_PATH__', config.basePath),
  );
  await writeFile(
    path.join(destination, 'config.js'),
    `window.__DUOFOLK_CONFIG__ = ${JSON.stringify(config)};\n`,
  );
  await renderInstallers(env.PUBLIC_BASE_URL, destination);
  return { config, policy: contentPolicy(env.PUBLIC_BASE_URL, env.S3_PUBLIC_ORIGINS) };
}
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const rendered = await renderWeb('/opt/web', '/tmp/site', process.env);
  // Only the validated prefix is shell-facing; CSP is written directly as nginx directives.
  await writeFile('/tmp/web.env', `export DUOFOLK_BASE_PATH='${rendered.config.basePath}'\n`);
  await writeFile(
    '/tmp/security-headers.conf',
    `add_header Content-Security-Policy "${rendered.policy}" always;\nadd_header X-Content-Type-Options nosniff always;\nadd_header Referrer-Policy same-origin always;\n`,
  );
}

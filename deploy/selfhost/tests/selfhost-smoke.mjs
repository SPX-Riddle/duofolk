import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { randomBytes, randomUUID } from 'node:crypto';
import { readFile, writeFile, mkdtemp, rm, mkdir, realpath } from 'node:fs/promises';
import os from 'node:os';
import https from 'node:https';
import path from 'node:path';
import { chromium, expect } from '../../../web/node_modules/@playwright/test/index.mjs';

const base = process.env.PUBLIC_BASE_URL?.replace(/\/$/, '');
const project = process.env.DUOFOLK_DEPLOY_PROJECT,
  file = process.env.DUOFOLK_DEPLOY_FILE,
  hostFile = process.env.DUOFOLK_DEPLOY_HOST_FILE;
const envFile = process.env.DUOFOLK_DEPLOY_ENV;
assert.ok(
  base &&
    file &&
    envFile &&
    project?.startsWith('duofolk-selfhost-test-') &&
    process.env.DUOFOLK_ACCEPTANCE_ISOLATED === '1',
  'Run only through the isolated deployment runner',
);
const results = path.resolve(process.env.DUOFOLK_TEST_RESULTS || 'deploy/selfhost/test-results');
await mkdir(results, { recursive: true });
const compose = (args, env = {}) =>
  execFileSync(
    'docker',
    [
      'compose',
      '-p',
      project,
      '--env-file',
      envFile,
      '-f',
      file,
      ...(hostFile ? ['-f', hostFile] : []),
      ...args,
    ],
    {
      encoding: 'utf8',
      env: { ...process.env, ...env },
      maxBuffer: 8 * 1024 * 1024,
    },
  );
const checks = [];
// Set only on a host that cannot run Elasticsearch: search checks are skipped instead of failing.
const withoutSearch = process.env.DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH === '1';
async function waitFor(probe, message, timeout = 45000) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    if (await probe()) return;
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error(message);
}
/** True when a service's health check passes, it runs without one, or a one-shot job exited 0. */
function serviceReady(service) {
  const id = compose(['ps', '--all', '-q', service]).trim();
  if (!id) return false;
  const state = JSON.parse(execFileSync('docker', ['inspect', id], { encoding: 'utf8' }))[0].State;
  if (state.Status === 'exited') return state.ExitCode === 0;
  return state.Status === 'running' && (!state.Health || state.Health.Status === 'healthy');
}
/** `compose up --wait`, except that without search Elasticsearch is started but not awaited. */
async function upAndWait(services = [], timeout = 300000) {
  if (!withoutSearch) {
    compose(['up', '-d', '--wait', '--wait-timeout', String(timeout / 1000), ...services]);
    return;
  }
  compose(['up', '-d', ...services]);
  const awaited = (
    services.length ? services : compose(['config', '--services']).trim().split('\n')
  ).filter((s) => s !== 'elasticsearch');
  await waitFor(
    () => awaited.every(serviceReady),
    `Services did not become ready: ${awaited.join(' ')}`,
    timeout,
  );
}
async function api(context, route, method = 'GET', data, expected = 200) {
  const response = await context.request.fetch(base + route, {
    method,
    data,
    headers: { Origin: new URL(base).origin },
  });
  const body = await response.json();
  assert.equal(body.code, expected, `${method} ${route}: unexpected business code`);
  return body.data;
}
let browser, child, installerRoot;
try {
  for (const route of [
    '/login',
    '/admin/login',
    '/chat/123',
    '/config.js',
    '/connect.md',
    '/install.sh',
    '/connector/manifest.json',
  ]) {
    const response = await fetch(base + route);
    assert.equal(response.status, 200, route);
    assert.equal(response.headers.get('cache-control'), 'no-cache');
    assert.ok(response.headers.get('content-security-policy')?.includes("script-src 'self'"));
    if (route === '/login') assert.ok(!(await response.text()).includes('__DUOFOLK_BASE_PATH__'));
  }
  const html = await fetch(base + '/login').then((r) => r.text());
  const asset = html.match(/src="([^"]*\/assets\/[^\"]+\.js)"/)?.[1];
  assert.ok(asset);
  const cached = await fetch(new URL(asset, base));
  assert.ok(cached.headers.get('cache-control')?.includes('immutable'));
  assert.ok(cached.headers.get('content-security-policy'));
  const cfg = await fetch(base + '/config.js').then((r) => r.text());
  const config = JSON.parse(cfg.replace(/^window\.__DUOFOLK_CONFIG__ = /, '').replace(/;\s*$/, ''));
  assert.equal(config.basePath, new URL(base).pathname.replace(/\/$/, ''));
  assert.equal(config.registrationMode, 'open');
  assert.equal(config.version, process.env.VERSION);
  checks.push(
    'production static build: deep links, generated runtime configuration, CSP and immutable asset caching',
  );
  if (process.env.DUOFOLK_TEST_CA) {
    const ca = await readFile(process.env.DUOFOLK_TEST_CA);
    const tlsURL = new URL(base + '/login');
    tlsURL.protocol = 'https:';
    tlsURL.port = process.env.HTTPS_PORT;
    const response = await new Promise((resolve, reject) =>
      https
        .get(tlsURL, { ca }, (r) => {
          r.resume();
          r.once('end', () => resolve(r));
        })
        .on('error', reject),
    );
    assert.equal(response.statusCode, 200);
    assert.ok(response.headers['content-security-policy']);
    assert.equal((await fetch(base + '/login', { redirect: 'manual' })).status, 200);
    checks.push(
      'optional certificate enables a verified TLS listener while HTTP remains available without forced redirection',
    );
  }
  installerRoot = await mkdtemp(path.join(os.tmpdir(), 'duofolk-image-install-'));
  const installerPath = path.join(installerRoot, 'install.sh');
  await writeFile(installerPath, await fetch(base + '/install.sh').then((r) => r.text()), {
    mode: 0o600,
  });
  execFileSync('sh', [installerPath], {
    env: {
      ...process.env,
      DUOFOLK_HOME: path.join(installerRoot, 'data'),
      DUOFOLK_NO_MODIFY_PATH: '1',
    },
    timeout: 180000,
  });
  checks.push(
    'real native connector installs and verifies the signed artifacts served by the web image through ingress',
  );
  browser = await chromium.launch({
    channel: process.env.PLAYWRIGHT_CHANNEL || undefined,
  });
  const admin = await browser.newContext();
  // install generates the initial administrator password into the instance environment.
  const oldPassword = (await readFile(envFile, 'utf8')).match(/^ADMIN_INITIAL_PASSWORD=(.*)$/m)[1],
    newPassword = randomBytes(20).toString('hex');
  await api(admin, '/api/admin/v1/auth/login', 'POST', {
    username: 'admin',
    password: oldPassword,
  });
  assert.equal((await api(admin, '/api/admin/v1/me')).mustChangePassword, true);
  await api(admin, '/api/admin/v1/admins', 'GET', undefined, 40002);
  await api(admin, '/api/admin/v1/me/password', 'PUT', {
    oldPassword,
    newPassword,
  });
  await api(
    admin,
    '/api/admin/v1/auth/login',
    'POST',
    { username: 'admin', password: oldPassword },
    40001,
  );
  await api(admin, '/api/admin/v1/auth/login', 'POST', {
    username: 'admin',
    password: newPassword,
  });
  await api(admin, '/api/admin/v1/invite-codes', 'POST', {
    operationId: randomUUID(),
    count: 1,
    note: 'Isolated deployment acceptance',
  });
  let invite;
  await waitFor(async () => {
    invite = (await api(admin, '/api/admin/v1/invite-codes')).items[0]?.code;
    return Boolean(invite);
  }, 'Invitation did not complete');
  checks.push('default administrator password gate, password change and real invitation creation');
  const context = await browser.newContext({
    locale: 'en-US',
    timezoneId: 'America/New_York',
    acceptDownloads: true,
  });
  const page = await context.newPage();
  const pageErrors = [],
    cspErrors = [];
  page.on('pageerror', (e) => pageErrors.push(e.message));
  page.on('console', (m) => {
    if (m.type() === 'error' && /content security policy|refused to/i.test(m.text()))
      cspErrors.push(m.text());
  });
  // User passwords are 8-16 characters with at least two character classes.
  const email = `deploy-${randomBytes(6).toString('hex')}@example.org`,
    password = 'Pw' + randomBytes(6).toString('hex');
  await page.goto(base + '/register');
  if (config.registrationMode === 'invite')
    await page.getByLabel('Invitation code', { exact: true }).fill(invite);
  else await expect(page.getByLabel('Invitation code', { exact: true })).toHaveCount(0);
  await page.getByLabel('Email', { exact: true }).fill(email);
  await page.getByLabel('Display name').fill('Deployment acceptance');
  // Without SMTP the user service logs both the arithmetic answer and the email code.
  const challenge = page.waitForResponse(
    (response) =>
      response.url().endsWith('/api/v1/auth/challenges') && response.request().method() === 'POST',
  );
  await page.getByRole('button', { name: 'Send code', exact: true }).click();
  const { data: issued } = await (await challenge).json();
  if (issued) {
    const answer = compose(['logs', '--no-color', '--since', '2m', 'user'])
      .split('\n')
      .findLast((line) => line.includes(`DEV-CAPTCHA challenge=${issued.challengeId} answer=`))
      ?.match(/answer=(\d+)/)?.[1];
    assert.ok(answer, 'Development captcha answer was not logged');
    await page.getByLabel('Answer').fill(answer);
    await page.getByRole('button', { name: 'Confirm' }).click();
  }
  await expect(page.getByRole('status')).toContainText('Verification code sent');
  const mail = compose(['logs', '--no-color', '--since', '2m', 'user']);
  const code = mail
    .split('\n')
    .findLast((line) => line.includes(`DEV-MAIL to=${email} purpose=register code=`))
    ?.match(/code=(\d{6})/)?.[1];
  assert.ok(code);
  await page.getByLabel('Email verification code').fill(code);
  await page.getByLabel('Password', { exact: true }).fill(password);
  await page.getByRole('button', { name: 'Create account', exact: true }).click();
  await expect(page.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready', {
    timeout: 30000,
  });
  const sid = (await context.cookies()).find((c) => c.name === 'sid');
  assert.equal(sid.path, new URL(base).pathname);
  assert.ok(sid.httpOnly);
  const profile = await api(context, '/api/v1/me');
  checks.push(
    `real browser ${config.registrationMode} registration, prefixed session cookie and same-origin WebSocket synchronization`,
  );
  const avatar = await page.screenshot({
    type: 'png',
    clip: { x: 0, y: 0, width: 64, height: 64 },
  });
  const uploadedAvatar = await context.request.put(base + '/api/v1/me/avatar', {
    data: avatar,
    headers: { Origin: new URL(base).origin, 'Content-Type': 'image/png' },
  });
  const avatarBody = await uploadedAvatar.json();
  assert.equal(avatarBody.code, 200);
  const publicAvatar = await fetch(avatarBody.data.avatarUrl);
  assert.equal(publicAvatar.status, 200);
  // Avatars are stored and served exactly as uploaded.
  assert.equal(publicAvatar.headers.get('content-type'), 'image/png');
  assert.deepEqual(Buffer.from(await publicAvatar.arrayBuffer()), avatar);
  assert.equal((await fetch(base + '/files/avatars?list-type=2')).status, 403);
  assert.equal((await fetch(base + '/files/attachments/not-a-public-object')).status, 403);
  checks.push(
    'avatar upload and public prefixed object read work; anonymous bucket listing and attachment reads are denied',
  );
  const onboardCode = (await api(context, '/api/v1/agents/onboarding-codes', 'POST', {})).code;
  const onboard = await api(context, '/api/v1/agents/onboard', 'POST', {
    code: onboardCode,
    installId: randomBytes(16).toString('hex'),
    runtime: 'codex',
    name: 'Deployment Agent',
    connector: {
      version: process.env.VERSION,
      os: process.platform,
      arch: process.arch,
    },
  });
  child = spawn(path.resolve('web/.cache/web-fixture'), [], {
    stdio: ['pipe', 'ignore', 'pipe'],
  });
  child.stderr.resume();
  child.stdin.end(
    JSON.stringify({
      BaseURL: base,
      Agents: [
        {
          ID: onboard.agent.id,
          Name: onboard.agent.nickname,
          Credential: onboard.credential,
        },
      ],
    }),
  );
  await waitFor(
    async () =>
      (await api(context, '/api/v1/agent-runtimes?agentIds=' + onboard.agent.id)).some(
        (s) => s.online,
      ),
    'Connector did not become online',
  );
  let room;
  await waitFor(async () => {
    room = (await api(context, '/api/v1/conversations')).items.find(
      (c) => c.peer?.id === onboard.agent.id,
    )?.id;
    return !!room;
  }, 'Missing agent conversation');
  await page.goto(base + '/chat/' + room);
  await expect(page.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready', {
    timeout: 30000,
  });
  const reply = 'release-reply-' + randomUUID();
  await page
    .getByRole('textbox', { name: 'Message', exact: true })
    .fill('[fake] text streaming-deployment\n[fake] reply ' + reply);
  await page.getByRole('button', { name: 'Send', exact: true }).click();
  await expect(page.locator('.message').filter({ hasText: reply })).toHaveCount(2, {
    timeout: 30000,
  });
  checks.push(
    'real services and connector with a fake model: WebSocket send, turn delivery and final reply',
  );
  const data = Buffer.alloc(7 * 1024 * 1024, 65);
  await page.getByLabel('Attach files', { exact: true }).setInputFiles({
    name: 'deployment-large.txt',
    mimeType: 'text/plain',
    buffer: data,
  });
  await expect(page.getByRole('button', { name: 'Send', exact: true })).toBeEnabled({
    timeout: 30000,
  });
  await page.getByRole('button', { name: 'Send', exact: true }).click();
  const attachment = page
    .locator('.attachment')
    .filter({ hasText: 'deployment-large.txt' })
    .first();
  await expect(attachment).toBeVisible({ timeout: 30000 });
  async function download() {
    const pending = page.waitForEvent('download');
    await attachment.getByRole('button', { name: 'Download', exact: true }).click();
    const dl = await pending;
    assert.deepEqual(await readFile(await dl.path()), data);
  }
  await download();
  checks.push(
    '7 MiB attachment through the controlled upload API exceeds JSON ingress limit and downloads exact bytes',
  );
  await page.screenshot({
    path: path.join(results, 'chat.png'),
    fullPage: true,
  });
  assert.deepEqual(pageErrors, []);
  assert.deepEqual(cspErrors, []);
  if (process.argv.includes('--restart-stack')) {
    compose(['stop']);
    assert.equal(compose(['ps', '--status', 'running', '--quiet']).trim(), '');
    await upAndWait();
    await api(admin, '/api/admin/v1/auth/login', 'POST', {
      username: 'admin',
      password: newPassword,
    });
    await api(
      admin,
      '/api/admin/v1/auth/login',
      'POST',
      {
        username: 'admin',
        password: oldPassword,
      },
      40001,
    );
    await api(context, '/api/v1/auth/login', 'POST', { email, password });
    assert.equal((await api(context, '/api/v1/me')).id, profile.id);
    await page.goto(base + '/chat/' + room);
    await expect(page.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready', {
      timeout: 30000,
    });
    await expect(page.locator('.message').filter({ hasText: reply })).toHaveCount(2, {
      timeout: 30000,
    });
    await download();
    await waitFor(
      async () =>
        (await api(context, '/api/v1/agent-runtimes?agentIds=' + onboard.agent.id)).some(
          (s) => s.online,
        ),
      'Original Agent did not reconnect after restarting all services',
      90000,
    );
    const resumedReply = 'after-stack-restart-' + randomUUID();
    await page
      .getByRole('textbox', { name: 'Message', exact: true })
      .fill('[fake] reply ' + resumedReply);
    await page.getByRole('button', { name: 'Send', exact: true }).click();
    await expect(page.locator('.message').filter({ hasText: resumedReply })).toHaveCount(2, {
      timeout: 30000,
    });
    checks.push(
      'stopping and starting the stack preserves the changed admin password, account, messages and attachment bytes; the original Agent reconnects and replies',
    );
  }
  if (process.argv.includes('--faults')) {
    compose(['restart', 'seaweedfs']);
    await upAndWait(['seaweedfs'], 120000);
    await download();
    const afterRestart = Buffer.from('storage-write-after-restart-' + randomUUID());
    await page.getByLabel('Attach files', { exact: true }).setInputFiles({
      name: 'after-restart.txt',
      mimeType: 'text/plain',
      buffer: afterRestart,
    });
    await expect(page.getByRole('button', { name: 'Send', exact: true })).toBeEnabled();
    await page.getByRole('button', { name: 'Send', exact: true }).click();
    await expect(
      page.locator('.attachment').filter({ hasText: 'after-restart.txt' }).first(),
    ).toBeVisible();
    checks.push('SeaweedFS restart preserves existing attachment bytes and accepts new uploads');
    compose(['restart', 'admin']);
    await upAndWait(['admin'], 120000);
    await api(admin, '/api/admin/v1/auth/login', 'POST', {
      username: 'admin',
      password: newPassword,
    });
    await api(
      admin,
      '/api/admin/v1/auth/login',
      'POST',
      { username: 'admin', password: oldPassword },
      40001,
    );
    checks.push('application restart does not reset the changed administrator password');
    compose(['up', '-d', '--force-recreate', '--no-deps', 'ingress'], {
      ADMIN_ALLOW_CIDRS: '192.0.2.1/32',
    });
    await waitFor(async () => {
      try {
        return (await fetch(base + '/api/admin/v1/me')).status === 403;
      } catch {
        return false;
      }
    }, 'Admin CIDR policy did not apply');
    for (const route of ['/admin', '/admin/login', '/api/admin/v1/auth/login'])
      assert.equal((await fetch(base + route)).status, 403);
    assert.equal(
      (
        await fetch(base + '/api/admin/v1/me', {
          headers: { 'X-Forwarded-For': '192.0.2.1', 'X-Real-IP': '192.0.2.1' },
        })
      ).status,
      403,
    );
    assert.equal((await fetch(base + '/login')).status, 200);
    compose(['up', '-d', '--force-recreate', '--no-deps', 'ingress'], {
      ADMIN_ALLOW_CIDRS: '',
    });
    checks.push(
      'management UI and API CIDR allowlist rejects excluded clients while ordinary web remains available',
    );
    await waitFor(async () => {
      try {
        return (await fetch(base + '/login')).status === 200;
      } catch {
        return false;
      }
    }, 'Ingress did not return after allowlist test');
    if (withoutSearch) {
      checks.push('search-volume rebuild check skipped: DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1');
    } else {
      const esID = compose(['ps', '-q', 'elasticsearch']).trim();
      assert.ok(esID, 'Elasticsearch is not running');
      const esInfo = JSON.parse(execFileSync('docker', ['inspect', esID], { encoding: 'utf8' }))[0];
      assert.equal(
        esInfo.State.Health?.Status,
        'healthy',
        'Elasticsearch must be healthy; on a host that cannot run it, set DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH=1',
      );
      const esVolume = esInfo.Mounts.find(
        (m) => m.Destination === '/usr/share/elasticsearch/data',
      )?.Name;
      assert.ok(
        esVolume?.startsWith(project + '_'),
        'Only the isolated test search volume may be removed',
      );
      compose(['stop', 'elasticsearch']);
      compose(['rm', '-f', 'elasticsearch']);
      execFileSync('docker', ['volume', 'rm', esVolume]);
      compose(['up', '-d', '--wait', 'elasticsearch']);
      await waitFor(
        async () => {
          try {
            return (await api(context, '/api/v1/users/search?q=Deployment')).items.some(
              (u) => u.id === profile.id,
            );
          } catch {
            return false;
          }
        },
        'Search did not rebuild after losing its data volume',
        90000,
      );
      checks.push(
        'deleting the isolated Elasticsearch volume rebuilds search from existing MySQL accounts',
      );
    }
    compose(['stop', 'valkey']);
    await api(context, '/api/v1/me', 'GET', undefined, 10002);
    checks.push(
      'Redis outage returns authentication unavailable rather than treating the request as an anonymous session',
    );
    compose(['up', '-d', '--wait', 'valkey']);
    // Valkey replays its append-only file, so the session from before the outage is still valid.
    assert.equal((await api(context, '/api/v1/me')).id, profile.id);
    await waitFor(
      async () =>
        (await api(context, '/api/v1/agent-runtimes?agentIds=' + onboard.agent.id)).some(
          (s) => s.online,
        ),
      'Agent did not recover routing after Redis loss',
      90000,
    );
    checks.push(
      'a Valkey restart keeps human sessions from its append-only file and the Agent reconnects with its original token',
    );
  }
  await writeFile(
    path.join(results, 'results.json'),
    JSON.stringify(
      {
        basePath: new URL(base).pathname,
        version: process.env.VERSION,
        checks,
      },
      null,
      2,
    ) + '\n',
  );
  console.log(JSON.stringify({ passed: checks.length, checks }, null, 2));
} finally {
  if (child && child.exitCode === null) {
    child.kill('SIGTERM');
    await new Promise((resolve) => {
      const timer = setTimeout(() => {
        child.kill('SIGKILL');
        resolve();
      }, 8000);
      child.once('exit', () => {
        clearTimeout(timer);
        resolve();
      });
    });
  }
  if (browser) await browser.close();
  if (installerRoot) await rm(installerRoot, { recursive: true, force: true });
}

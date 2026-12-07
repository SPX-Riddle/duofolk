import { test, expect } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { resolve } from 'node:path';
import { sendCodeWithCaptcha, signOut, testPassword } from './helpers';
const root = resolve(process.cwd(), '..');
function mailCode(email: string, purpose: string): string {
  const logs = execFileSync('docker', ['compose', 'logs', '--no-color', '--since', '2m', 'user'], {
    cwd: root,
    encoding: 'utf8',
  });
  const code = logs
    .split('\n')
    .findLast((line) => line.includes(`DEV-MAIL to=${email} purpose=${purpose} code=`))
    ?.match(/code=(\d{6})/)?.[1];
  if (!code) throw new Error('Development verification code was not logged');
  return code;
}
for (const [prefix, port] of [
  ['/chat', 5173],
  ['/nested/site', 5174],
  ['', 5175],
  ['/deep/chat', 5176],
] as const) {
  test(`@core real registration, login, WS synchronization and shared-cookie logout at ${prefix}`, async ({
    page,
    context,
  }) => {
    const base = `http://127.0.0.1:${port}${prefix}`;
    const email = `web-${randomBytes(7).toString('hex')}@example.org`;
    const password = testPassword(),
      changedPassword = testPassword();
    let registered = false;
    let currentPassword = password;
    try {
      const errors: string[] = [];
      page.on('pageerror', (error) => errors.push(error.message));
      await page.goto(`${base}/register`);
      await page.getByLabel('Email', { exact: true }).fill(email);
      await page.getByLabel('Display name').fill('Web acceptance');
      await sendCodeWithCaptcha(page);
      await expect(page.getByRole('status')).toContainText('Verification code sent');
      await page.getByLabel('Email verification code').fill(mailCode(email, 'register'));
      await page.getByLabel('Password', { exact: true }).fill(password);
      registered = true;
      await page.getByRole('button', { name: 'Create account' }).click();
      await expect(page).toHaveURL(`${base}/chat`);
      await expect(page.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready', {
        timeout: 20000,
      });
      const cookies = await context.cookies();
      const sid = cookies.find((cookie) => cookie.name === 'sid');
      expect(sid?.httpOnly).toBe(true);
      expect(sid?.path).toBe(prefix || '/');
      expect(await page.evaluate(() => Object.keys(localStorage))).toEqual([]);
      const tab = await context.newPage();
      await tab.goto(`${base}/contacts`);
      await expect(tab.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready');
      await signOut(page);
      await expect(page).toHaveURL(`${base}/login`);
      await expect(tab).toHaveURL(`${base}/login`);
      await page.getByLabel('Email', { exact: true }).fill(email);
      await page.getByLabel('Password', { exact: true }).fill(password);
      await page.getByRole('button', { name: 'Sign in' }).click();
      await expect(page).toHaveURL(`${base}/chat`);
      await expect(tab).toHaveURL(`${base}/chat`);
      await expect(page.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready');
      await expect(tab.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready');
      await page.screenshot({ path: test.info().outputPath('workspace.png'), fullPage: true });
      if (prefix === '') {
        await signOut(page);
        await expect(page).toHaveURL(`${base}/login`);
        await page.goto(`${base}/reset-password`);
        await page
          .getByLabel('Email', { exact: true })
          .fill(`unknown-${randomBytes(7).toString('hex')}@example.org`);
        await sendCodeWithCaptcha(page);
        await expect(page.getByText('No account uses this email.')).toBeVisible();
        await expect(page.getByRole('link', { name: 'Create account' })).toBeVisible();
        await page.getByLabel('Email', { exact: true }).fill(email);
        const sent = page.waitForResponse(
          (response) =>
            response.url().endsWith('/api/v1/auth/email-codes') &&
            response.request().method() === 'POST',
        );
        await sendCodeWithCaptcha(page);
        const outcome = (await (await sent).json()) as {
          code: number;
          data: { retryAfterSeconds: number };
        };
        if (outcome.code === 10006) {
          expect(outcome.data.retryAfterSeconds).toBeGreaterThan(0);
          expect(outcome.data.retryAfterSeconds).toBeLessThanOrEqual(60);
          // Honor the real server's email cooldown; no Redis keys or rate settings are changed.
          await page.waitForTimeout((outcome.data.retryAfterSeconds + 1) * 1000);
          await sendCodeWithCaptcha(page);
        }
        await expect(page.getByRole('status')).toContainText('Verification code sent');
        await page.getByLabel('Email verification code').fill(mailCode(email, 'resetPassword'));
        await page.getByLabel('New password').fill(changedPassword);
        await page.getByRole('button', { name: 'Reset password' }).click();
        await expect(page.getByRole('status')).toContainText('Password reset');
        currentPassword = changedPassword;
        await page.goto(`${base}/login?next=https://evil.example`);
        await page.getByLabel('Email', { exact: true }).fill(email);
        await page.getByLabel('Password', { exact: true }).fill(changedPassword);
        await page.getByRole('button', { name: 'Sign in' }).click();
        await expect(page).toHaveURL(`${base}/chat`);
        await expect(page.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready');
      }
      const removed = await page.evaluate(
        async ({ base, password }) => {
          const response = await fetch(`${base}/api/v1/me`, {
            method: 'DELETE',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ password }),
          });
          return ((await response.json()) as { code: number }).code;
        },
        { base, password: currentPassword },
      );
      expect(removed).toBe(200);
      registered = false;
      expect(errors).toEqual([]);
      await tab.close();
    } finally {
      if (registered) {
        const headers = { Origin: new URL(base).origin };
        const login = await context.request.post(`${base}/api/v1/auth/login`, {
          headers,
          data: { email, password: currentPassword },
        });
        if (((await login.json()) as { code: number }).code === 200) {
          const removed = await context.request.delete(`${base}/api/v1/me`, {
            headers,
            data: { password: currentPassword },
          });
          expect(
            ((await removed.json()) as { code: number }).code,
            'Temporary acceptance account cleanup',
          ).toBe(200);
        }
      }
    }
  });
}
test('@core mobile layout, Chinese language and no horizontal overflow', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto('http://127.0.0.1:5173/chat/login');
  await page.getByRole('combobox', { name: 'Language' }).click();
  await page.getByRole('option', { name: '简体中文' }).click();
  await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  await page.screenshot({ path: test.info().outputPath('mobile-login.png'), fullPage: true });
  await page.reload();
  await expect(page.getByRole('button', { name: '登录', exact: true })).toBeVisible();
});

test('@core missing initial language chunk offers an explicit refresh', async ({ page }) => {
  await page.route('**/assets/en-*.js', (route) => route.abort());
  await page.goto('http://127.0.0.1:5175/login');
  await expect(page.getByRole('alert')).toContainText('This page could not be loaded');
  await expect(page.getByRole('button', { name: 'Refresh page' })).toBeVisible();
});

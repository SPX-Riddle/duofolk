import { expect, type Browser, type BrowserContext, type Page } from '@playwright/test';
import { execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { resolve } from 'node:path';
import type { AuthChallengesData } from '../src/shared/protocol/http';
import type { Profile } from '../src/shared/protocol/common';
export const base = 'http://127.0.0.1:5173/chat';
const root = resolve(process.cwd(), '..');
export async function api<T>(
  context: BrowserContext,
  path: string,
  method = 'GET',
  data?: unknown,
): Promise<T> {
  const response = await context.request.fetch(base + path, {
    method,
    data,
    headers: { Origin: new URL(base).origin },
  });
  const body = (await response.json()) as { code: number; data: unknown };
  if (body.code !== 200) throw new Error(`${method} ${path.split('?')[0]} failed: ${body.code}`);
  return body.data as T;
}
function userLogs() {
  return execFileSync('docker', ['compose', 'logs', '--no-color', '--since', '2m', 'user'], {
    cwd: root,
    encoding: 'utf8',
  });
}
/** Signs out through the account menu in the header. */
export async function signOut(page: Page) {
  await page.getByRole('button', { name: 'Account menu' }).click();
  await page.getByRole('menuitem', { name: 'Sign out' }).click();
}
/** A password the user forms accept: 8–16 characters with letters and digits. */
export function testPassword() {
  return 'Pw' + randomBytes(6).toString('hex');
}
/** The isolated instance's initial administrator password, set by e2e/run.sh. */
export function adminPassword() {
  const password = process.env.DUOFOLK_E2E_ADMIN_PASSWORD;
  if (!password) throw new Error('DUOFOLK_E2E_ADMIN_PASSWORD is not set; run web/e2e/run.sh');
  return password;
}
/** Reads the arithmetic answer that development mail mode logs for a challenge. */
function captchaAnswer(challengeId: string) {
  const answer = userLogs()
    .split('\n')
    .findLast((line) => line.includes(`DEV-CAPTCHA challenge=${challengeId} answer=`))
    ?.match(/answer=(\d+)/)?.[1];
  if (!answer) throw new Error('Development captcha answer was not logged');
  return answer;
}
async function emailCodeVerification(context: BrowserContext) {
  const challenge = await api<AuthChallengesData>(context, '/api/v1/auth/challenges', 'POST', {
    action: 'emailCode',
  });
  return challenge
    ? { captchaToken: `${challenge.challengeId}.${captchaAnswer(challenge.challengeId)}` }
    : {};
}
/** Clicks "Send code" and answers the arithmetic dialog like a user. */
export async function sendCodeWithCaptcha(page: Page) {
  const issued = page.waitForResponse(
    (response) =>
      response.url().endsWith('/api/v1/auth/challenges') && response.request().method() === 'POST',
  );
  await page.getByRole('button', { name: 'Send code' }).click();
  const { data } = (await (await issued).json()) as { data: AuthChallengesData };
  if (!data) return;
  await page.getByLabel('Answer').fill(captchaAnswer(data.challengeId));
  await page.getByRole('button', { name: 'Confirm' }).click();
}
export async function register(browser: Browser, label: string, mobile = false) {
  const context = await browser.newContext({
    locale: 'en-US',
    timezoneId: 'America/New_York',
    viewport: mobile ? { width: 390, height: 844 } : { width: 1400, height: 1000 },
  });
  const email = `e2e-${randomBytes(8).toString('hex')}@example.org`,
    password = testPassword();
  await api(context, '/api/v1/auth/email-codes', 'POST', {
    email,
    purpose: 'register',
    ...(await emailCodeVerification(context)),
  });
  const logs = execFileSync('docker', ['compose', 'logs', '--no-color', '--since', '2m', 'user'], {
    cwd: root,
    encoding: 'utf8',
  });
  const code = logs
    .split('\n')
    .findLast((line) => line.includes(`DEV-MAIL to=${email} purpose=register code=`))
    ?.match(/code=(\d{6})/)?.[1];
  if (!code) throw new Error('Missing development email');
  await api(context, '/api/v1/auth/register', 'POST', {
    email,
    code,
    password,
    nickname: label,
    language: 'en',
  });
  const profile = await api<Profile>(context, '/api/v1/me');
  const page = await context.newPage();
  return {
    context,
    page,
    profile,
    email,
    password,
    async cleanup() {
      await api(context, '/api/v1/auth/login', 'POST', { email, password });
      await api(context, '/api/v1/me', 'DELETE', { password });
      await context.close();
    },
  };
}
export async function openRoom(page: Page, id: string) {
  await page.goto(`${base}/chat/${id}`);
  await expect(page.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready', {
    timeout: 20000,
  });
  await expect(page.getByRole('textbox', { name: 'Message', exact: true })).toBeVisible();
}
export async function send(page: Page, text: string) {
  await page.getByRole('textbox', { name: 'Message', exact: true }).fill(text);
  await page.getByRole('button', { name: 'Send', exact: true }).click();
}
export async function friend(a: BrowserContext, b: BrowserContext, targetId: string) {
  const request = await api<{ id: string }>(a, '/api/v1/friend-requests', 'POST', { targetId });
  await api(b, `/api/v1/friend-requests/${request.id}/accept`, 'POST', {});
}

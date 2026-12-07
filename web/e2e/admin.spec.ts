import { test, expect } from '@playwright/test';
import { randomBytes } from 'node:crypto';
import { adminPassword, api, base, register } from './helpers';
import type { AdminCreateData } from '../src/shared/protocol/http';
test('@extended administrator password, warning receipt, ban, invitations and role visibility', async ({
  browser,
}) => {
  const target = await register(browser, 'E2E moderation target');
  const context = await browser.newContext({ locale: 'en-US' }),
    page = await context.newPage();
  const password = randomBytes(24).toString('hex');
  try {
    await page.goto(base + '/admin/login');
    await page
      .getByLabel('Username', { exact: true })
      .fill(process.env.DUOFOLK_E2E_ADMIN_USER ?? 'admin');
    await page.getByLabel('Password', { exact: true }).fill(adminPassword());
    await page.getByRole('button', { name: 'Sign in', exact: true }).click();
    await expect(
      page.getByRole('heading', { name: 'Change administrator password' }),
    ).toBeVisible();
    await page.getByLabel('Current password').fill(adminPassword());
    await page.getByLabel('New password', { exact: true }).fill(password);
    await page.getByRole('button', { name: 'Change password', exact: true }).click();
    await expect(page.getByRole('link', { name: 'Administrators', exact: true })).toBeVisible();
    await page.goto(base + '/admin/users/' + target.profile.id);
    await page.getByLabel('Warning', { exact: true }).fill('E2E browser warning');
    await page.getByRole('button', { name: 'Send warning' }).click();
    await expect(page.getByRole('region', { name: 'Operation status' })).toContainText(
      'Operation completed',
      { timeout: 30000 },
    );
    await page.getByLabel('Ban reason', { exact: true }).fill('Temporary acceptance ban');
    await page.getByRole('button', { name: 'Ban', exact: true }).click();
    await expect(page.getByRole('button', { name: 'Unban', exact: true })).toBeVisible({
      timeout: 30000,
    });
    await page.getByRole('button', { name: 'Unban', exact: true }).click();
    await page.getByRole('dialog').getByRole('button', { name: 'Confirm', exact: true }).click();
    await expect(page.getByRole('button', { name: 'Ban', exact: true })).toBeVisible({
      timeout: 30000,
    });
    await page.getByRole('link', { name: 'Invitation codes', exact: true }).click();
    await page.getByLabel('Count', { exact: true }).fill('2');
    await page.getByLabel('Note', { exact: true }).fill('E2E export');
    await page.getByRole('button', { name: 'Create codes' }).click();
    await expect(page.getByRole('region', { name: 'Operation status' })).toContainText(
      'Operation completed',
      { timeout: 30000 },
    );
    await expect(page.getByRole('cell', { name: 'E2E export', exact: true })).toHaveCount(2);
    const downloaded = page.waitForEvent('download');
    await page.getByRole('button', { name: 'Export CSV' }).click();
    expect((await downloaded).suggestedFilename()).toBe('invitations.csv');
    const admin = await api<AdminCreateData>(context, '/api/admin/v1/admins', 'POST', {
      username: 'e2e_' + randomBytes(4).toString('hex'),
      role: 'admin',
    });
    await page.getByRole('button', { name: 'Sign out', exact: true }).click();
    await page.getByLabel('Username', { exact: true }).fill(admin.admin.username);
    await page.getByLabel('Password', { exact: true }).fill(admin.initialPassword);
    await page.getByRole('button', { name: 'Sign in', exact: true }).click();
    await page.getByLabel('Current password').fill(admin.initialPassword);
    await page.getByLabel('New password', { exact: true }).fill(password + '-regular');
    await page.getByRole('button', { name: 'Change password', exact: true }).click();
    await expect(page.getByRole('link', { name: 'Users and Agents', exact: true })).toBeVisible();
    await expect(page.getByRole('link', { name: 'Administrators', exact: true })).toHaveCount(0);
    await page.goto(base + '/admin/users/' + target.profile.id);
    await expect(page.getByLabel('Agent limit (blank: global, -1: unlimited)')).toHaveCount(0);
  } finally {
    await target.cleanup();
    await context.close();
  }
});

import { test, expect } from '@playwright/test';
import { register, base } from './helpers';
test('@extended profile, original-ratio avatar and language persistence', async ({ browser }) => {
  const user = await register(browser, 'E2E settings');
  try {
    await user.page.goto(base + '/settings');
    await user.page.getByLabel('Display name', { exact: true }).fill('E2E edited');
    await user.page.getByRole('button', { name: 'Save', exact: true }).click();
    await user.page.getByLabel('Bio', { exact: true }).fill('Browser acceptance biography');
    await user.page.getByRole('button', { name: 'Save', exact: true }).click();
    await user.page.getByLabel('Avatar', { exact: true }).setInputFiles({
      name: 'avatar.png',
      mimeType: 'image/png',
      buffer: Buffer.from(
        'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1sAAAAASUVORK5CYII=',
        'base64',
      ),
    });
    await expect(user.page.getByRole('dialog').getByAltText('Avatar')).toBeVisible();
    await user.page.getByRole('dialog').getByRole('button', { name: 'Confirm' }).click();
    await expect(user.page.getByRole('dialog')).toHaveCount(0);
    await user.page.getByRole('button', { name: 'Account menu' }).click();
    const accountMenu = user.page.getByRole('menu', { name: 'Account menu' });
    await expect(accountMenu.getByRole('banner')).toContainText('E2E edited');
    await user.page.getByRole('menuitem', { name: 'Language' }).click();
    await user.page.getByRole('menuitemradio', { name: '简体中文' }).click();
    await expect(user.page.getByRole('heading', { name: '个人中心', exact: true })).toBeVisible();
    const avatar = user.page.getByRole('button', { name: '更换头像' }).getByRole('img');
    await expect(avatar).toHaveAttribute('src', /\/files\/avatars\/[a-f0-9]+\.png$/);
    await expect
      .poll(() => avatar.evaluate((img: HTMLImageElement) => img.naturalWidth))
      .toBeGreaterThan(0);
    await user.page.reload();
    await expect(user.page.getByRole('heading', { name: '个人中心', exact: true })).toBeVisible();
    await expect(avatar).toHaveAttribute('src', /\/files\/avatars\/[a-f0-9]+\.png$/);
    await expect
      .poll(() => avatar.evaluate((img: HTMLImageElement) => img.naturalWidth))
      .toBeGreaterThan(0);
    await expect(user.page.getByRole('button', { name: '账户菜单' })).toBeVisible();
  } finally {
    await user.cleanup();
  }
});

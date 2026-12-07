import { test, expect } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import type { ConversationsListData } from '../src/shared/protocol/http';
import { api, base, register, friend, openRoom, send } from './helpers';
let sharedAlice: Awaited<ReturnType<typeof register>>,
  sharedBob: Awaited<ReturnType<typeof register>>;
test.describe.configure({ mode: 'serial' });
test.beforeAll(async ({ browser }) => {
  sharedAlice = await register(browser, 'Alice E2E');
  sharedBob = await register(browser, 'Bob E2E');
  await friend(sharedAlice.context, sharedBob.context, sharedBob.profile.id);
});
test.afterAll(async () => {
  if (sharedAlice) await sharedAlice.cleanup();
  if (sharedBob) await sharedBob.cleanup();
});
for (const mobile of [false, true]) {
  test(`@core real private chat, attachments, recall, offline recovery (${mobile ? 'mobile' : 'desktop'})`, async () => {
    const alice = sharedAlice,
      bob = sharedBob;
    await alice.page.setViewportSize(
      mobile ? { width: 390, height: 844 } : { width: 1400, height: 1000 },
    );
    await bob.page.setViewportSize(
      mobile ? { width: 390, height: 844 } : { width: 1400, height: 1000 },
    );
    try {
      let room = '';
      await expect
        .poll(
          async () => {
            const data = await api<ConversationsListData>(alice.context, '/api/v1/conversations');
            room = data.items.find((c) => c.peer?.id === bob.profile.id)?.id ?? '';
            return room;
          },
          { timeout: 30000 },
        )
        .not.toBe('');
      await openRoom(alice.page, room);
      await openRoom(bob.page, room);
      const text = 'Browser acceptance ' + randomUUID();
      await send(alice.page, text);
      await expect(bob.page.locator('.message').filter({ hasText: text })).toHaveCount(1);
      await expect(alice.page.locator('.message').filter({ hasText: text })).toHaveCount(1);
      // Both viewport runs share the room, so count the cards rather than expecting a single one.
      const notes = bob.page.locator('.attachment').filter({ hasText: 'browser-note.txt' });
      const notesBefore = await notes.count();
      await alice.page.getByLabel('Attach files', { exact: true }).setInputFiles({
        name: 'browser-note.txt',
        mimeType: 'text/plain',
        buffer: Buffer.from('attachment acceptance'),
      });
      await expect(alice.page.getByRole('button', { name: 'Send', exact: true })).toBeEnabled();
      await alice.page.getByRole('button', { name: 'Send', exact: true }).click();
      await expect(notes).toHaveCount(notesBefore + 1);
      const downloading = bob.page.waitForEvent('download');
      await bob.page
        .locator('.attachment')
        .filter({ hasText: 'browser-note.txt' })
        .last()
        .getByRole('button', { name: 'Download', exact: true })
        .click();
      const downloaded = await downloading;
      expect(downloaded.suggestedFilename()).toBe('browser-note.txt');
      expect(await readFile(await downloaded.path(), 'utf8')).toBe('attachment acceptance');
      await alice.context.setOffline(true);
      await expect(alice.page.getByRole('button', { name: 'Send', exact: true })).toBeDisabled();
      await alice.page
        .getByRole('textbox', { name: 'Message', exact: true })
        .fill('retained draft');
      await send(bob.page, 'offline ' + text);
      await alice.context.setOffline(false);
      await expect(alice.page.locator('[data-connection]')).toHaveAttribute(
        'data-connection',
        'ready',
        { timeout: 30000 },
      );
      await expect(alice.page.getByRole('textbox', { name: 'Message', exact: true })).toHaveValue(
        'retained draft',
      );
      await expect(
        alice.page.locator('.message').filter({ hasText: 'offline ' + text }),
      ).toHaveCount(1);
      // The ⋯ control is visually collapsed in the room; activating it opens that message's toolbar,
      // as a keyboard user would, without depending on where the pointer lands on a narrow screen.
      await alice.page
        .locator('.message')
        .filter({ has: alice.page.getByText(text, { exact: true }) })
        .getByRole('button', { name: 'Message actions', exact: true })
        .dispatchEvent('click');
      const recalls = bob.page.getByRole('note').filter({ hasText: 'recalled a message' });
      const recalledBefore = await recalls.count();
      await alice.page.getByRole('button', { name: 'More', exact: true }).click();
      await alice.page.getByRole('button', { name: 'Recall', exact: true }).click();
      await alice.page
        .getByRole('dialog')
        .getByRole('button', { name: 'Recall', exact: true })
        .click();
      // The recalled message stays in the timeline as an event naming its author.
      await expect(recalls).toHaveCount(recalledBefore + 1);
      const target = bob.page.locator('.message').filter({ hasText: 'offline ' + text });
      await target
        .getByRole('button', { name: 'Message actions', exact: true })
        .dispatchEvent('click');
      await bob.page.getByRole('button', { name: 'More', exact: true }).click();
      await bob.page.getByRole('button', { name: 'Delete', exact: true }).click();
      await bob.page
        .getByRole('dialog')
        .getByRole('button', { name: 'Delete', exact: true })
        .click();
      await expect(target).toHaveCount(0);
      await bob.page.reload();
      await expect(bob.page.locator('.message').filter({ hasText: 'offline ' + text })).toHaveCount(
        0,
      );
      expect(
        await alice.page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
      ).toBe(true);
      await alice.page.screenshot({ path: test.info().outputPath('chat.png'), fullPage: true });
    } finally {
      await alice.context.setOffline(false);
    }
  });
}
test('@core lost acknowledgement uses the same request and a new version reloads the page', async () => {
  const user = sharedAlice;
  const direct = await api<{ id: string }>(
    user.context,
    `/api/v1/conversations/direct/${sharedBob.profile.id}`,
  );
  const page = await user.context.newPage();
  let dropped = false;
  const sent: string[] = [];
  await page.routeWebSocket('**/ws/web/v1?*', (socket) => {
    const server = socket.connectToServer();
    socket.onMessage((raw) => {
      const value = JSON.parse(String(raw)) as { type: string; data: { clientRequestId: string } };
      if (value.type === 'sendMessage') sent.push(value.data.clientRequestId);
      server.send(raw);
    });
    server.onMessage((raw) => {
      const frame = JSON.parse(String(raw)) as { type: string };
      if (frame.type === 'messageAccepted' && !dropped) {
        dropped = true;
        void socket.close({ code: 1011, reason: 'acceptance lost receipt' });
        void server.close();
        return;
      }
      socket.send(raw);
    });
  });
  try {
    await openRoom(page, direct.id);
    await page.route('**/config.js', async (route) => {
      const response = await route.fetch();
      await route.fulfill({
        response,
        body: (await response.text()).replace(
          '"version":"development"',
          '"version":"acceptance-upgrade"',
        ),
      });
    });
    const text = 'one-intent-' + randomUUID();
    await send(page, text);
    // Reconnecting after the lost receipt fetches config.js, sees the new version and reloads
    // the page at once, discarding unsent input.
    const reloaded = page.waitForEvent('framenavigated', (frame) => frame === page.mainFrame());
    await page
      .getByRole('textbox', { name: 'Message', exact: true })
      .fill('draft discarded by the upgrade');
    await expect.poll(() => dropped).toBe(true);
    await reloaded;
    // The receipt was lost, but the sender's own messageCreated event carries the same
    // clientRequestId and confirms the send; the page must not reissue the request.
    await expect
      .poll(() => page.locator('.message .markdown').filter({ hasText: text }).count())
      .toBe(1);
    await expect.poll(() => sent.length).toBe(1);
    expect(new Set(sent).size).toBe(1);
    await expect(page.getByRole('textbox', { name: 'Message', exact: true })).toHaveValue('');
    // Another release within a minute of that reload shows the notice instead of reloading again.
    await page.unroute('**/config.js');
    await page.route('**/config.js', async (route) => {
      const response = await route.fetch();
      await route.fulfill({
        response,
        body: (await response.text()).replace(
          '"version":"development"',
          '"version":"acceptance-next"',
        ),
      });
    });
    await page.context().setOffline(true);
    await page.context().setOffline(false);
    await expect(page.getByRole('button', { name: 'Refresh page', exact: true })).toBeVisible({
      timeout: 30000,
    });
  } finally {
    await page.close();
  }
});
test('@extended a created group reaches an open page without a reload and delivers its messages', async () => {
  const alice = sharedAlice,
    bob = sharedBob;
  for (const user of [alice, bob]) await user.page.setViewportSize({ width: 1400, height: 1000 });
  // Bob's page stays open from here on; everything below must reach it as events.
  await bob.page.goto(base + '/chat');
  await expect(bob.page.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready', {
    timeout: 20000,
  });
  await alice.page.goto(base + '/chat');
  await alice.page.getByRole('button', { name: 'Create', exact: true }).click();
  await alice.page.getByRole('menuitem', { name: 'Create group' }).click();
  await alice.page.getByLabel('Group name').fill('Browser group');
  // The picker shows the remark when one exists, so name the checkbox as the picker does.
  const friends = await api<{
    items: { user: { id: string; nickname: string }; remark: string }[];
  }>(alice.context, '/api/v1/friends?limit=100');
  const entry = friends.items.find((item) => item.user.id === bob.profile.id);
  const pickerName = entry ? entry.remark || entry.user.nickname : bob.profile.nickname;
  await alice.page.getByRole('checkbox', { name: pickerName }).click();
  const opened = alice.page.waitForURL(/\/chat\/\d+$/);
  await alice.page.getByRole('button', { name: 'Create group', exact: true }).click();
  await opened;
  const groupId = new URL(alice.page.url()).pathname.split('/').at(-1)!;
  const row = bob.page.locator(`a[href$="/chat/${groupId}"]`);
  await expect(row).toContainText('Browser group', { timeout: 30000 });
  // The newest message is the localized group-created event, not an English literal.
  await expect(row).toContainText('Group created.');
  const text = 'Group hello ' + randomUUID();
  await send(alice.page, text);
  await expect(row).toContainText(text);
  await openRoom(bob.page, groupId);
  await expect(bob.page.locator('.message').filter({ hasText: text })).toHaveCount(1);
});
test('@extended one tab reading a message clears the unread badge on the other tab', async () => {
  const alice = sharedAlice,
    bob = sharedBob;
  const direct = await api<{ id: string }>(
    alice.context,
    `/api/v1/conversations/direct/${bob.profile.id}`,
  );
  // Read the private conversation once so the badge below starts from zero. Then leave it: a
  // visible page that shows the conversation reads new messages at once, and Playwright pages are
  // all visible, so the badge would only flash.
  await openRoom(bob.page, direct.id);
  await bob.page.goto(base + '/contacts');
  const tab1 = await bob.context.newPage(),
    tab2 = await bob.context.newPage();
  try {
    for (const tab of [tab1, tab2]) {
      await tab.setViewportSize({ width: 1400, height: 1000 });
      await tab.goto(base + '/chat');
      await expect(tab.locator('[data-connection]')).toHaveAttribute('data-connection', 'ready', {
        timeout: 20000,
      });
    }
    const row1 = tab1.locator(`a[href$="/chat/${direct.id}"]`),
      row2 = tab2.locator(`a[href$="/chat/${direct.id}"]`);
    await openRoom(alice.page, direct.id);
    const text = 'Unread sync ' + randomUUID();
    await send(alice.page, text);
    // Both tabs count the message while nobody has read it.
    await expect(row1.getByText('1', { exact: true })).toBeVisible();
    await expect(row2.getByText('1', { exact: true })).toBeVisible();
    await row1.click();
    // The reader tab marks the conversation read; the other tab follows over the read event.
    await expect(row1.getByText('1', { exact: true })).toHaveCount(0);
    await expect(row2.getByText('1', { exact: true })).toHaveCount(0);
    await expect(row2).toContainText(text);
  } finally {
    await tab1.close();
    await tab2.close();
  }
});

test('@extended contacts remark, hidden private conversation, removal and friendship requests', async () => {
  const alice = sharedAlice,
    bob = sharedBob;
  // The mobile private-chat run leaves the shared pages at phone width, where an open contact hides the list.
  for (const user of [alice, bob]) await user.page.setViewportSize({ width: 1400, height: 1000 });
  const direct = await api<{ id: string }>(
    alice.context,
    `/api/v1/conversations/direct/${bob.profile.id}`,
  );
  await api(alice.context, `/api/v1/conversations/${direct.id}/hide`, 'POST', {});
  await alice.page.goto(base + '/contacts');
  const row = alice.page.locator('.cbook-row').filter({ hasText: bob.profile.nickname });
  await row.click();
  await alice.page.getByRole('button', { name: 'Add a remark' }).click();
  await alice.page.getByRole('textbox', { name: 'Remark' }).fill('E2E friend remark');
  await alice.page.getByRole('textbox', { name: 'Remark' }).press('Enter');
  await expect(
    alice.page.locator('.cbook-row').filter({ hasText: 'E2E friend remark' }),
  ).toBeVisible();
  await alice.page.getByRole('button', { name: 'Send message', exact: true }).click();
  await expect(alice.page).toHaveURL(base + '/chat/' + direct.id);
  await alice.page.goto(base + '/contacts');
  await alice.page.locator('.cbook-row').filter({ hasText: 'E2E friend remark' }).click();
  await alice.page.getByRole('button', { name: 'Remove friend', exact: true }).click();
  await alice.page
    .getByRole('dialog')
    .getByRole('button', { name: 'Confirm', exact: true })
    .click();
  await expect(
    alice.page.locator('.cbook-row').filter({ hasText: 'E2E friend remark' }),
  ).toHaveCount(0);
  test.skip(
    process.env.DUOFOLK_ACCEPTANCE_WITHOUT_SEARCH === '1',
    'Finding a user needs Elasticsearch',
  );
  await alice.page.getByRole('button', { name: 'Add friend', exact: true }).click();
  await alice.page.getByRole('textbox', { name: 'Nickname or duofolk ID' }).fill(bob.profile.id);
  await alice.page.getByRole('button', { name: 'Search', exact: true }).click();
  await alice.page.getByRole('button', { name: 'Add', exact: true }).click();
  await alice.page.getByRole('button', { name: 'Send request', exact: true }).click();
  await expect(alice.page.getByText('Friend request sent')).toBeVisible();
  await bob.page.goto(base + '/contacts');
  await bob.page.getByRole('button', { name: /New friends/ }).click();
  // The earlier, already accepted request from Alice is listed too.
  await bob.page
    .locator('.cbook-row')
    .filter({ hasText: alice.profile.nickname })
    .filter({ hasText: 'Pending' })
    .click();
  await bob.page.getByRole('button', { name: 'Accept', exact: true }).click();
  await expect(
    bob.page
      .locator('.cbook-section .cbook-row')
      .filter({ hasText: alice.profile.nickname })
      .last(),
  ).toBeVisible();
});

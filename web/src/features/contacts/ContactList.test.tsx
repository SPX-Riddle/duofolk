import { beforeEach, expect, it, vi } from 'vitest';
import { render, within } from '@testing-library/react';
import { testProviders } from '../../test/providers';
import { setLanguage } from '../../shared/i18n';
import { ContactList } from './ContactList';
import type { Friend } from './ContactProfile';

const friend = (id: number): Friend => ({
  user: {
    id: String(id),
    type: 'human',
    nickname: `Friend ${id}`,
    language: 'en',
  },
  remark: '',
});

beforeEach(async () => {
  await setLanguage('en');
  vi.stubGlobal(
    'ResizeObserver',
    class {
      observe() {}
      unobserve() {}
      disconnect() {}
    },
  );
});

it('renders only the rows around the viewport, however many contacts there are', async () => {
  const contacts = Array.from({ length: 5000 }, (_, index) => friend(index + 1));
  const { Wrapper } = testProviders('/contacts');
  // jsdom lays nothing out, so the directory is created first with a fixed height; the
  // virtualizer reads the viewport when it attaches to the scroll element.
  const directory = document.createElement('div');
  directory.style.height = '600px';
  directory.style.overflow = 'auto';
  Object.defineProperty(directory, 'clientHeight', { configurable: true, value: 600 });
  document.body.appendChild(directory);
  const scrollElement = { current: directory };
  const view = render(
    <ContactList
      contacts={contacts}
      scrollElement={scrollElement}
      selected={() => false}
      onSelect={() => {}}
    />,
    {
      wrapper: Wrapper,
      container: directory,
    },
  );
  await new Promise((resolve) => setTimeout(resolve, 20));
  const rows = view.container.querySelectorAll('.cbook-row');
  // About eleven rows are visible and the overscan adds a few on each side, out of 5000.
  expect(rows.length).toBeGreaterThan(0);
  expect(rows.length).toBeLessThan(40);
  // The box is sized for every contact, so the directory can scroll the whole list.
  const box = view.container.querySelector<HTMLElement>('.cbook-virtual')!;
  expect(box.style.height).toBe(`${5000 * 57}px`);
  expect(within(box).queryByText('Friend 5000')).toBeNull();
  expect(within(box).getByText('Friend 1')).toBeInTheDocument();
  directory.remove();
});

import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { LanguagePicker } from './LanguagePicker';
import { preferredLanguage, setLanguage } from '../i18n';

beforeEach(async () => {
  localStorage.removeItem('duofolk.language');
  await setLanguage('zh-CN');
});
afterEach(() => localStorage.removeItem('duofolk.language'));

it.each([
  ['zh-CN', 'zh-CN'],
  ['en-US', 'en'],
  ['fr-FR', 'en'],
])('uses browser language %s without a saved preference', (browser, expected) => {
  vi.spyOn(navigator, 'language', 'get').mockReturnValue(browser);
  expect(preferredLanguage()).toBe(expected);
});

it('prefers the saved language over the browser language', () => {
  vi.spyOn(navigator, 'language', 'get').mockReturnValue('zh-CN');
  localStorage.setItem('duofolk.language', 'en');
  expect(preferredLanguage()).toBe('en');
});

it('lists Chinese first and preserves the selection and order when switching languages', async () => {
  render(<LanguagePicker />);
  const user = userEvent.setup();
  const picker = screen.getByRole('combobox');
  expect(picker).toHaveTextContent('简体中文');
  expect(picker).toHaveAttribute('aria-expanded', 'false');
  await user.click(picker);
  expect(
    screen.getAllByRole('option').map((option) => option.querySelector('span')?.textContent),
  ).toEqual(['简体中文', 'English']);
  expect(screen.getByRole('option', { name: '简体中文' })).toHaveAttribute('aria-selected', 'true');
  await user.click(screen.getByRole('option', { name: 'English' }));
  await waitFor(() => expect(picker).toHaveTextContent('English'));
  expect(localStorage.getItem('duofolk.language')).toBe('en');
  expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  expect(picker).toHaveFocus();
  await user.click(picker);
  expect(screen.getAllByRole('option')[0]).toHaveAccessibleName('简体中文');
  expect(screen.getByRole('option', { name: 'English' })).toHaveAttribute('aria-selected', 'true');
});

it('supports keyboard selection, Escape and Tab without changing language on dismissal', async () => {
  render(
    <>
      <LanguagePicker />
      <button>Next control</button>
    </>,
  );
  const user = userEvent.setup();
  const picker = screen.getByRole('combobox');
  await user.tab();
  expect(picker).toHaveFocus();
  await user.keyboard('{ArrowDown}{End}');
  expect(picker).toHaveAttribute(
    'aria-activedescendant',
    screen.getByRole('option', { name: 'English' }).id,
  );
  await user.keyboard('{Escape}');
  expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  expect(picker).toHaveTextContent('简体中文');
  expect(picker).toHaveFocus();
  await user.keyboard('{Enter}{ArrowDown}{Enter}');
  await waitFor(() => expect(picker).toHaveTextContent('English'));
  await user.keyboard(' {Home}');
  await user.tab();
  expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Next control' })).toHaveFocus();
  expect(picker).toHaveTextContent('English');
});

it('closes when clicking outside or toggling the trigger', async () => {
  render(
    <>
      <LanguagePicker />
      <button>Outside</button>
    </>,
  );
  const user = userEvent.setup();
  const picker = screen.getByRole('combobox');
  await user.click(picker);
  await user.click(picker);
  expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  await user.click(picker);
  await user.click(screen.getByRole('button', { name: 'Outside' }));
  expect(screen.queryByRole('listbox')).not.toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Outside' })).toHaveFocus();
});

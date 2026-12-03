import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { Toast } from './Toast';
import { setLanguage } from '../i18n';

beforeEach(async () => {
  await setLanguage('en');
  vi.useFakeTimers();
});
afterEach(() => {
  vi.useRealTimers();
});
it('floats outside the form and pauses the remaining success timer while hovered', () => {
  const close = vi.fn();
  render(
    <form>
      <Toast message="Saved" kind="success" onClose={close} />
    </form>,
  );
  const toast = screen.getByRole('status');
  expect(toast.parentElement).toBe(document.body);
  act(() => {
    vi.advanceTimersByTime(1000);
  });
  fireEvent.pointerEnter(toast);
  act(() => {
    vi.advanceTimersByTime(5000);
  });
  expect(close).not.toHaveBeenCalled();
  fireEvent.pointerLeave(toast);
  act(() => {
    vi.advanceTimersByTime(1999);
  });
  expect(close).not.toHaveBeenCalled();
  act(() => {
    vi.advanceTimersByTime(1);
  });
  expect(close).toHaveBeenCalledOnce();
});
it('keeps persistent errors until closed and labels the close button', () => {
  const close = vi.fn();
  render(<Toast message="Login failed" duration={null} onClose={close} />);
  act(() => {
    vi.advanceTimersByTime(60000);
  });
  expect(close).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));
  expect(close).toHaveBeenCalledOnce();
});

it('renders an error icon instead of an information letter', () => {
  render(<Toast message="Login failed" kind="error" duration={null} onClose={() => {}} />);
  const icon = screen.getByRole('alert').querySelector('.toast-icon');
  expect(icon).toHaveAttribute('aria-hidden', 'true');
  expect(icon).toHaveTextContent('');
  expect(icon?.querySelector('svg circle')).not.toBeNull();
  expect(icon?.querySelector('svg path')).toHaveAttribute('d', 'M12 7v6M12 17h.01');
});

it('dismisses with Escape and returns focus to the triggering control', () => {
  const close = vi.fn();
  const { rerender, unmount } = render(<button>Sign in</button>);
  screen.getByRole('button', { name: 'Sign in' }).focus();
  rerender(
    <>
      <button>Sign in</button>
      <Toast message="Login failed" duration={null} onClose={close} />
    </>,
  );
  expect(screen.getByRole('button', { name: 'Sign in' })).toHaveFocus();
  screen.getByRole('button', { name: 'Close' }).focus();
  fireEvent.keyDown(document.activeElement!, { key: 'Escape' });
  expect(close).toHaveBeenCalledOnce();
  expect(screen.getByRole('button', { name: 'Sign in' })).toHaveFocus();
  unmount();
  fireEvent.keyDown(document, { key: 'Escape' });
  expect(close).toHaveBeenCalledOnce();
});

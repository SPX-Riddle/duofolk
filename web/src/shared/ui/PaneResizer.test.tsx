import { expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { PaneResizer } from './PaneResizer';

it('keeps the list width within the layout limits and resets on double click', () => {
  const { container } = render(
    <div
      style={{ '--pane-min': '240px', '--pane-default': '272px', '--pane-max': '360px' } as never}
    >
      <section />
      <PaneResizer />
    </div>,
  );
  const layout = container.firstElementChild as HTMLElement;
  const handle = screen.getByRole('separator', { name: 'Resize list' });
  expect(handle).toHaveAttribute('aria-valuenow', '272');
  fireEvent.keyDown(handle, { key: 'End' });
  expect(layout.style.getPropertyValue('--pane-width')).toBe('360px');
  fireEvent.keyDown(handle, { key: 'ArrowRight' });
  expect(handle).toHaveAttribute('aria-valuenow', '360');
  fireEvent.keyDown(handle, { key: 'Home' });
  expect(layout.style.getPropertyValue('--pane-width')).toBe('240px');
  expect(handle).toHaveAttribute('aria-valuemin', '240');
  fireEvent.doubleClick(handle);
  expect(layout.style.getPropertyValue('--pane-width')).toBe('');
  expect(handle).toHaveAttribute('aria-valuenow', '272');
});

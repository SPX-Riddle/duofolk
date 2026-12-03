import { useRef, useState } from 'react';
import { expect, it } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { useDismiss } from './useDismiss';

function Menu() {
  const [open, setOpen] = useState(true);
  const root = useRef<HTMLDivElement>(null);
  useDismiss(root, open, () => setOpen(false));
  return (
    <>
      <div ref={root}>{open && <button>inside</button>}</div>
      <p>elsewhere</p>
    </>
  );
}

it('keeps the panel for presses inside and closes it for presses elsewhere or Escape', () => {
  const { rerender } = render(<Menu />);
  fireEvent.pointerDown(screen.getByRole('button', { name: 'inside' }));
  expect(screen.getByRole('button', { name: 'inside' })).toBeInTheDocument();
  fireEvent.pointerDown(screen.getByText('elsewhere'));
  expect(screen.queryByRole('button', { name: 'inside' })).not.toBeInTheDocument();
  rerender(<Menu key="again" />);
  fireEvent.keyDown(document, { key: 'Escape' });
  expect(screen.queryByRole('button', { name: 'inside' })).not.toBeInTheDocument();
});

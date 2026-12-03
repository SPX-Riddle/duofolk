import { type ReactNode } from 'react';
import type { SearchRender } from './shared';

export function SearchSlot({
  render,
  close,
  trigger,
}: {
  render: SearchRender;
  close: () => void;
  trigger: ReactNode;
}) {
  return render(close, trigger);
}

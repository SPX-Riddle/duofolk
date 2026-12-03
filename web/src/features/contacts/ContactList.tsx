import { useLayoutEffect, useMemo, useRef, useState } from 'react';
import { AiTag } from '../../shared/ui/AiTag';
import { useVirtualizer } from '@tanstack/react-virtual';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import type { Friend } from './ContactProfile';

/** One row of the contacts list: 55px tall with the 2px gap the directory used to space them. */
const ROW_HEIGHT = 57;

/**
 * The contacts of the directory, rendered only around the viewport. The directory is the
 * scroll element; the list tells the virtualizer how far down it starts so rows position
 * correctly beneath the requests and groups sections above it.
 *
 * Rows are a fixed height (one avatar, one line of text), so the estimate is exact and
 * no row is measured; measuring would re-render the list on every layout pass.
 */
export function ContactList({
  contacts,
  scrollElement,
  selected,
  onSelect,
}: {
  contacts: Friend[];
  scrollElement: React.RefObject<HTMLElement | null>;
  selected: (id: string) => boolean;
  onSelect: (id: string) => void;
}) {
  const parent = useRef<HTMLDivElement>(null);
  // Measured once after mount: reading the offset on every render would feed the virtualizer a
  // changing option and loop. The sections above this list do not change size while it is open.
  const [offset, setOffset] = useState(0);
  useLayoutEffect(() => setOffset(parent.current?.offsetTop ?? 0), []);
  // React Compiler is not enabled; TanStack owns the virtualizer lifecycle.
  // eslint-disable-next-line react-hooks/incompatible-library
  const virtual = useVirtualizer({
    count: contacts.length,
    getScrollElement: () => scrollElement.current,
    estimateSize: () => ROW_HEIGHT,
    overscan: 8,
    scrollMargin: offset,
    getItemKey: (index) => contacts[index].user.id,
  });
  // The name a contact is sorted and shown by: their remark, else the nickname.
  const shown = useMemo(
    () => contacts.map((item) => item.remark || item.user.nickname),
    [contacts],
  );
  return (
    <div
      ref={parent}
      className="cbook-section cbook-virtual"
      style={{ height: virtual.getTotalSize() }}
    >
      {virtual.getVirtualItems().map((row) => {
        const item = contacts[row.index];
        return (
          <button
            type="button"
            key={item.user.id}
            data-index={row.index}
            className={`cbook-row ${selected(item.user.id) ? 'selected' : ''}`}
            style={{ transform: `translateY(${row.start - offset}px)` }}
            onClick={() => onSelect(item.user.id)}
          >
            <IdentityAvatar
              nickname={item.user.nickname}
              avatarUrl={item.user.avatarUrl}
              type={item.user.type}
            />
            <span className="cbook-row-copy">
              <span className="cbook-row-name">
                <span>{shown[row.index]}</span>
                {item.user.type === 'agent' && <AiTag />}
              </span>
            </span>
          </button>
        );
      })}
    </div>
  );
}

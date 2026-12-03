import {
  useLayoutEffect,
  useRef,
  useState,
  type KeyboardEventHandler,
  type ReactNode,
  type RefObject,
} from 'react';
import { createPortal } from 'react-dom';

/** Follow an anchor inside independently scrolling and virtualized panels. */
export function AnchoredPopover({
  anchor,
  boundarySelector,
  onClose,
  children,
  label,
  role = 'group',
  onKeyDown,
}: {
  anchor: RefObject<HTMLElement | null>;
  boundarySelector?: string;
  onClose: () => void;
  children: ReactNode;
  label: string;
  role?: 'group' | 'menu' | 'dialog';
  onKeyDown?: KeyboardEventHandler<HTMLDivElement>;
}) {
  const panel = useRef<HTMLDivElement>(null);
  const [position, setPosition] = useState({ top: 0, left: 0, maxHeight: 300 });
  useLayoutEffect(() => {
    const boundary = boundarySelector ? anchor.current?.closest(boundarySelector) : null;
    const align = () => {
      const element = anchor.current;
      if (!element?.isConnected) {
        onClose();
        return;
      }
      const box = element.getBoundingClientRect();
      const bounds = boundary?.getBoundingClientRect() ?? { top: 0, bottom: window.innerHeight };
      if (box.bottom < bounds.top || box.top > bounds.bottom) {
        onClose();
        return;
      }
      const height = panel.current?.scrollHeight ?? 200;
      const width = panel.current?.offsetWidth ?? 200;
      const below = Math.max(0, bounds.bottom - box.bottom - 8);
      const above = Math.max(0, box.top - bounds.top - 8);
      const up = below < height && above > below;
      const maxHeight = Math.max(40, up ? above : below);
      setPosition({
        top: up
          ? Math.max(bounds.top + 4, box.top - Math.min(height, maxHeight) - 4)
          : box.bottom + 4,
        left: Math.max(8, Math.min(box.left, window.innerWidth - width - 8)),
        maxHeight,
      });
    };
    const outside = (event: PointerEvent) => {
      if ((event.target as HTMLElement).closest('[role="dialog"]')) return;
      if (
        !panel.current?.contains(event.target as Node) &&
        !anchor.current?.contains(event.target as Node)
      )
        onClose();
    };
    const escape = (event: KeyboardEvent) => {
      if ((event.target as HTMLElement).closest('[role="dialog"]')) return;
      if (event.key === 'Escape') {
        event.stopPropagation();
        onClose();
        anchor.current?.focus();
      }
    };
    const observer = typeof ResizeObserver === 'undefined' ? undefined : new ResizeObserver(align);
    if (boundary) observer?.observe(boundary);
    if (panel.current) observer?.observe(panel.current);
    align();
    panel.current?.querySelector<HTMLButtonElement>('button')?.focus();
    window.addEventListener('resize', align);
    document.addEventListener('scroll', align, true);
    document.addEventListener('pointerdown', outside);
    document.addEventListener('keydown', escape);
    return () => {
      observer?.disconnect();
      window.removeEventListener('resize', align);
      document.removeEventListener('scroll', align, true);
      document.removeEventListener('pointerdown', outside);
      document.removeEventListener('keydown', escape);
    };
  }, [anchor, boundarySelector, onClose]);
  return createPortal(
    <div
      ref={panel}
      className="message-popover"
      role={role}
      aria-label={label}
      onKeyDown={onKeyDown}
      style={{ position: 'fixed', ...position }}
    >
      {children}
    </div>,
    document.body,
  );
}

import styles from './FlyoutMenu.module.css';
import {
  useLayoutEffect,
  useRef,
  useState,
  type KeyboardEvent,
  type ReactNode,
  type RefObject,
} from 'react';

/**
 * A submenu beside a menu item. It is fixed, so the menu it belongs to may scroll without
 * clipping it; Escape, ArrowLeft, Tab or a press anywhere else close it.
 */
export function FlyoutMenu({
  id,
  anchor,
  label,
  onClose,
  children,
}: {
  id?: string;
  anchor: RefObject<HTMLElement | null>;
  label: string;
  onClose: () => void;
  children: ReactNode;
}) {
  const panel = useRef<HTMLDivElement>(null);
  const [position, setPosition] = useState({ top: 0, left: 0 });
  useLayoutEffect(() => {
    const place = () => {
      const item = anchor.current;
      const menu = panel.current;
      if (!item || !menu) return;
      const itemBox = item.getBoundingClientRect();
      const parentBox = item.closest('[role="menu"]')?.getBoundingClientRect();
      setPosition({
        left: Math.max(
          8,
          Math.min(
            (parentBox?.right ?? itemBox.right) + 4,
            window.innerWidth - menu.offsetWidth - 8,
          ),
        ),
        top: Math.max(8, Math.min(itemBox.top - 6, window.innerHeight - menu.offsetHeight - 8)),
      });
    };
    const outside = (event: PointerEvent) => {
      const target = event.target as Node;
      if (!panel.current?.contains(target) && !anchor.current?.contains(target)) onClose();
    };
    place();
    // The parent menu moves on the same events; measure again once it has.
    const frame = requestAnimationFrame(place);
    // Focus starts on the chosen option, where there is one.
    const chosen = panel.current?.querySelector<HTMLElement>('[aria-checked="true"]');
    (chosen ?? panel.current?.querySelector<HTMLElement>('button'))?.focus({
      preventScroll: true,
    });
    window.addEventListener('resize', place);
    document.addEventListener('scroll', place, true);
    document.addEventListener('pointerdown', outside);
    return () => {
      cancelAnimationFrame(frame);
      window.removeEventListener('resize', place);
      document.removeEventListener('scroll', place, true);
      document.removeEventListener('pointerdown', outside);
    };
  }, [anchor, onClose]);
  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const items = [...event.currentTarget.querySelectorAll<HTMLElement>('button:not(:disabled)')];
    const index = items.indexOf(document.activeElement as HTMLElement);
    switch (event.key) {
      case 'ArrowDown':
      case 'ArrowUp':
        event.preventDefault();
        event.stopPropagation();
        items[
          (index + (event.key === 'ArrowDown' ? 1 : -1) + items.length) % items.length
        ]?.focus();
        break;
      case 'Home':
      case 'End':
        event.preventDefault();
        event.stopPropagation();
        items[event.key === 'Home' ? 0 : items.length - 1]?.focus();
        break;
      case 'ArrowLeft':
      case 'Escape':
        event.preventDefault();
        event.stopPropagation();
        onClose();
        anchor.current?.focus();
        break;
      case 'Tab':
        onClose();
        break;
    }
  };
  return (
    <div
      id={id}
      ref={panel}
      role="menu"
      tabIndex={-1}
      aria-label={label}
      className={styles.flyout}
      style={{ position: 'fixed', ...position }}
      onKeyDown={onKeyDown}
    >
      {children}
    </div>
  );
}

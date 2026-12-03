import styles from './PaneResizer.module.css';
import { useLayoutEffect, useRef, type KeyboardEvent, type PointerEvent } from 'react';
import { useTranslation } from 'react-i18next';

// Kept in memory only: the session shares one width across chat and contacts.
let chosenWidth: number | undefined;
const STEP = 16;

function bounds(layout: HTMLElement) {
  const style = getComputedStyle(layout);
  const read = (name: string) => Number.parseFloat(style.getPropertyValue(name)) || 0;
  return { min: read('--pane-min'), max: read('--pane-max'), initial: read('--pane-default') };
}

/** Drag handle on the right edge of the list column; the layout's CSS owns the size limits. */
export function PaneResizer() {
  const { t } = useTranslation();
  const handle = useRef<HTMLDivElement>(null);
  const drag = useRef<{ x: number; width: number }>(undefined);
  const layout = () => handle.current?.parentElement ?? undefined;
  const apply = (width?: number) => {
    const element = layout();
    if (!element) return;
    const limit = bounds(element);
    const next = width === undefined ? undefined : Math.min(limit.max, Math.max(limit.min, width));
    chosenWidth = next;
    if (next === undefined) element.style.removeProperty('--pane-width');
    else element.style.setProperty('--pane-width', `${next}px`);
    // ARIA values follow the drag directly so moving the pointer does not re-render the page.
    handle.current?.setAttribute('aria-valuenow', String(Math.round(next ?? limit.initial)));
    handle.current?.setAttribute('aria-valuemin', String(limit.min));
    handle.current?.setAttribute('aria-valuemax', String(limit.max));
  };
  useLayoutEffect(() => {
    apply(chosenWidth);
    const resize = () => apply(chosenWidth);
    window.addEventListener('resize', resize);
    return () => window.removeEventListener('resize', resize);
    // The handle mounts once per layout; later widths come from user input.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
  const current = () =>
    chosenWidth ?? layout()?.firstElementChild?.getBoundingClientRect().width ?? 0;
  const start = (event: PointerEvent<HTMLDivElement>) => {
    if (event.button !== 0) return;
    event.preventDefault();
    event.currentTarget.setPointerCapture(event.pointerId);
    drag.current = { x: event.clientX, width: current() };
    document.body.classList.add('pane-resizing');
  };
  const move = (event: PointerEvent<HTMLDivElement>) => {
    if (drag.current) apply(drag.current.width + event.clientX - drag.current.x);
  };
  const end = () => {
    drag.current = undefined;
    document.body.classList.remove('pane-resizing');
  };
  const key = (event: KeyboardEvent<HTMLDivElement>) => {
    const element = layout();
    if (!element) return;
    const limit = bounds(element);
    const next = {
      ArrowLeft: current() - STEP,
      ArrowRight: current() + STEP,
      Home: limit.min,
      End: limit.max,
    }[event.key];
    if (next === undefined) return;
    event.preventDefault();
    apply(next);
  };
  return (
    // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions -- pointer and keyboard handling of the focusable separator (WAI-ARIA window splitter)
    <div
      ref={handle}
      className={styles.paneResizer}
      role="separator"
      aria-orientation="vertical"
      aria-label={t('Resize list')}
      // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- focusable separator, the WAI-ARIA window splitter pattern
      tabIndex={0}
      title={t('Drag to resize; double-click to reset')}
      onPointerDown={start}
      onPointerMove={move}
      onPointerUp={end}
      onPointerCancel={end}
      onLostPointerCapture={end}
      onDoubleClick={() => apply(undefined)}
      onKeyDown={key}
    />
  );
}

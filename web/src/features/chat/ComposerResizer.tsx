import styles from './ComposerResizer.module.css';
import { type RefObject } from 'react';
import { useTranslation } from 'react-i18next';

/** Drag handle (pointer or arrow keys) for the composer height. */
export function ComposerResizer({
  bounds,
  box,
  onResize,
  onReset,
}: {
  bounds: { min: number; max: number; initial: number };
  box: RefObject<HTMLDivElement | null>;
  onResize: (height: number) => void;
  onReset: () => void;
}) {
  const { t } = useTranslation();
  return (
    // eslint-disable-next-line jsx-a11y/no-noninteractive-element-interactions -- pointer and keyboard handling of the focusable separator (WAI-ARIA window splitter)
    <div
      className={styles.composerResize}
      role="separator"
      aria-orientation="horizontal"
      aria-label={t('Resize message input')}
      aria-valuemin={bounds.min}
      aria-valuemax={bounds.max}
      // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex -- focusable separator, the WAI-ARIA window splitter pattern
      tabIndex={0}
      onPointerDown={(event) => {
        const startY = event.clientY,
          startHeight = box.current?.offsetHeight ?? bounds.initial;
        event.currentTarget.setPointerCapture(event.pointerId);
        const move = (next: PointerEvent) => onResize(startHeight + startY - next.clientY);
        const stop = () => {
          window.removeEventListener('pointermove', move);
          window.removeEventListener('pointerup', stop);
        };
        window.addEventListener('pointermove', move);
        window.addEventListener('pointerup', stop);
      }}
      onDoubleClick={() => {
        onReset();
      }}
      onKeyDown={(event) => {
        const step = event.key === 'ArrowUp' ? 16 : event.key === 'ArrowDown' ? -16 : 0;
        if (!step) return;
        event.preventDefault();
        onResize((box.current?.offsetHeight ?? bounds.initial) + step);
      }}
    />
  );
}

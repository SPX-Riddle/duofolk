import styles from './Toast.module.css';
import { cx } from '../cx';
import { intervals } from '../intervals';
import { useEffect, useRef } from 'react';
import { createPortal } from 'react-dom';
import { useTranslation } from 'react-i18next';

export function Toast({
  message,
  kind = 'error',
  duration,
  onClose,
}: {
  message: string;
  kind?: 'error' | 'success' | 'info' | 'warning';
  duration?: number | null;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const element = useRef<HTMLDivElement>(null);
  const close = useRef(onClose);
  const pause = useRef(() => {});
  const resume = useRef(() => {});
  const hovering = useRef(false);
  const focused = useRef(false);
  const returnFocus = useRef<HTMLElement | null>(null);
  const milliseconds =
    duration === undefined
      ? kind === 'success'
        ? intervals.successFeedback
        : intervals.errorFeedback
      : duration;
  useEffect(() => {
    close.current = onClose;
  }, [onClose]);
  const dismiss = () => {
    if (element.current?.contains(document.activeElement) && returnFocus.current?.isConnected)
      returnFocus.current.focus();
    close.current();
  };
  useEffect(() => {
    const active = document.activeElement;
    if (active instanceof HTMLElement && !element.current?.contains(active))
      returnFocus.current = active;
    const escape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.defaultPrevented) return;
      event.preventDefault();
      if (element.current?.contains(document.activeElement) && returnFocus.current?.isConnected)
        returnFocus.current.focus();
      close.current();
    };
    document.addEventListener('keydown', escape);
    return () => document.removeEventListener('keydown', escape);
  }, []);
  useEffect(() => {
    if (milliseconds === null) return;
    let remaining = milliseconds;
    let started = 0;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const stop = () => {
      if (timer === undefined) return;
      clearTimeout(timer);
      timer = undefined;
      remaining = Math.max(0, remaining - (performance.now() - started));
    };
    const start = () => {
      if (
        timer !== undefined ||
        hovering.current ||
        focused.current ||
        document.visibilityState === 'hidden'
      )
        return;
      started = performance.now();
      timer = setTimeout(() => close.current(), remaining);
    };
    const visibility = () => {
      if (document.visibilityState === 'hidden') stop();
      else start();
    };
    pause.current = stop;
    resume.current = start;
    start();
    document.addEventListener('visibilitychange', visibility);
    return () => {
      stop();
      document.removeEventListener('visibilitychange', visibility);
    };
  }, [message, milliseconds]);
  return createPortal(
    <div
      ref={element}
      className={cx(
        'toast',
        styles.toastFloating,
        kind === 'success' && 'toast-success',
        kind === 'error' && styles.toastError,
        kind === 'warning' && styles.toastWarning,
      )}
      role={kind === 'error' || kind === 'warning' ? 'alert' : 'status'}
      onPointerEnter={() => {
        hovering.current = true;
        pause.current();
      }}
      onPointerLeave={() => {
        hovering.current = false;
        resume.current();
      }}
      onFocus={() => {
        focused.current = true;
        pause.current();
      }}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) {
          focused.current = false;
          resume.current();
        }
      }}
    >
      <span className="toast-icon" aria-hidden="true">
        <svg
          width="18"
          height="18"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          strokeWidth="1.8"
          strokeLinecap="round"
          strokeLinejoin="round"
          focusable="false"
        >
          <circle cx="12" cy="12" r="9" />
          {kind === 'success' ? (
            <path d="m8 12 3 3 5-6" />
          ) : kind === 'info' ? (
            <path d="M12 11v6M12 7h.01" />
          ) : (
            <path d="M12 7v6M12 17h.01" />
          )}
        </svg>
      </span>
      <span>{message}</span>
      <button type="button" aria-label={t('Close')} onClick={dismiss}>
        ×
      </button>
    </div>,
    document.body,
  );
}

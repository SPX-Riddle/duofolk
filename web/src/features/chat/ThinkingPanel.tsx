import styles from './ThinkingPanel.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { TurnsThinkingData } from '../../shared/protocol/http';
import { useRuntime } from '../../app/context';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';

/**
 * Header bar of an Agent reply bubble: progress or outcome, time spent, and the thinking.
 * While the Agent is still thinking the panel stays open and follows the text; it folds once
 * when the reply starts. Without thinking the bar is a plain status line.
 */
export function ThinkingPanel({
  text,
  live = false,
  liveLabel,
  source,
  thinking = true,
  outcome = 'done',
  elapsed,
  replying = false,
  action,
}: {
  /** Streamed thinking, when it is known locally. */
  text?: string;
  /** True while the Agent is still working. */
  live?: boolean;
  /** Status text shown while live before any thinking arrives (e.g. Queued or Processing). */
  liveLabel?: string;
  /** Loads retained thinking for a published reply on first expansion. */
  source?: { conversationId: string; turnId: string; asAgent?: string };
  /** Whether there is thinking to expand. */
  thinking?: boolean;
  /** How the turn ended, when it is no longer live. */
  outcome?: 'done' | 'stopped' | 'failed';
  /** Time spent so far or in total, already formatted. */
  elapsed?: string;
  /** The reply text has started, so the thinking folds. */
  replying?: boolean;
  /** Right-aligned header control (e.g. Stop), kept separate from the thinking toggle. */
  action?: ReactNode;
}) {
  const { t } = useTranslation();
  const { api } = useRuntime();
  // Thinking streams open; it folds once the reply text takes over.
  const streaming = live && text !== undefined && !replying;
  const [open, setOpen] = useState(streaming);
  const [loaded, setLoaded] = useState<TurnsThinkingData>();
  const [error, setError] = useState<unknown>();
  const body = useRef<HTMLDivElement>(null);
  const wasStreaming = useRef(streaming);
  useEffect(() => {
    if (wasStreaming.current && !streaming) setOpen(false);
    if (!wasStreaming.current && streaming) setOpen(true);
    wasStreaming.current = streaming;
  }, [streaming]);
  const content = text ?? loaded?.text;
  useEffect(() => {
    if (streaming && open && body.current) body.current.scrollTop = body.current.scrollHeight;
  }, [content, streaming, open]);
  const toggle = () => {
    const next = !open;
    setOpen(next);
    if (next && source && text === undefined && !loaded)
      void api
        .request<TurnsThinkingData>(
          endpoints.conversations.thinking(source.conversationId, source.turnId, {
            asAgent: source.asAgent,
          }),
          { active: true },
        )
        .then(setLoaded)
        .catch(setError);
  };
  const icon = live ? (
    <span className={styles.thinkingSpin} aria-hidden="true" />
  ) : (
    <Icon
      name={
        outcome === 'done' ? 'check-circle' : outcome === 'stopped' ? 'stop-circle' : 'alert-circle'
      }
      className={cx(styles.thinkingIcon, styles[outcome])}
    />
  );
  const label = thinking
    ? t(streaming ? 'Thinking…' : 'Thinking')
    : live
      ? (liveLabel ?? t('Elapsed'))
      : t(outcome === 'done' ? 'Completed' : outcome === 'stopped' ? 'Stopped' : 'Not completed');
  const time = elapsed && <span className={styles.thinkingElapsed}>{elapsed}</span>;
  if (!thinking)
    return (
      <section className={cx('thinking-panel', live ? styles.live : '')}>
        <div className={cx(styles.thinkingHeader, action ? styles.withAction : '')}>
          <div className={styles.thinkingStatus}>
            {icon}
            <span>{label}</span>
            {time}
          </div>
          {action && <div className={styles.thinkingAction}>{action}</div>}
        </div>
      </section>
    );
  return (
    <section className={cx('thinking-panel', streaming ? styles.live : '', open ? 'open' : '')}>
      <div className={cx(styles.thinkingHeader, action ? styles.withAction : '')}>
        <button
          type="button"
          className={styles.thinkingToggle}
          aria-expanded={open}
          onClick={toggle}
        >
          {icon}
          <span>{label}</span>
          {time}
          <span className={styles.thinkingChevron} aria-hidden="true" />
        </button>
        {action && <div className={styles.thinkingAction}>{action}</div>}
      </div>
      {open && (
        <div className={styles.thinkingBody} ref={body}>
          <Failure error={error} />
          {loaded?.truncated && (
            <p className={styles.thinkingNote}>{t('Thinking was truncated')}</p>
          )}
          {content ? (
            <p className={styles.thinkingText}>{content}</p>
          ) : (
            !error && (
              <p className={styles.thinkingNote}>{streaming ? t('Thinking…') : t('app.loading')}</p>
            )
          )}
        </div>
      )}
    </section>
  );
}

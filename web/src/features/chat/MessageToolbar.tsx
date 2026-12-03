import styles from './MessageToolbar.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { useCallback, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { Message } from '../../shared/protocol/common';
import { useRuntime } from '../../app/context';
import { AnchoredPopover } from '../../shared/ui/AnchoredPopover';
import { Confirm } from '../../shared/ui/Confirm';
import { Failure } from '../../shared/ui/Feedback';
import { MAX_QUOTES, useMessageInteractions } from './useMessageInteractions';
import { userContent } from './model';
import { Icon } from '../../shared/ui/Icon';
import { reactionEmoji } from './emoji';
import { copyText } from '../../shared/clipboard';

export function MessageToolbar({ message, canRecall }: { message: Message; canRecall: boolean }) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const actions = useMessageInteractions();
  const [menu, setMenu] = useState<'more' | 'react'>();
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(false);
  const anchor = useRef<HTMLButtonElement>(null);
  const reactAnchor = useRef<HTMLButtonElement>(null);
  const root = useRef<HTMLDivElement>(null);
  const [position, setPosition] = useState({ left: 0, top: 24 });
  const close = useCallback(() => setMenu(undefined), []);
  useLayoutEffect(() => {
    const toolbar = root.current;
    const content = toolbar?.closest('.message-content');
    const bubble = content?.querySelector('.bubble');
    const timeline = toolbar?.closest('.timeline');
    if (!toolbar || !content || !bubble || !timeline) return;
    const align = () => {
      const box = bubble.getBoundingClientRect(),
        origin = content.getBoundingClientRect(),
        bounds = timeline.getBoundingClientRect();
      const width = toolbar.offsetWidth;
      const preferred = toolbar.closest('.message')?.classList.contains('own')
        ? box.left - width - 8
        : box.right + 8;
      setPosition({
        left:
          Math.max(bounds.left + 8, Math.min(preferred, bounds.right - width - 8)) - origin.left,
        top: box.top - origin.top,
      });
    };
    const observer = new ResizeObserver(align);
    observer.observe(bubble);
    observer.observe(timeline);
    align();
    return () => observer.disconnect();
  }, []);
  if (!actions || actions.selection || actions.active !== message.id) return null;
  const mutate = async (action: 'recall' | 'delete') => {
    await runtime.api.request(
      endpoints.conversations.message(
        message.conversationId,
        message.id,
        action === 'recall' ? '/recall' : '',
      ),
      {
        method: action === 'recall' ? 'POST' : 'DELETE',
        ...(action === 'recall' ? { body: {} } : {}),
      },
    );
    close();
  };
  return (
    <div
      ref={root}
      className={styles.msgToolbar}
      style={position}
      role="toolbar"
      aria-label={t('Message actions')}
    >
      <button
        ref={reactAnchor}
        aria-label={t('React')}
        data-tooltip={t('React')}
        aria-expanded={menu === 'react'}
        onClick={() => setMenu(menu === 'react' ? undefined : 'react')}
      >
        <Icon name="smile" />
      </button>
      <button
        aria-label={t('Reply')}
        data-tooltip={t('Reply')}
        disabled={
          actions.quotes.length >= MAX_QUOTES && !actions.quotes.some((q) => q.id === message.id)
        }
        onClick={() => {
          actions.reply(message);
          actions.activate(undefined);
        }}
      >
        <Icon name="quote" />
      </button>
      <button
        aria-label={t('Forward')}
        disabled={userContent(message)?.forwarded}
        data-tooltip={t('Forward')}
        onClick={() => {
          actions.forward({
            conversationId: message.conversationId,
            messageIds: [message.id],
            mode: 'individual',
          });
          close();
        }}
      >
        <Icon name="forward" />
      </button>
      <button
        ref={anchor}
        aria-label={t('More')}
        data-tooltip={t('More')}
        aria-expanded={menu === 'more'}
        onClick={() => setMenu(menu === 'more' ? undefined : 'more')}
      >
        <Icon name="more" />
      </button>
      {menu && (
        <AnchoredPopover
          anchor={menu === 'react' ? reactAnchor : anchor}
          boundarySelector=".timeline"
          onClose={close}
          label={t(menu === 'react' ? 'React' : 'More')}
        >
          <Failure error={error} />
          {menu === 'react' ? (
            <div className={styles.reactionPicker}>
              {reactionEmoji.map((emoji) => (
                <button
                  key={emoji}
                  disabled={busy}
                  aria-label={emoji}
                  onClick={() => {
                    setBusy(true);
                    void runtime.api
                      .request(
                        endpoints.conversations.message(
                          message.conversationId,
                          message.id,
                          '/reaction',
                        ),
                        {
                          method: 'PUT',
                          body: {
                            emoji,
                            active: !message.reactions?.some(
                              (value) => value.emoji === emoji && value.mine,
                            ),
                          },
                        },
                      )
                      .then(close)
                      .catch(setError)
                      .finally(() => setBusy(false));
                  }}
                >
                  {emoji}
                </button>
              ))}
            </div>
          ) : (
            <div className={styles.messageMenu}>
              <button
                onClick={() => {
                  void copyText(userContent(message)?.text ?? '')
                    .then(close)
                    .catch(setError);
                }}
              >
                <Icon name="copy" />
                {t('Copy')}
              </button>
              <button onClick={() => actions.select(message.id)}>
                <Icon name="square-check" />
                {t('Select messages')}
              </button>
              {canRecall && (
                <Confirm
                  label={t('Recall')}
                  icon={<Icon name="undo" />}
                  triggerClassName={styles.messageMenuItem}
                  description={t('Recall copy')}
                  confirmLabel={t('Recall')}
                  destructive
                  action={() => mutate('recall')}
                />
              )}
              <Confirm
                label={t('Delete')}
                icon={<Icon name="trash" />}
                triggerClassName={cx(styles.messageMenuItem, 'danger-text')}
                description={t('Delete one copy')}
                confirmLabel={t('Delete')}
                action={() => mutate('delete')}
                destructive
              />
            </div>
          )}
        </AnchoredPopover>
      )}
    </div>
  );
}

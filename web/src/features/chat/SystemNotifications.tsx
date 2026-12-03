import styles from './SystemNotifications.module.css';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import { Failure } from '../../shared/ui/Feedback';
import { dayOnlyLabel, formatTime } from '../../shared/time';
import { Icon } from '../../shared/ui/Icon';
import { sequence } from './model';
import { NotificationCard } from './NotificationCard';

export function SystemNotifications({ id }: { id: string }) {
  const { t, i18n } = useTranslation();
  const runtime = useRuntime();
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const room = useStore(runtime.chat.store, (state) => state.rooms[id]);
  const [busy, setBusy] = useState(false);
  const atTop = useRef(true);
  const messages = Object.values(room?.messages ?? {}).sort((a, b) => sequence(b.seq, a.seq));
  useEffect(() => {
    const mark = () => {
      if (atTop.current && document.visibilityState === 'visible' && room?.through)
        runtime.chat.markRead(id, room.through);
    };
    mark();
    document.addEventListener('visibilitychange', mark);
    return () => document.removeEventListener('visibilitychange', mark);
  }, [runtime, id, room?.through]);
  if (!room || room.loading)
    return (
      <section className={styles.noticeFeed} aria-busy="true">
        <div className={styles.noticeFeedInner}>
          <div className={styles.noticeSkeleton} />
          <div className={styles.noticeSkeleton} />
        </div>
      </section>
    );
  return (
    <section
      className={styles.noticeFeed}
      onScroll={(event) => {
        atTop.current = event.currentTarget.scrollTop < 32;
        if (atTop.current && room?.through && document.visibilityState === 'visible')
          runtime.chat.markRead(id, room.through);
      }}
    >
      <div className={styles.noticeFeedInner}>
        <Failure error={room.error} />
        {messages.length === 0 && (
          <div className={styles.noticeEmpty}>
            <Icon name="bell" />
            <strong>{t('No notifications yet')}</strong>
            <p>{t('Friend requests, Agent connections and platform notices appear here.')}</p>
          </div>
        )}
        {messages.map((message, index) => {
          const day = formatTime(message.sentAt, zone).slice(0, 10);
          const previous = messages[index - 1];
          return (
            <div key={message.id}>
              {(!previous || formatTime(previous.sentAt, zone).slice(0, 10) !== day) && (
                <p className={styles.noticeDay}>
                  {dayOnlyLabel(message.sentAt, zone, t, i18n.language)}
                </p>
              )}
              <NotificationCard message={message} />
            </div>
          );
        })}
        {room.hasOlder && (
          <button
            type="button"
            className={styles.noticeMore}
            disabled={busy}
            onClick={() => {
              setBusy(true);
              void runtime.chat.older(id).finally(() => setBusy(false));
            }}
          >
            {t('Load earlier notifications')}
          </button>
        )}
      </div>
    </section>
  );
}

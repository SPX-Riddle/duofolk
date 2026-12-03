import styles from './Timeline.module.css';
import { endpoints } from '../../shared/endpoints';
import { useEffect, useLayoutEffect, useRef, useState, useMemo } from 'react';
import { useVirtualizer } from '@tanstack/react-virtual';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import type { Conversation, Profile } from '../../shared/protocol/common';
import { useResource } from '../../shared/resource';
import { useRuntime } from '../../app/context';
import { JumpPills } from './JumpPills';
import { TimelineMessage } from './TimelineMessage';
import { LocalSend, LocalSends } from './LocalSends';
import { useUnreadJumps } from './useUnreadJumps';
import { sequence, type TimelineEntry } from './model';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
function snapshot(conversation?: Conversation) {
  return conversation
    ? {
        readSeq: conversation.readSeq,
        unread: conversation.unread,
        mention: !!conversation.hasUnreadMention,
      }
    : null;
}
export function Timeline({
  id,
  members,
  group = false,
}: {
  id: string;
  members: Profile[];
  group?: boolean;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const viewer = useStore(runtime.scope.store, (s) => s.user?.id);
  const peerId = group ? undefined : members.find((member) => member.id !== viewer)?.id;
  const room = useStore(runtime.chat.store, (s) => s.rooms[id]);
  const intents = useStore(runtime.chat.store, (s) => s.intents);
  const location = useStore(runtime.chat.store, (s) =>
    s.location?.roomId === id ? s.location : null,
  );
  const parent = useRef<HTMLDivElement>(null);
  const atBottom = useRef(true);
  // Last wheel, touch, pointer or key input; scroll events without it come from layout changes.
  const userInput = useRef(-Infinity);
  const lastLocation = useRef<typeof location>(null);
  const readSeq = useRef('0');
  const anchor = useRef<{ height: number; top: number } | undefined>(undefined);
  const [unseen, setUnseen] = useState(0);
  const [loadingOlder, setLoadingOlder] = useState(false);
  const previousLast = useRef('0');
  // Read position when the chat was opened; marking it read right away must not erase it.
  const [entry, setEntry] = useState(() =>
    snapshot(runtime.chat.store.getState().conversations.items.find((c) => c.id === id)),
  );
  const summary = useResource<Conversation>(entry ? null : endpoints.conversations.get(id));
  if (!entry && summary.data) setEntry(snapshot(summary.data));
  const messages = useMemo(
    () => Object.values(room?.messages ?? {}).sort((a, b) => sequence(a.seq, b.seq)),
    [room?.messages],
  );
  // Local sends that have a receipt sit among the server messages, placed by their seq.
  const entries = useMemo(() => {
    const list: TimelineEntry[] = messages.map((message) => ({
      key: message.id,
      seq: message.seq,
      message,
    }));
    for (const intent of Object.values(intents))
      if (intent.frame.data.conversationId === id && intent.message)
        list.push({
          key: intent.frame.data.clientRequestId,
          seq: intent.message.seq,
          intent,
        });
    return list.sort((a, b) => sequence(a.seq, b.seq));
  }, [messages, intents, id]);
  const { mentionList, pendingMentions, firstUnread, unreadSeen, setUnreadSeen, setSeen, review } =
    useUnreadJumps(id, group, entry, entries, parent);
  // React Compiler is not enabled; TanStack owns the virtualizer lifecycle.
  // eslint-disable-next-line react-hooks/incompatible-library
  const virtual = useVirtualizer({
    count: entries.length,
    getScrollElement: () => parent.current,
    estimateSize: () => 160,
    overscan: 8,
    getItemKey: (i) => entries[i].key,
  });
  const items = virtual.getVirtualItems();
  const ids = items.map((item) => entries[item.index].key).join(',');
  useLayoutEffect(() => {
    const element = parent.current;
    if (!element) return;
    if (anchor.current) {
      element.scrollTop = anchor.current.top + element.scrollHeight - anchor.current.height;
      anchor.current = undefined;
    } else if (atBottom.current && !location) element.scrollTop = element.scrollHeight;
  }, [messages.length, room?.revision, location]);
  useEffect(() => {
    runtime.chat.scroll(id, atBottom.current);
    return () => runtime.chat.scroll(id, false);
  }, [id, runtime]);
  const locating = useRef(false);
  useLayoutEffect(() => {
    locating.current = !!location;
  });
  const loading = !room || room.loading;
  useEffect(() => {
    const element = parent.current;
    const content = element?.lastElementChild;
    if (!element || !content) return;
    // Stay on the newest message while rows are measured, images load or the composer resizes.
    const observer = new ResizeObserver(() => {
      if (atBottom.current && !locating.current) element.scrollTop = element.scrollHeight;
    });
    observer.observe(element);
    observer.observe(content);
    return () => observer.disconnect();
  }, [loading]);
  useLayoutEffect(() => {
    if (!location || lastLocation.current === location) return;
    const index = entries.findIndex((item) => item.key === location.messageId);
    if (index < 0) return;
    lastLocation.current = location;
    atBottom.current = false;
    virtual.scrollToIndex(index, { align: 'center' });
  }, [location, entries, virtual]);
  useEffect(() => {
    const last = messages.at(-1)?.seq ?? '0';
    if (!atBottom.current && previousLast.current !== '0') {
      const added = messages.filter((m) => sequence(m.seq, previousLast.current) > 0).length;
      if (added) setUnseen((n) => n + added);
    }
    if (sequence(last, previousLast.current) > 0) previousLast.current = last;
  }, [messages]);
  useEffect(() => {
    const mark = () => {
      const last = room?.through;
      if (
        entry &&
        atBottom.current &&
        !location &&
        document.visibilityState === 'visible' &&
        last &&
        sequence(last, readSeq.current) > 0
      ) {
        readSeq.current = last;
        runtime.chat.markRead(id, last);
      }
    };
    mark();
    document.addEventListener('visibilitychange', mark);
    return () => document.removeEventListener('visibilitychange', mark);
  }, [id, messages, room?.through, runtime, location, entry]);
  useEffect(() => {
    const frame = requestAnimationFrame(review);
    return () => cancelAnimationFrame(frame);
  }, [review, ids]);
  const jump = (target: Promise<boolean>) => {
    atBottom.current = false;
    void target.catch(() => {});
  };
  if (!room || room.loading) return <p role="status">{t('app.loading')}</p>;
  return (
    <div className="timeline-wrap">
      <Failure
        error={room.error}
        retry={() => {
          void runtime.chat.activate(id);
        }}
      />
      {/* eslint-disable-next-line jsx-a11y/no-static-element-interactions -- tracks the reader scrolling and does not act as a control */}
      <div
        className="timeline"
        ref={parent}
        onWheel={() => (userInput.current = performance.now())}
        onTouchMove={() => (userInput.current = performance.now())}
        onPointerDown={() => (userInput.current = performance.now())}
        onKeyDown={() => (userInput.current = performance.now())}
        onScroll={() => {
          const e = parent.current!;
          const near = e.scrollHeight - e.scrollTop - e.clientHeight < 60;
          const byReader = performance.now() - userInput.current < 1000;
          if (near) {
            atBottom.current = true;
            // The reader scrolled down from a located message to the newest one: back to normal.
            if (location && byReader) runtime.chat.latest();
          } else if (byReader) atBottom.current = false;
          else if (atBottom.current && !location) {
            // Rows shrinking after measurement or the composer resizing clamp the position;
            // that is not the reader leaving the newest message, so stay on it.
            e.scrollTop = e.scrollHeight;
            return;
          }
          runtime.chat.scroll(id, atBottom.current);
          if (atBottom.current && !location && entry) {
            setUnseen(0);
            const last = room?.through;
            if (last && last !== readSeq.current) {
              readSeq.current = last;
              runtime.chat.markRead(id, last);
            }
          }
          review();
          if (e.scrollTop < 30 && room.hasOlder && !loadingOlder) {
            setLoadingOlder(true);
            anchor.current = { height: e.scrollHeight, top: e.scrollTop };
            void runtime.chat.older(id).finally(() => setLoadingOlder(false));
          }
        }}
      >
        {(room.expiredBefore || (group && BigInt(room.visibleFrom || '0') > 1n)) && (
          <p className={styles.historyBoundary}>
            {t(
              room.expiredBefore ? 'Older messages have expired' : 'History begins when you joined',
            )}
          </p>
        )}
        {room.hasOlder && (
          <button
            disabled={loadingOlder}
            onClick={() => {
              const e = parent.current!;
              anchor.current = { height: e.scrollHeight, top: e.scrollTop };
              setLoadingOlder(true);
              void runtime.chat.older(id).finally(() => setLoadingOlder(false));
            }}
          >
            {t('Load earlier messages')}
          </button>
        )}
        <div className="timeline-content">
          <div style={{ height: virtual.getTotalSize(), position: 'relative' }}>
            {items.map((item) => {
              const positioned = entries[item.index];
              return (
                <div
                  key={item.key}
                  data-index={item.index}
                  className={
                    positioned.message && location?.messageId === positioned.message.id
                      ? 'located-message'
                      : undefined
                  }
                  ref={virtual.measureElement}
                  style={{
                    position: 'absolute',
                    top: 0,
                    left: 0,
                    width: '100%',
                    transform: `translateY(${item.start}px)`,
                  }}
                >
                  {positioned.message ? (
                    <TimelineMessage
                      id={id}
                      message={positioned.message}
                      previous={entries[item.index - 1]?.message}
                      members={members}
                    />
                  ) : (
                    positioned.intent && <LocalSend intent={positioned.intent} peerId={peerId} />
                  )}
                </div>
              );
            })}
          </div>
          <LocalSends id={id} peerId={peerId} />
        </div>
        {group && !room.hasOlder && !messages.some((message) => message.kind === 'user') && (
          <div className={styles.groupEmpty}>
            <Icon name="chat" />
            <strong>{t('Your group is ready')}</strong>
            <p>{t('Say hello to everyone')}</p>
          </div>
        )}
      </div>
      <JumpPills
        mentions={pendingMentions.length}
        hasMoreMentions={mentionList.data?.hasMore}
        unread={firstUnread && !unreadSeen ? entry!.unread : null}
        onMention={() => {
          const [next] = pendingMentions;
          setSeen((old) => new Set([...old, next.messageId]));
          jump(runtime.chat.locate(id, next.messageId, next.seq));
        }}
        onUnread={() => {
          setUnreadSeen(true);
          jump(runtime.chat.locateSeq(id, firstUnread!));
        }}
      />
      {(unseen > 0 || location) && (
        <button
          className="new-messages"
          onClick={() => {
            atBottom.current = true;
            runtime.chat.latest();
            runtime.chat.scroll(id, true);
            parent.current?.scrollTo({ top: parent.current.scrollHeight, behavior: 'smooth' });
            setUnseen(0);
          }}
        >
          <Icon name="arrow-down" />
          {location ? t('Back to latest') : t('New messages', { count: unseen })}
        </button>
      )}
    </div>
  );
}

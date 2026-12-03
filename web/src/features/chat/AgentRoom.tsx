import styles from './AgentRoom.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { errors } from '../../shared/protocol/constants';
import { intervals } from '../../shared/intervals';
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import * as Dialog from '@radix-ui/react-dialog';
import { useInfiniteQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import { useResource } from '../../shared/resource';
import { ApiError, isInaccessible } from '../../shared/api';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
import type { Conversation, Message } from '../../shared/protocol/common';
import type {
  ConversationsMembersData,
  ConversationsMessagesData,
} from '../../shared/protocol/http';
import { SearchMessages } from './SearchMessages';
import { MessageView } from './MessageView';
import { NotificationCard } from './NotificationCard';
import { conversationName, sequence } from './model';
import { useDisplayName } from '../../shared/displayName';

export function AgentRoom({ id, agentId }: { id: string; agentId: string }) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const nameOf = useDisplayName(agentId);
  const generation = runtime.scope.generation;
  // The Agent's perspective gets no realtime events; these answers refresh on a timer.
  const detail = useResource<Conversation>(
    endpoints.conversations.get(id, { asAgent: agentId }),
    true,
    intervals.agentView,
  );
  const members = useResource<ConversationsMembersData>(
    endpoints.conversations.members(id, { asAgent: agentId }),
    true,
    intervals.agentView,
  );
  const history = useInfiniteQuery({
    queryKey: [generation, 'agent-history', agentId, id],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) =>
      runtime.api.request<ConversationsMessagesData>(
        endpoints.conversations.messages(id, { asAgent: agentId, beforeSeq: pageParam, limit: 50 }),
        { signal },
      ),
    getNextPageParam: (page) => (page.hasMore ? (page.nextCursor ?? undefined) : undefined),
    refetchInterval: intervals.agentView,
  });
  const scroll = useRef<HTMLDivElement>(null);
  const atBottom = useRef(true);
  const anchor = useRef<{ height: number; top: number } | undefined>(undefined);
  const mounted = useRef(true);
  const request = useRef(0);
  const [located, setLocated] = useState<{
    messageId: string;
    seq: string;
    page: ConversationsMessagesData;
  }>();
  const locatedPage = useResource<ConversationsMessagesData>(
    located
      ? endpoints.conversations.messages(id, {
          asAgent: agentId,
          beforeSeq: (BigInt(located.seq) + 1n).toString(),
          limit: 30,
        })
      : null,
    false,
    intervals.agentView,
  );
  const [detailsOpen, setDetailsOpen] = useState(false);
  const error = detail.error ?? members.error ?? history.error ?? locatedPage.error;
  const denied = [detail.error, members.error, history.error, locatedPage.error].some((cause) =>
    isInaccessible(cause),
  );
  const roomTitle = !detail.data
    ? t('app.loading')
    : detail.data.kind === 'direct' && detail.data.peer
      ? nameOf(detail.data.peer)
      : conversationName(detail.data, t('chat.system'));
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
    };
  }, []);
  const messages = useMemo(() => {
    if (denied) return [];
    const items = located
      ? (locatedPage.data?.items ?? located.page.items)
      : (history.data?.pages.flatMap((page) => page.items) ?? []);
    return [...new Map(items.map((message) => [message.id, message])).values()].sort((a, b) =>
      sequence(a.seq, b.seq),
    );
  }, [denied, history.data, located, locatedPage.data]);
  useLayoutEffect(() => {
    const element = scroll.current;
    if (!element) return;
    if (anchor.current) {
      element.scrollTop = anchor.current.top + element.scrollHeight - anchor.current.height;
      anchor.current = undefined;
    } else if (located)
      element.querySelector('.located-message')?.scrollIntoView({ block: 'center' });
    else if (atBottom.current) element.scrollTop = element.scrollHeight;
  }, [messages, located]);
  const locate = async (message: Message) => {
    const revision = ++request.current;
    const page = await runtime.api.request<ConversationsMessagesData>(
      endpoints.conversations.messages(id, {
        asAgent: agentId,
        beforeSeq: (BigInt(message.seq) + 1n).toString(),
        limit: 30,
      }),
    );
    if (!mounted.current || revision !== request.current || !runtime.scope.current(generation))
      return false;
    if (!page.items.some((value) => value.id === message.id && value.status === 'normal'))
      throw new ApiError(200, errors.NOT_FOUND);
    atBottom.current = false;
    setLocated({ messageId: message.id, seq: message.seq, page });
    setDetailsOpen(false);
    return true;
  };
  return (
    <section className={cx('room', styles.agentViewRoom)}>
      <header className="room-header">
        <Link className="mobile-back-inline" to={`/chat?asAgent=${encodeURIComponent(agentId)}`}>
          ←
        </Link>
        <div className="room-title">
          <h2>{roomTitle}</h2>
          <small>{t('Agent view')}</small>
        </div>
        <button
          className="room-details-trigger"
          aria-label={t('Refresh')}
          data-tooltip={t('Refresh')}
          disabled={detail.isFetching || members.isFetching || history.isFetching}
          onClick={() => {
            void detail.refetch();
            void members.refetch();
            void history.refetch();
          }}
        >
          ⟳
        </button>
      </header>
      <div className="agent-view-banner">
        {t('You are viewing this conversation as your Agent. It is read-only.')}
      </div>
      <Failure error={error} />
      {detail.data && detail.data.kind !== 'system' && !denied && (
        <Dialog.Root open={detailsOpen} onOpenChange={setDetailsOpen}>
          <Dialog.Trigger asChild>
            <button className="room-details-trigger" aria-label={t('Conversation details')}>
              ⋯
            </button>
          </Dialog.Trigger>
          <Dialog.Portal>
            <Dialog.Overlay className="dialog-overlay" />
            <Dialog.Content className={cx('dialog-content', styles.roomDetailsDrawer)}>
              <header>
                <Dialog.Title>{t('Conversation details')}</Dialog.Title>
                <Dialog.Close aria-label={t('Close')}>×</Dialog.Close>
              </header>
              <Dialog.Description>{roomTitle}</Dialog.Description>
              <SearchMessages
                id={id}
                name={roomTitle}
                members={members.data?.items.map((member) => member.user) ?? []}
                asAgent={agentId}
                locate={locate}
              />
            </Dialog.Content>
          </Dialog.Portal>
        </Dialog.Root>
      )}
      <div className="timeline-wrap">
        <div
          className="timeline"
          ref={scroll}
          onScroll={(event) => {
            const element = event.currentTarget;
            atBottom.current = element.scrollHeight - element.scrollTop - element.clientHeight < 60;
          }}
        >
          {history.isPending && <p role="status">{t('app.loading')}</p>}
          {!located && history.hasNextPage && !denied && (
            <button
              disabled={history.isFetchingNextPage}
              onClick={() => {
                if (scroll.current)
                  anchor.current = {
                    height: scroll.current.scrollHeight,
                    top: scroll.current.scrollTop,
                  };
                void history.fetchNextPage().finally(() => {
                  if (history.isError) anchor.current = undefined;
                });
              }}
            >
              {t('Load earlier messages')}
            </button>
          )}
          {messages.map((message) => (
            <div
              key={message.id}
              className={located?.messageId === message.id ? 'located-message' : undefined}
            >
              {detail.data?.kind === 'system' && message.kind === 'system' ? (
                <NotificationCard message={message} asAgent={agentId} />
              ) : (
                <MessageView
                  message={message}
                  members={members.data?.items.map((member) => member.user) ?? []}
                  asAgent={agentId}
                  startedAt={
                    message.turn
                      ? messages.find((m) => m.id === message.turn?.triggerMessageId)?.sentAt
                      : undefined
                  }
                  locate={(messageId, seq) => locate({ ...message, id: messageId, seq })}
                />
              )}
            </div>
          ))}
        </div>
        {located && (
          <button
            className="new-messages"
            onClick={() => {
              ++request.current;
              atBottom.current = true;
              setLocated(undefined);
              void history.refetch();
            }}
          >
            <Icon name="arrow-down" />
            {t('Back to latest')}
          </button>
        )}
      </div>
    </section>
  );
}

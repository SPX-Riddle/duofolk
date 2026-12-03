import styles from './SearchMessages.module.css';
import { AiTag } from '../../shared/ui/AiTag';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import * as Dialog from '@radix-ui/react-dialog';
import { useInfiniteQuery } from '@tanstack/react-query';
import { useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import type { Message, Profile } from '../../shared/protocol/common';
import type { MessagesSearchData } from '../../shared/protocol/http';
import { formatTime } from '../../shared/time';
import { Failure } from '../../shared/ui/Feedback';
import { userContent } from './model';
import { Icon } from '../../shared/ui/Icon';
import { useDisplayName } from '../../shared/displayName';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';

function Highlight({ text, term }: { text: string; term: string }) {
  if (!term) return text;
  const parts = [];
  const folded = text.toLocaleLowerCase(),
    needle = term.toLocaleLowerCase();
  let cursor = 0,
    index = folded.indexOf(needle);
  while (index >= 0) {
    parts.push(
      text.slice(cursor, index),
      <mark key={index}>{text.slice(index, index + term.length)}</mark>,
    );
    cursor = index + term.length;
    index = folded.indexOf(needle, cursor);
  }
  parts.push(text.slice(cursor));
  return <>{parts}</>;
}
export function SearchMessages({
  id,
  name,
  members,
  asAgent,
  locate,
  trigger,
}: {
  id: string;
  name: string;
  members: Profile[];
  asAgent?: string;
  locate: (message: Message) => Promise<boolean>;
  trigger?: ReactNode;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName(asAgent);
  const runtime = useRuntime();
  const generation = useStore(runtime.scope.store, (state) => state.generation);
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const [open, setOpen] = useState(false);
  const [input, setInput] = useState('');
  const [term, setTerm] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const scroll = useRef(0);
  const list = useInfiniteQuery({
    queryKey: [generation, 'message-search', asAgent ?? 'owner', id, term],
    initialPageParam: undefined as string | undefined,
    enabled: open && !!term,
    queryFn: ({ pageParam, signal }) =>
      runtime.api.request<MessagesSearchData>(
        endpoints.searchMessages({
          q: term,
          conversationId: id,
          asAgent,
          cursor: pageParam,
          limit: 20,
        }),
        { signal },
      ),
    getNextPageParam: (page) => page.nextCursor ?? undefined,
    refetchOnMount: 'always',
  });
  const results = list.isError
    ? []
    : [
        ...new Map(
          (list.data?.pages.flatMap((page) => page.items) ?? []).map((message) => [
            message.id,
            message,
          ]),
        ).values(),
      ];
  const jump = async (message: Message) => {
    if (busy) return;
    setBusy(true);
    setError(undefined);
    try {
      if (await locate(message)) setOpen(false);
    } catch (cause) {
      setError(cause);
      void list.refetch();
    } finally {
      setBusy(false);
    }
  };
  return (
    <Dialog.Root open={open} onOpenChange={setOpen}>
      <Dialog.Trigger asChild>
        {trigger ?? <button className="history-search-trigger">{t('Search messages')}</button>}
      </Dialog.Trigger>
      <Dialog.Portal>
        <Dialog.Overlay className="dialog-overlay" />
        <Dialog.Content className={cx('dialog-content', styles.historyDialog)}>
          <header>
            <div>
              <Dialog.Title>{t('Find chat history')}</Dialog.Title>
              <Dialog.Description>{t('Search only in', { name })}</Dialog.Description>
            </div>
            <Dialog.Close asChild>
              <button aria-label={t('Close')}>
                <Icon name="close" />
              </button>
            </Dialog.Close>
          </header>
          <form
            onSubmit={(event) => {
              event.preventDefault();
              if (input.trim()) {
                setTerm(input.trim());
                scroll.current = 0;
                setError(undefined);
                if (term === input.trim()) void list.refetch();
              }
            }}
          >
            <div className={styles.historySearchInput}>
              <input
                value={input}
                maxLength={200}
                aria-label={t('Search messages')}
                placeholder={t('Search messages or filenames')}
                onChange={(event) => setInput(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' && event.nativeEvent.isComposing)
                    event.preventDefault();
                }}
              />
              <button
                type="button"
                aria-label={t('Clear search')}
                onClick={() => {
                  setInput('');
                  setTerm('');
                  scroll.current = 0;
                }}
              >
                <Icon name="close" />
              </button>
            </div>
            <button className="primary" disabled={!input.trim()}>
              {t('Search')}
            </button>
          </form>
          <div className={styles.historyResultCount} role="status">
            {t('Loaded results', { count: results.length })}
            <span>{t('Newest first')}</span>
          </div>
          <Failure error={error ?? list.error} />
          <div
            className={styles.historyResults}
            ref={(node) => {
              if (node) node.scrollTop = scroll.current;
            }}
            onScroll={(event) => {
              scroll.current = event.currentTarget.scrollTop;
            }}
          >
            {!term ? (
              <p className="empty-state">{t('Enter a keyword to search this chat')}</p>
            ) : list.isPending ? (
              <p role="status">{t('app.loading')}</p>
            ) : !results.length && !list.isError ? (
              <p className="empty-state">{t('No results')}</p>
            ) : null}
            {results.map((message) => {
              const sender = members.find((member) => member.id === message.sender?.id);
              const content = userContent(message);
              return (
                <button
                  className={styles.historyResult}
                  key={message.id}
                  disabled={busy}
                  onClick={() => void jump(message)}
                >
                  <IdentityAvatar
                    nickname={sender?.nickname ?? '?'}
                    avatarUrl={sender?.avatarUrl}
                    type={sender?.type ?? 'human'}
                  />
                  <span className={styles.historyResultBody}>
                    <span className={styles.historyResultHead}>
                      <strong>{sender ? nameOf(sender) : message.sender?.id}</strong>
                      {sender?.type === 'agent' && <AiTag />}
                      <time>{formatTime(message.sentAt, zone)}</time>
                    </span>
                    <span className={styles.historyExcerpt}>
                      <Highlight text={(content?.text ?? '').slice(0, 500)} term={term} />
                    </span>
                    {content?.attachments.map((file) => (
                      <span className={styles.historyFile} key={file.id}>
                        <Highlight text={file.name} term={term} />
                      </span>
                    ))}
                  </span>
                </button>
              );
            })}
            {list.hasNextPage && (
              <button disabled={list.isFetchingNextPage} onClick={() => void list.fetchNextPage()}>
                {t('chat.loadMore')}
              </button>
            )}
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

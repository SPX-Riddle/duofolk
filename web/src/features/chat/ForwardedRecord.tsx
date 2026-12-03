import styles from './ForwardedRecord.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import * as Dialog from '@radix-ui/react-dialog';
import { useCallback, useState } from 'react';
import { useInfiniteQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import type { Message, UserContent } from '../../shared/protocol/common';
import type { ConversationsRecordData } from '../../shared/protocol/http';
import { useRuntime } from '../../app/context';
import { query } from '../../shared/operations';
import { formatTime } from '../../shared/time';
import { Failure } from '../../shared/ui/Feedback';
import { Markdown } from '../../shared/markdown/Markdown';
import { AttachmentView } from './AttachmentView';
import { Icon } from '../../shared/ui/Icon';

export function ForwardedRecord({
  message,
  record,
  asAgent,
}: {
  message: Message;
  record: NonNullable<UserContent['record']>;
  asAgent?: string;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const [open, setOpen] = useState(false);
  const [container, setContainer] = useState<HTMLElement | null>(null);
  const triggerRef = useCallback(
    (node: HTMLButtonElement | null) => setContainer(node?.closest<HTMLElement>('.room') ?? null),
    [],
  );
  const path = endpoints.conversations.message(message.conversationId, message.id, '/record');
  const entries = useInfiniteQuery({
    queryKey: [runtime.scope.generation, 'record', asAgent, message.id],
    enabled: open,
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) =>
      runtime.api.request<ConversationsRecordData>(
        path + query({ asAgent, cursor: pageParam, limit: 20 }),
        { signal },
      ),
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <Dialog.Root open={open} onOpenChange={setOpen}>
      <Dialog.Trigger asChild>
        <button className="forward-record-card" ref={triggerRef}>
          <strong>{t('Chat record')}</strong>
          {record.preview.map((item, index) => (
            <span key={index}>
              {item.senderName}: {item.text}
            </span>
          ))}
          <small>{t('Record message count', { count: record.count })}</small>
        </button>
      </Dialog.Trigger>
      <Dialog.Portal container={container ?? undefined}>
        <Dialog.Overlay className={cx(styles.recordOverlay, styles.clear)} />
        <Dialog.Content className={styles.recordDialog}>
          <header>
            <div>
              <Dialog.Title>{t('Chat record')}</Dialog.Title>
              <Dialog.Description>
                {t('Record message count', { count: record.count })}
              </Dialog.Description>
            </div>
            <Dialog.Close aria-label={t('Close')}>
              <Icon name="close" />
            </Dialog.Close>
          </header>
          <div className={styles.recordEntries}>
            <Failure error={entries.error} retry={() => void entries.refetch()} />
            {entries.isPending && <p role="status">{t('app.loading')}</p>}
            {!entries.isError &&
              entries.data?.pages
                .flatMap((page) => page.items)
                .map((entry) => (
                  <article key={entry.index}>
                    {entry.available ? (
                      <>
                        <div className="meta">
                          <strong>{entry.senderName}</strong>
                          <time>{entry.sentAt && formatTime(entry.sentAt, zone).slice(0, 16)}</time>
                        </div>
                        <Markdown text={entry.text ?? ''} />
                        {entry.attachments?.map((file) => (
                          <AttachmentView
                            key={file.id}
                            attachment={file}
                            refresh={async () => {
                              const page = await runtime.api.request<ConversationsRecordData>(
                                path + query({ asAgent, cursor: String(entry.index), limit: 1 }),
                              );
                              return page.items[0]?.attachments?.find(
                                (item) => item.id === file.id,
                              );
                            }}
                          />
                        ))}
                      </>
                    ) : (
                      <p>{t('Original message unavailable')}</p>
                    )}
                  </article>
                ))}
            {entries.hasNextPage && (
              <button
                disabled={entries.isFetchingNextPage}
                onClick={() => void entries.fetchNextPage()}
              >
                {t('chat.loadMore')}
              </button>
            )}
          </div>
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

import styles from './MessageView.module.css';
import { AiTag } from '../../shared/ui/AiTag';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import type { Message, Profile } from '../../shared/protocol/common';
import type { ConversationsMessagesData } from '../../shared/protocol/http';
import { useRuntime } from '../../app/context';
import { Markdown } from '../../shared/markdown/Markdown';
import { formatTime, messageTime } from '../../shared/time';
import { Failure } from '../../shared/ui/Feedback';
import { useMessageInteractions } from './useMessageInteractions';
import { MessageToolbar } from './MessageToolbar';
import { ForwardedRecord } from './ForwardedRecord';
import { AttachmentView } from './AttachmentView';
import { PREVIEWABLE_IMAGES } from './files';
import { userContent, systemContent } from './model';
import { ThinkingPanel } from './ThinkingPanel';
import { formatDuration, useElapsed } from './elapsed';
import { useDisplayName } from '../../shared/displayName';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
export function MessageView({
  message,
  members,
  asAgent,
  locate,
  startedAt,
}: {
  message: Message;
  members: Profile[];
  asAgent?: string;
  locate?: (messageId: string, seq: string) => Promise<boolean>;
  /** Send time of the message this Agent reply answers, when it is loaded. */
  startedAt?: string;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const user = useStore(runtime.scope.store, (s) => s.user);
  const zone = useStore(runtime.ui, (s) => s.displayTimeZone);
  const [error, setError] = useState<unknown>();
  const [reacting, setReacting] = useState(false);
  const actions = useMessageInteractions();
  const nameOf = useDisplayName(asAgent === 'search' ? undefined : asAgent);
  const memberName = (id?: string) => {
    const member = members.find((m) => m.id === id);
    return member ? nameOf(member) : id;
  };
  const sender = members.find((m) => m.id === message.sender?.id);
  const agentReply = !!message.turn && sender?.type === 'agent' && message.status === 'normal';
  const elapsed = useElapsed(agentReply ? startedAt : undefined, message.sentAt);
  const own = message.sender?.id === user?.id || sender?.owner?.id === user?.id;
  const avatar =
    sender?.avatarUrl ?? (message.sender?.id === user?.id ? user?.avatarUrl : undefined);
  const content = userContent(message),
    system = systemContent(message);
  // Each picture gets its own row at its own proportions; the other files share rows below them.
  const [images, otherFiles] = useMemo(() => {
    const list = content?.attachments ?? [];
    return [
      list.filter((a) => PREVIEWABLE_IMAGES.includes(a.mimeType)),
      list.filter((a) => !PREVIEWABLE_IMAGES.includes(a.mimeType)),
    ];
  }, [content]);
  const mentioned = content?.mentions.join(',') ?? '';
  const mentionLabels = useMemo(
    () =>
      mentioned
        .split(',')
        .filter(Boolean)
        .flatMap((id) =>
          id === 'all'
            ? [...new Set([`@${t('Everyone')}`, '@所有人', '@Everyone'])]
            : members.filter((member) => member.id === id).map((member) => `@${member.nickname}`),
        ),
    [mentioned, members, t],
  );
  const author =
    (sender && nameOf(sender)) ??
    (message.kind === 'system' ? t('chat.system') : message.sender?.id);
  const mine = message.sender?.id === (asAgent ?? user?.id);
  // Events inside a chat read as a quiet centered line, not as a message from a "system" sender.
  if (system && system.type !== 'friendRequestCreated')
    return (
      <p className={styles.systemTip} data-message-id={message.id} role="note">
        {t(`system.${system.type}`, { ...system.params, defaultValue: t('chat.system') })}
      </p>
    );
  // A recalled message is an event too: it keeps its place in the timeline, with no bubble.
  if (message.status === 'recalled')
    return (
      <p className={styles.systemTip} data-message-id={message.id} role="note">
        {mine ? t('You recalled a message') : t('{{name}} recalled a message', { name: author })}
      </p>
    );
  return (
    <article
      className={cx(
        'message',
        mine ? 'own' : '',
        actions?.selection?.includes(message.id) ? styles.selectedMessage : '',
      )}
      data-message-id={message.id}
      onPointerEnter={() => {
        if (!asAgent && content && !actions?.selection) actions?.activate(message.id);
      }}
      onPointerLeave={(event) => {
        // Keep the toolbar while its menu is open or the keyboard is inside the message.
        if (document.querySelector('.message-popover')) return;
        if (event.currentTarget.contains(document.activeElement)) return;
        if (actions?.active === message.id) actions.activate(undefined);
      }}
      onFocus={() => {
        if (!asAgent && content && !actions?.selection) actions?.activate(message.id);
      }}
    >
      {!asAgent && actions?.selection && content && (
        <input
          type="checkbox"
          className={styles.messageSelection}
          aria-label={`${t('Select message')} ${message.id}`}
          checked={actions.selection.includes(message.id)}
          onChange={() => actions.select(message.id)}
        />
      )}
      <IdentityAvatar nickname={author ?? 'D'} avatarUrl={avatar} type={sender?.type ?? 'human'} />
      <div className="message-content">
        <header className="meta">
          <strong className="author">{author}</strong>
          {sender?.type === 'agent' && <AiTag />}
          <time title={formatTime(message.sentAt, zone)}>{messageTime(message.sentAt, zone)}</time>
          {!asAgent && content && !actions?.selection && (
            <button
              type="button"
              className={styles.messageToolsToggle}
              aria-label={t('Message actions')}
              onClick={() => actions?.activate(message.id)}
            >
              ⋯
            </button>
          )}
        </header>
        <div className={cx('bubble', agentReply && 'agent-reply')}>
          {agentReply && message.turn && (
            <ThinkingPanel
              thinking={!!message.turn.hasThinking}
              elapsed={elapsed === undefined ? undefined : formatDuration(elapsed, t)}
              source={{
                conversationId: message.conversationId,
                turnId: message.turn.id,
                asAgent,
              }}
            />
          )}
          {content ? (
            <>
              {(message.quotes ?? (message.quote ? [message.quote] : [])).map((quote) => (
                <button
                  key={quote.messageId}
                  className={styles.inlineQuote}
                  disabled={!quote.available || (!!asAgent && !locate)}
                  onClick={() => {
                    if (quote.available && quote.seq)
                      void (
                        locate
                          ? locate(quote.messageId, quote.seq)
                          : runtime.chat.locate(message.conversationId, quote.messageId, quote.seq)
                      ).catch(setError);
                  }}
                >
                  {quote.available ? (
                    <>
                      <b>{memberName(quote.senderId)}</b>
                      <span>{quote.text || t('Attachments')}</span>
                    </>
                  ) : (
                    t('Original message unavailable')
                  )}
                </button>
              ))}
              <Markdown text={content.text} mentions={mentionLabels} />
              {content.record && (
                <ForwardedRecord message={message} record={content.record} asAgent={asAgent} />
              )}
              {images.length > 0 && (
                <div className={cx(styles.attachments, styles.imageAttachments)}>
                  {images.map((a) => (
                    <AttachmentView
                      key={a.id}
                      attachment={a}
                      refresh={async () => {
                        const data = await runtime.api.request<ConversationsMessagesData>(
                          endpoints.conversations.messages(message.conversationId, {
                            beforeSeq: (BigInt(message.seq) + 1n).toString(),
                            limit: 1,
                            asAgent: asAgent === 'search' ? undefined : asAgent,
                          }),
                          { active: true },
                        );
                        const current = data.items.find((m) => m.id === message.id);
                        return current
                          ? userContent(current)?.attachments.find((item) => item.id === a.id)
                          : undefined;
                      }}
                    />
                  ))}
                </div>
              )}
              {otherFiles.length > 0 && (
                <div className={styles.attachments}>
                  {otherFiles.map((a) => (
                    <AttachmentView
                      key={a.id}
                      attachment={a}
                      refresh={async () => {
                        const data = await runtime.api.request<ConversationsMessagesData>(
                          endpoints.conversations.messages(message.conversationId, {
                            beforeSeq: (BigInt(message.seq) + 1n).toString(),
                            limit: 1,
                            asAgent: asAgent === 'search' ? undefined : asAgent,
                          }),
                          { active: true },
                        );
                        const current = data.items.find((m) => m.id === message.id);
                        return current
                          ? userContent(current)?.attachments.find((item) => item.id === a.id)
                          : undefined;
                      }}
                    />
                  ))}
                </div>
              )}
            </>
          ) : system ? (
            <p>
              {t(`system.${system.type}`, { ...system.params, defaultValue: t('chat.system') })}
            </p>
          ) : null}
        </div>
        {content && !!message.reactions?.length && (
          <div className={styles.reactionRow}>
            {message.reactions.map((reaction) => (
              <button
                key={reaction.emoji}
                className={cx(styles.reactionChip, reaction.mine ? styles.chosen : '')}
                aria-pressed={reaction.mine}
                aria-label={`${reaction.emoji} ${reaction.count}`}
                title={reaction.userIds.map(memberName).join(', ')}
                disabled={!!asAgent || reacting}
                onClick={() => {
                  setReacting(true);
                  void runtime.api
                    .request(
                      endpoints.conversations.message(
                        message.conversationId,
                        message.id,
                        '/reaction',
                      ),
                      {
                        method: 'PUT',
                        body: { emoji: reaction.emoji, active: !reaction.mine },
                      },
                    )
                    .catch(setError)
                    .finally(() => setReacting(false));
                }}
              >
                {reaction.emoji} <span>{reaction.count}</span>
              </button>
            ))}
          </div>
        )}
        {system?.type === 'friendRequestCreated' &&
          typeof system.params.requestId === 'string' &&
          !asAgent && (
            <div className="actions">
              {(['accept', 'reject'] as const).map((action) => (
                <button
                  key={action}
                  onClick={() => {
                    void runtime.api
                      .request(endpoints.friendRequest(String(system.params.requestId), action), {
                        method: 'POST',
                        body: {},
                      })
                      .then(() => runtime.invalidate(...endpoints.friendRoutes()))
                      .catch(setError);
                  }}
                >
                  {t(action === 'accept' ? 'Accept' : 'Reject')}
                </button>
              ))}
            </div>
          )}
        {!asAgent && content && actions?.active === message.id && (
          <MessageToolbar message={message} canRecall={own} />
        )}
        <Failure error={error} />
      </div>
    </article>
  );
}

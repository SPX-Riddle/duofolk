import styles from './Composer.module.css';
import { cx } from '../../shared/cx';
import { useEffect, useRef, useState } from 'react';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import type { Profile } from '../../shared/protocol/common';
import { Failure } from '../../shared/ui/Feedback';
import { MessageSelection } from './MessageSelection';
import { useMessageInteractions } from './useMessageInteractions';
import { Icon } from '../../shared/ui/Icon';
import { userContent } from './model';
import { mentionIds, mentionRanges, mentionSegments } from '../../shared/markdown/mentions';
import { UploadCard } from './UploadCard';
import { MentionPanel } from './MentionPanel';
import { EmojiTool } from './EmojiTool';
import { MentionTool } from './MentionTool';
import { ComposerResizer } from './ComposerResizer';
import { useComposerSize } from './useComposerSize';
import { useMentions } from './useMentions';
import { useUploads } from './useUploads';
import { useDisplayName } from '../../shared/displayName';

export function Composer({
  id,
  members,
  group,
  name,
}: {
  id: string;
  members: Profile[];
  group: boolean;
  /** Conversation name for the placeholder. */
  name?: string;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName();
  const runtime = useRuntime();
  const actions = useMessageInteractions();
  const text = useStore(runtime.chat.store, (s) => s.drafts[id] ?? '');
  const { connection, limits } = useStore(runtime.ui);
  const [error, setError] = useState<unknown>();
  const { uploads, add, retry, remove, clear } = useUploads(id, setError);
  const sending = useRef(false);
  const quotes = actions?.quotes ?? [];
  const { root, body, input, bounds, resize, reset } = useComposerSize();
  const {
    mentions,
    setMentions,
    filter,
    setFilter,
    mentionRoot,
    mentionOpen,
    setMentionOpen,
    mentionAt,
    setMentionAt,
    mentionActive,
    setMentionActive,
    setMentionEnd,
    closeMention,
    candidates,
    insertMention,
    keepMentionOpen,
    update,
    pendingCaretRef,
  } = useMentions({ conversationId: id, text, members, input });
  useEffect(() => {
    if (quotes.length) input.current?.focus();
  }, [quotes.length, input]);
  const ready =
    connection.status === 'ready' &&
    (text.trim() || uploads.length > 0) &&
    uploads.every((u) => u.id) &&
    Array.from(text).length <= limits.maxTextCodePoints;
  const send = () => {
    if (!ready || sending.current) return;
    sending.current = true;
    try {
      runtime.chat.send(id, {
        format: 'markdown',
        text,
        mentions: mentionIds(text, mentions),
        attachmentIds: uploads.map((u) => u.id!),
        ...(quotes.length === 1
          ? { quoteMessageId: quotes[0].id }
          : quotes.length > 1
            ? { quoteMessageIds: quotes.map((quote) => quote.id) }
            : {}),
      });
      actions?.unquote();
      clear();
      setMentions([]);
      setError(undefined);
    } catch (cause) {
      setError(cause);
    } finally {
      queueMicrotask(() => {
        sending.current = false;
      });
    }
  };
  // While messages are being selected, the batch bar takes the composer's place; drafts stay.
  if (actions?.selection) return <MessageSelection id={id} />;
  return (
    <div
      ref={root}
      className="composer"
      onDragOver={(e) => e.preventDefault()}
      onDrop={(e) => {
        e.preventDefault();
        void add([...e.dataTransfer.files]);
      }}
    >
      {bounds.resizable && (
        <ComposerResizer bounds={bounds} box={root} onResize={resize} onReset={reset} />
      )}
      <Failure error={error} />
      <div className={styles.composerTools}>
        <EmojiTool
          onPick={(emoji) => {
            const start = input.current?.selectionStart ?? text.length;
            const end = input.current?.selectionEnd ?? start;
            update(text.slice(0, start) + emoji + text.slice(end));
            pendingCaretRef.current = start + emoji.length;
            input.current?.focus();
          }}
        />
        {group && (
          <MentionTool
            rootRef={mentionRoot}
            open={mentionOpen}
            onToggle={() => (mentionOpen ? closeMention() : setMentionOpen(true))}
          >
            <MentionPanel
              searchable={mentionAt === null}
              filter={filter}
              candidates={candidates}
              active={mentionActive}
              onFilter={(value) => {
                setFilter(value);
                setMentionActive(0);
              }}
              onActive={setMentionActive}
              onInsert={insertMention}
            />
          </MentionTool>
        )}
        <label className={cx(styles.fileButton, 'composer-icon')} data-tooltip={t('Attach files')}>
          <Icon name="paperclip" />
          <input
            type="file"
            multiple
            aria-label={t('Attach files')}
            onChange={(e) => {
              void add([...(e.target.files ?? [])]);
              e.target.value = '';
            }}
          />
        </label>
      </div>
      <div className={styles.composerMain}>
        <div className={styles.composerBody} ref={body}>
          {quotes.length > 0 && (
            <ul className={styles.composerQuotes} aria-label={t('Quoted messages')}>
              {quotes.map((quote) => (
                <li key={quote.id} className={styles.composerQuote}>
                  <div>
                    <b>
                      {members
                        .filter((member) => member.id === quote.sender?.id)
                        .map(nameOf)
                        .at(0) ?? quote.sender?.id}
                    </b>
                    <span>{userContent(quote)?.text.slice(0, 240) || t('Attachments')}</span>
                  </div>
                  <button
                    type="button"
                    aria-label={t('Cancel reply')}
                    onClick={() => actions?.unquote(quote.id)}
                  >
                    <Icon name="close" />
                  </button>
                </li>
              ))}
            </ul>
          )}
          {uploads.length > 0 && (
            <ul className={styles.uploadCards} aria-label={t('Attachments')}>
              {uploads.map((u) => (
                <UploadCard
                  key={u.key}
                  upload={u}
                  onRetry={() => retry(u)}
                  onRemove={() => remove(u)}
                />
              ))}
            </ul>
          )}
          <div className={styles.composerField}>
            {/* Mirrors the text underneath the transparent textarea so mentions can be coloured. */}
            <div className={styles.composerMirror} aria-hidden="true">
              {mentionSegments(
                text,
                mentions.map((mention) => mention.label),
              ).map((segment, index) =>
                segment.mention ? (
                  <span key={index} className="mention">
                    {segment.text}
                  </span>
                ) : (
                  segment.text
                ),
              )}
              {'\u200b'}
            </div>
            <textarea
              ref={input}
              aria-label={t('Message')}
              value={text}
              placeholder={
                quotes.length || uploads.length
                  ? undefined
                  : name
                    ? t('Message {{name}}', { name })
                    : t('Write a message')
              }
              onChange={(e) => {
                const value = e.target.value,
                  caret = e.target.selectionStart;
                update(value);
                if (group && value.length === text.length + 1 && value[caret - 1] === '@') {
                  setMentionAt(caret - 1);
                  setMentionEnd(caret);
                  setMentionActive(0);
                  setMentionOpen(true);
                } else keepMentionOpen(value, caret);
              }}
              onSelect={(e) => keepMentionOpen(text, e.currentTarget.selectionStart)}
              onPaste={(e) => {
                const files = [...e.clipboardData.files];
                if (files.length) {
                  e.preventDefault();
                  void add(files);
                }
              }}
              onKeyDown={(e) => {
                const field = e.currentTarget;
                if (mentionOpen && mentionAt !== null && !e.nativeEvent.isComposing) {
                  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
                    e.preventDefault();
                    const step = e.key === 'ArrowDown' ? 1 : -1;
                    setMentionActive((value) =>
                      candidates.length
                        ? (value + step + candidates.length) % candidates.length
                        : 0,
                    );
                    return;
                  }
                  if ((e.key === 'Enter' || e.key === 'Tab') && candidates.length) {
                    e.preventDefault();
                    insertMention(candidates[Math.min(mentionActive, candidates.length - 1)]);
                    return;
                  }
                  if (e.key === 'Escape') {
                    e.preventDefault();
                    e.stopPropagation();
                    closeMention();
                    return;
                  }
                }
                if (
                  (e.key === 'Backspace' || e.key === 'Delete') &&
                  field.selectionStart === field.selectionEnd
                ) {
                  // A mention is one unit: deleting next to it removes the whole "@name".
                  const caret = field.selectionStart;
                  const range = mentionRanges(text, mentions).find((r) =>
                    e.key === 'Backspace'
                      ? r.end === caret || (r.end + 1 === caret && text[r.end] === ' ')
                      : r.start === caret,
                  );
                  if (range) {
                    e.preventDefault();
                    const from = range.start;
                    const to =
                      e.key === 'Backspace' ? caret : range.end + (text[range.end] === ' ' ? 1 : 0);
                    update(text.slice(0, from) + text.slice(to));
                    pendingCaretRef.current = from;
                    return;
                  }
                }
                if (
                  e.key === 'Enter' &&
                  !e.shiftKey &&
                  !e.nativeEvent.isComposing &&
                  !window.matchMedia('(max-width: 767px)').matches
                ) {
                  e.preventDefault();
                  send();
                }
              }}
            />
          </div>
        </div>
        <div className={styles.composeBottom}>
          {Array.from(text).length > limits.maxTextCodePoints * 0.9 && (
            <span className={Array.from(text).length > limits.maxTextCodePoints ? 'error' : ''}>
              {Array.from(text).length}/{limits.maxTextCodePoints}
            </span>
          )}
          <button className="primary" disabled={!ready} onClick={send}>
            <Icon name="send" />
            {t('Send')}
          </button>
        </div>
      </div>
    </div>
  );
}

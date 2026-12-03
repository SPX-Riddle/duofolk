import styles from './TimelineMessage.module.css';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import type { Message, Profile } from '../../shared/protocol/common';
import { dayLabel, formatTime } from '../../shared/time';
import { MessageView } from './MessageView';
import { TurnCards } from './TurnCards';

/** One message in the timeline, with the day divider above it. */
export function TimelineMessage({
  id,
  message,
  previous,
  members,
}: {
  id: string;
  message: Message;
  previous?: Message;
  members: Profile[];
}) {
  const { t, i18n } = useTranslation();
  const runtime = useRuntime();
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const triggerSentAt = useStore(runtime.chat.store, (state) =>
    message.turn ? state.rooms[id]?.messages[message.turn.triggerMessageId]?.sentAt : undefined,
  );
  return (
    <>
      {(!previous ||
        formatTime(message.sentAt, zone).slice(0, 10) !==
          formatTime(previous.sentAt, zone).slice(0, 10)) && (
        <p className={styles.chatDateDivider}>
          <time>{dayLabel(message.sentAt, zone, t, i18n.language)}</time>
        </p>
      )}
      <MessageView message={message} members={members} startedAt={triggerSentAt} />
      <TurnCards id={id} triggerId={message.id} members={members} />
    </>
  );
}

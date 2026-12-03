import styles from './TurnCards.module.css';
import { cx } from '../../shared/cx';
import { AiTag } from '../../shared/ui/AiTag';
import { endpoints } from '../../shared/endpoints';
import { intervals } from '../../shared/intervals';
import { useStore } from 'zustand';
import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import type { PresenceQueryData } from '../../shared/protocol/http';
import type { Profile, Turn } from '../../shared/protocol/common';
import { terminal, userContent, type ConversationState } from './model';
import { ThinkingPanel } from './ThinkingPanel';
import { Markdown } from '../../shared/markdown/Markdown';
import { useDisplayName } from '../../shared/displayName';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { formatDuration, useElapsed } from './elapsed';

const utcNow = () => new Date().toISOString().slice(0, 19).replace('T', ' ');

/**
 * One Agent's turn on a message before its reply is published: always a reply bubble, with the
 * live state, elapsed time, and Stop control in its header bar, the live thinking and reply
 * inside, and how it ended (stopped, failed, not delivered) as the bubble's last line.
 */
function TurnCard({
  id,
  turn,
  room,
  agent,
  sender,
  ready,
  offline,
}: {
  id: string;
  turn: Turn;
  room: ConversationState;
  agent?: Profile;
  sender: boolean;
  ready: boolean;
  offline: boolean;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName();
  const runtime = useRuntime();
  const trigger = room.messages[turn.triggerMessageId];
  const stream = room.streams[turn.turnId];
  const running = !terminal(turn);
  // A turn that ends while shown keeps its final time; one already over when loaded has none.
  const [endedAt, setEndedAt] = useState<string>();
  const [wasRunning, setWasRunning] = useState(running);
  if (wasRunning !== running) {
    setWasRunning(running);
    if (!running) setEndedAt(utcNow());
  }
  const elapsed = useElapsed(trigger?.sentAt, endedAt, running);
  // The server streams the reply and the thinking to every tab of the trigger sender.
  const thinking = sender ? stream?.thinking?.text : undefined;
  const reply = sender ? stream?.reply?.text : undefined;
  const outcome =
    turn.state === 'replied' || turn.state === 'noReply'
      ? 'done'
      : turn.state === 'cancelled'
        ? 'stopped'
        : 'failed';
  const stopAction =
    running && sender ? (
      <button
        type="button"
        className={styles.turnStop}
        disabled={!ready}
        onClick={() => runtime.chat.cancel(id, turn.turnId)}
      >
        <span className={styles.turnStopIcon} aria-hidden="true" />
        {t('Stop')}
      </button>
    ) : undefined;
  return (
    <section className="turn-card message stream-message" data-turn={turn.turnId}>
      <IdentityAvatar
        type="agent"
        nickname={agent?.nickname ?? turn.agentId}
        avatarUrl={agent?.avatarUrl}
      />
      <div className="message-content">
        <header className="meta">
          <strong className="author">{agent ? nameOf(agent) : turn.agentId}</strong>
          <AiTag />
        </header>
        <div className="bubble agent-reply">
          <ThinkingPanel
            text={thinking}
            thinking={thinking !== undefined}
            live={running}
            liveLabel={t(`turn.${turn.state}`)}
            replying={!!reply}
            outcome={outcome}
            elapsed={elapsed === undefined ? undefined : formatDuration(elapsed, t)}
            action={stopAction}
          />
          {reply ? (
            <Markdown text={reply} />
          ) : (
            running &&
            thinking === undefined && (
              <span className={styles.typing} aria-hidden="true">
                <i />
                <i />
                <i />
              </span>
            )
          )}
          {(stream?.reply?.gap || stream?.thinking?.gap) && (
            <p className={styles.turnNote}>
              {t('Some streaming text is missing; the final result will correct it.')}
            </p>
          )}
          {!running && turn.state !== 'replied' && (
            <p className={cx(styles.turnOutcome, styles[outcome])} data-state={turn.state}>
              {t(`turnOutcome.${turn.state}`)}
              {turn.error && <span>{t(`errors.${turn.error.code}`)}</span>}
            </p>
          )}
          {turn.state === 'replied' && (
            <p className={styles.turnNote}>{t('Synchronizing reply')}</p>
          )}
        </div>
        {running && offline && (
          <p className={styles.turnNote}>
            {t(
              turn.state === 'processing'
                ? 'Agent is offline; the task may still be running'
                : 'Agent is offline; this message waits up to 10 minutes',
            )}
          </p>
        )}
        {sender && turn.state === 'undelivered' && (
          <button
            className={styles.turnRetry}
            onClick={() => {
              const content = userContent(trigger);
              if (content) runtime.chat.draft(id, content.text);
            }}
          >
            {t('Put back in composer (reselect attachments)')}
          </button>
        )}
      </div>
    </section>
  );
}
export function TurnCards({
  id,
  triggerId,
  members,
}: {
  id: string;
  triggerId: string;
  members: Profile[];
}) {
  const runtime = useRuntime();
  const state = useStore(runtime.chat.store, (s) => s.rooms[id]);
  const user = useStore(runtime.scope.store, (s) => s.user);
  const ready = useStore(runtime.ui, (s) => s.connection.status === 'ready');
  const sender = state?.messages[triggerId]?.sender?.id === user?.id;
  const turns = Object.values(state?.turns ?? {})
    .filter((turn) => turn.triggerMessageId === triggerId)
    .sort((a, b) => a.agentId.localeCompare(b.agentId));
  // Connection state comes from presence; turns themselves do not record it.
  const waiting = [
    ...new Set(turns.filter((turn) => !terminal(turn)).map((turn) => turn.agentId)),
  ].sort();
  const presence = useQuery({
    queryKey: [runtime.scope.generation, 'presence', 'turns', waiting],
    enabled: ready && waiting.length > 0,
    queryFn: () =>
      runtime.api.request<PresenceQueryData>(endpoints.presenceQuery, {
        method: 'POST',
        body: { userIds: waiting },
      }),
    refetchInterval: intervals.slowPoll,
  });
  const offline = (agentId: string) =>
    ready && presence.data?.items.find((item) => item.userId === agentId)?.online === false;
  // A failed turn can publish its error text as the Agent's reply message.
  const published = (turn: (typeof turns)[number]) =>
    Object.values(state.messages).some((m) => m.turn?.id === turn.turnId);
  return (
    <div className="turns">
      {turns
        .filter((turn) => !published(turn))
        .map((turn) => (
          <TurnCard
            key={turn.turnId}
            id={id}
            turn={turn}
            room={state!}
            agent={members.find((m) => m.id === turn.agentId)}
            sender={sender}
            ready={ready}
            offline={offline(turn.agentId)}
          />
        ))}
    </div>
  );
}

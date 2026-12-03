import styles from './NotificationCard.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import type { Message, Profile } from '../../shared/protocol/common';
import { useRuntime } from '../../app/context';
import { useResource } from '../../shared/resource';
import { formatTime, messageTime } from '../../shared/time';
import { Icon } from '../../shared/ui/Icon';
import { systemContent } from './model';
import { ICONS } from './notificationIcons';
import { RequestNotice } from './RequestNotice';
import { PersonLine } from './PersonLine';
import { useDisplayName } from '../../shared/displayName';

export function NotificationCard({ message, asAgent }: { message: Message; asAgent?: string }) {
  const { t } = useTranslation();
  const nameOf = useDisplayName(asAgent);
  const runtime = useRuntime();
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const content = systemContent(message);
  const agentId = typeof content?.params.agentId === 'string' ? content.params.agentId : undefined;
  const agent = useResource<Profile>(agentId ? endpoints.users.get(agentId) : null);
  if (!content) return null;
  const requestId =
    typeof content.params.requestId === 'string' ? content.params.requestId : undefined;
  const tone = ['agentWarning', 'adminWarning'].includes(content.type)
    ? styles.warning
    : content.type === 'agentBanned'
      ? styles.restricted
      : '';
  return (
    <article className={cx(styles.noticeCard, tone)} data-notification={message.id}>
      <header className={styles.noticeHead}>
        <span className={styles.noticeIcon} aria-hidden="true">
          <Icon name={ICONS[content.type] ?? 'bell'} />
        </span>
        <h2>{t(`notification.${content.type}`, { defaultValue: t('chat.system') })}</h2>
        <time title={formatTime(message.sentAt, zone)}>{messageTime(message.sentAt, zone)}</time>
      </header>
      <div className={styles.noticeBody}>
        {requestId && ['friendRequestCreated', 'friendRequestAccepted'].includes(content.type) ? (
          <RequestNotice
            requestId={requestId}
            asAgent={asAgent}
            accepted={content.type === 'friendRequestAccepted'}
          />
        ) : (
          <>
            <p className="notice-copy">
              {t(`system.${content.type}`, {
                ...content.params,
                name: agent.data ? nameOf(agent.data) : '',
                defaultValue: t('chat.system'),
              })}
            </p>
            {agentId && agent.data && <PersonLine profile={agent.data} asAgent={asAgent} />}
            {agentId && (
              <div className="notice-actions">
                <Link className={cx('notice-link', 'push')} to="/agents">
                  {t('View Agent')}
                  <Icon name="chevron-right" />
                </Link>
              </div>
            )}
          </>
        )}
      </div>
    </article>
  );
}

import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { query } from '../../shared/operations';
import type { ConversationsListData } from '../../shared/protocol/http';
import { Icon } from '../../shared/ui/Icon';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';

/** Profile of a group in the contacts directory, with a button to open its chat. */
export function GroupDetail({
  group,
  agentId,
}: {
  group: ConversationsListData['items'][number];
  agentId?: string;
}) {
  const { t } = useTranslation();
  const navigate = useNavigate();
  return (
    <div className="cbook-profile">
      <header className="cbook-profile-head">
        <IdentityAvatar kind="group" nickname={group.name ?? t('Group')} />
        <div>
          <h1>{group.name ?? t('Group')}</h1>
          <p>{t('{{count}} members', { count: group.memberCount ?? 0 })}</p>
        </div>
      </header>
      <div className="cbook-data-row">
        <span>{t('Group name')}</span>
        <p>{group.name ?? t('Group')}</p>
      </div>
      <div className="cbook-data-row">
        <span>{t('Members')}</span>
        <p>{group.memberCount ?? 0}</p>
      </div>
      <div className="cbook-actions">
        <button
          className="primary"
          onClick={() => void navigate(`/chat/${group.id}${query({ asAgent: agentId })}`)}
        >
          <Icon name="chat" />
          {t('Enter group chat')}
        </button>
      </div>
    </div>
  );
}

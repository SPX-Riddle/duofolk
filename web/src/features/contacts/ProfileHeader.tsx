import { useTranslation } from 'react-i18next';
import { AiTag } from '../../shared/ui/AiTag';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { Identity } from './identity';

/** Header shared by contact profiles and friend-request details. */
export function ProfileHeader({ person, title }: { person: Identity; title: string }) {
  const { t } = useTranslation();
  return (
    <header className="cbook-profile-head">
      <IdentityAvatar nickname={person.nickname} avatarUrl={person.avatarUrl} type={person.type} />
      <div>
        <h1>
          <span>{title}</span>
          {person.type === 'agent' && <AiTag />}
        </h1>
        <p>{`${t('Nickname')}：${person.nickname}`}</p>
        <p>{`${t('User ID')}：${person.id}`}</p>
      </div>
    </header>
  );
}

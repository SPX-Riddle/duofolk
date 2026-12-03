import styles from './PersonLine.module.css';
import { AiTag } from '../../shared/ui/AiTag';
import { useTranslation } from 'react-i18next';
import type { Profile } from '../../shared/protocol/common';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { useDisplayName } from '../../shared/displayName';

export function PersonLine({ profile, asAgent }: { profile?: Profile; asAgent?: string }) {
  const { t } = useTranslation();
  const nameOf = useDisplayName(asAgent);
  if (!profile) return null;
  return (
    <div className={styles.noticePerson}>
      <IdentityAvatar
        nickname={profile.nickname}
        avatarUrl={profile.avatarUrl}
        type={profile.type}
      />
      <div>
        <strong>
          {nameOf(profile)}
          {profile.type === 'agent' && <AiTag />}
        </strong>
        <small>{`${t('User ID')} · ${profile.id}`}</small>
      </div>
    </div>
  );
}

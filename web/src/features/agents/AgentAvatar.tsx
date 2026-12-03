import styles from './AgentAvatar.module.css';
import { useTranslation } from 'react-i18next';
import type { AgentProfile } from './shared';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';

export function AgentAvatar({
  profile,
  preview,
  onSelect,
}: {
  profile: AgentProfile;
  preview?: string;
  onSelect?: () => void;
}) {
  const { t } = useTranslation();
  return (
    <button
      type="button"
      className={styles.agentAvatar}
      onClick={onSelect}
      aria-label={t('Change avatar')}
      disabled={!onSelect}
    >
      <IdentityAvatar
        type="agent"
        nickname={profile.nickname}
        avatarUrl={preview || profile.avatarUrl}
      />
    </button>
  );
}

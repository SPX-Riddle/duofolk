import { useTranslation } from 'react-i18next';
import type { Profile } from '../../../shared/protocol/common';
import type { Presence } from './shared';
import { IdentityAvatar } from '../../../shared/ui/IdentityAvatar';

export function Avatar({ user, presence }: { user: Profile; presence?: Presence }) {
  const { t } = useTranslation();
  return (
    <IdentityAvatar
      nickname={user.nickname}
      avatarUrl={user.avatarUrl}
      type={user.type}
      presence={presence}
      presenceLabel={
        presence
          ? t(
              presence === 'online'
                ? 'Online'
                : presence === 'offline'
                  ? 'Offline'
                  : 'Status unavailable',
            )
          : undefined
      }
    />
  );
}

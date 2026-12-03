import styles from './IdentityAvatar.module.css';
import { cx } from '../cx';
import { fileUrl } from '../operations';
import type { Profile } from '../protocol/common';
import { Icon } from './Icon';

type AvatarKind = Profile['type'] | 'group' | 'system';
type AvatarPresence = 'online' | 'offline' | 'unknown';

export type AvatarData = Pick<Profile, 'nickname' | 'avatarUrl'> & {
  type?: Profile['type'];
  kind?: AvatarKind;
  presence?: AvatarPresence;
  presenceLabel?: string;
};

/** Shows the avatar it is given. It never requests or polls; see 09-performance-redesign §9. */
export function IdentityAvatar({
  nickname,
  avatarUrl,
  type,
  kind,
  presence,
  presenceLabel,
}: AvatarData) {
  const avatarKind = kind ?? type ?? 'human';
  const url = fileUrl(avatarUrl ?? undefined);
  const glyph =
    avatarKind === 'agent'
      ? 'robot'
      : avatarKind === 'group'
        ? 'users'
        : avatarKind === 'system'
          ? 'bell'
          : 'person';
  return (
    <span
      className={cx('avatar', styles.identityAvatar, styles[avatarKind])}
      data-avatar-kind={avatarKind}
      title={nickname}
    >
      {url && avatarKind !== 'system' ? (
        <img src={url} alt="" />
      ) : (
        <span className={styles.glyph} aria-hidden="true">
          <Icon name={glyph} />
        </span>
      )}
      {presence && (
        <span
          className={cx(styles.presence, styles[presence])}
          role="img"
          aria-label={presenceLabel}
        />
      )}
    </span>
  );
}

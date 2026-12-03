import styles from './MemberGrid.module.css';
import { AiTag } from '../../../shared/ui/AiTag';
import { cx } from '../../../shared/cx';
import { useTranslation } from 'react-i18next';
import { Icon } from '../../../shared/ui/Icon';
import type { Member, Presence } from './shared';
import { Avatar } from './Avatar';
import { useDisplayName } from '../../../shared/displayName';

export function MemberGrid({
  members,
  self,
  presence,
  canRemove,
  canInvite,
  onOpen,
  onRemove,
  onInvite,
}: {
  members: Member[];
  self?: string;
  presence: (id: string) => Presence;
  canRemove: boolean;
  canInvite: boolean;
  onOpen: (member: Member) => void;
  onRemove: (member: Member) => void;
  onInvite: () => void;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName();
  return (
    <ul className={styles.detailsMemberGrid}>
      {members.map((member) => {
        const name = nameOf(member.user);
        return (
          <li key={member.user.id} className={styles.detailsMemberTile}>
            <button
              type="button"
              className={styles.detailsMemberOpen}
              aria-label={t('Profile of', { name })}
              onClick={() => onOpen(member)}
            >
              <Avatar user={member.user} presence={presence(member.user.id)} />
              <span className={styles.detailsMemberCaption} title={name}>
                {name}
              </span>
              <span className={styles.detailsTileBadges}>
                {member.role === 'owner' && (
                  <span className={styles.detailsOwnerTag}>{t('Owner')}</span>
                )}
                {member.user.type === 'agent' && <AiTag />}
                {member.user.id === self && <span className={styles.detailsSelf}>{t('Me')}</span>}
              </span>
            </button>
            {canRemove && member.user.id !== self && (
              <button
                type="button"
                className={styles.detailsKick}
                aria-label={t('Remove member', { name })}
                title={t('Remove from group')}
                onClick={() => onRemove(member)}
              >
                <Icon name="user-minus" />
              </button>
            )}
          </li>
        );
      })}
      {canInvite && (
        <li className={cx(styles.detailsMemberTile, styles.detailsInviteTile)}>
          <button type="button" className={styles.detailsMemberOpen} onClick={onInvite}>
            <span className={styles.detailsInviteAvatar}>
              <Icon name="plus" />
            </span>
            <span className={styles.detailsMemberCaption}>{t('Invite')}</span>
            <span className={styles.detailsTileBadges} />
          </button>
        </li>
      )}
    </ul>
  );
}

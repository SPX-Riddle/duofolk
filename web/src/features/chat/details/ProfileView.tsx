import styles from './ProfileView.module.css';
import { AiTag } from '../../../shared/ui/AiTag';
import { cx } from '../../../shared/cx';
import { endpoints } from '../../../shared/endpoints';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../../app/context';
import type { Profile } from '../../../shared/protocol/common';
import { Failure } from '../../../shared/ui/Feedback';
import { Icon } from '../../../shared/ui/Icon';
import { REMARK_LIMIT, length } from './shared';
import type { Friend } from './shared';
import { Avatar } from './Avatar';

export function ProfileView({
  user,
  friend,
  self,
  onChat,
}: {
  user: Profile;
  friend?: Friend;
  self: boolean;
  onChat?: () => void;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const [draft, setDraft] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const tooLong = draft !== undefined && length(draft) > REMARK_LIMIT;
  const save = () => {
    if (draft === undefined || tooLong || busy) return;
    setBusy(true);
    setError(undefined);
    runtime.api
      .request(endpoints.friend(user.id), { method: 'PATCH', body: { remark: draft } })
      .then(() => {
        runtime.chat.rememberRemark(user.id, draft);
        return runtime.invalidate(...endpoints.friendRoutes());
      })
      .then(() => setDraft(undefined), setError)
      .finally(() => setBusy(false));
  };
  return (
    <div className="details-profile">
      <div className={styles.detailsProfileTop}>
        <Avatar user={user} />
        <h3>
          <span>{friend?.remark || user.nickname}</span>
          {user.type === 'agent' && <AiTag />}
        </h3>
      </div>
      <dl className={styles.detailsProfileData}>
        <dt>{t('Nickname')}</dt>
        <dd>{user.nickname}</dd>
        <dt>{t('User ID')}</dt>
        <dd>{user.id}</dd>
        {friend && !self && (
          <>
            <dt>{t('Remark')}</dt>
            <dd>
              {draft === undefined ? (
                <button
                  type="button"
                  className={styles.detailsInline}
                  onClick={() => setDraft(friend.remark ?? '')}
                >
                  {friend.remark || (
                    <span className={styles.detailsPlaceholder}>{t('Add a remark')}</span>
                  )}
                  <Icon name="pencil" />
                </button>
              ) : (
                <div className={styles.detailsRemarkEdit}>
                  <div className="details-name-edit">
                    <input
                      // eslint-disable-next-line jsx-a11y/no-autofocus -- focus follows the action that opened this field
                      autoFocus
                      value={draft}
                      disabled={busy}
                      aria-label={t('Remark')}
                      aria-invalid={tooLong}
                      onChange={(event) => setDraft(event.target.value)}
                      onKeyDown={(event) => {
                        if (event.key === 'Enter' && !event.nativeEvent.isComposing) save();
                        if (event.key === 'Escape') {
                          event.stopPropagation();
                          setDraft(undefined);
                        }
                      }}
                    />
                    <button
                      type="button"
                      className="details-icon save"
                      aria-label={t('Save')}
                      disabled={tooLong || busy}
                      onClick={save}
                    >
                      <Icon name="check" />
                    </button>
                    <button
                      type="button"
                      className="details-icon"
                      aria-label={t('Cancel')}
                      disabled={busy}
                      onClick={() => setDraft(undefined)}
                    >
                      <Icon name="close" />
                    </button>
                  </div>
                  <div className="details-edit-meta">
                    <span />
                    <span className={tooLong ? 'details-edit-error' : ''}>
                      {length(draft)}/{REMARK_LIMIT}
                    </span>
                  </div>
                </div>
              )}
            </dd>
          </>
        )}
        <dt>{t('Bio')}</dt>
        <dd>{user.bio || '—'}</dd>
      </dl>
      <Failure error={error} />
      {onChat && (
        <button
          type="button"
          className={cx('details-primary', styles.detailsWide)}
          onClick={onChat}
        >
          <Icon name="chat" />
          {t('Send message')}
        </button>
      )}
    </div>
  );
}

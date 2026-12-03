import styles from './ContactProfile.module.css';
import { endpoints } from '../../shared/endpoints';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import type { FriendsListData } from '../../shared/protocol/http';
import { Failure } from '../../shared/ui/Feedback';
import { Confirm } from '../../shared/ui/Confirm';
import { Icon } from '../../shared/ui/Icon';
import { ProfileHeader } from './ProfileHeader';

export type Friend = FriendsListData['items'][number];
const REMARK_LIMIT = 20;

export function ContactProfile({
  friend,
  base,
  agentId,
  protectedId,
  onChat,
  onRemoved,
}: {
  friend: Friend;
  base: string;
  agentId?: string;
  protectedId?: string;
  onChat: () => void;
  onRemoved: () => void;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const { user, remark } = friend;
  return (
    <div className="cbook-profile">
      <ProfileHeader person={user} title={remark || user.nickname} />
      <RemarkField
        remark={remark}
        onSave={async (draft) => {
          await runtime.api.request(endpoints.friend(user.id, base), {
            method: 'PATCH',
            body: { remark: draft },
          });
          if (!agentId) runtime.chat.rememberRemark(user.id, draft);
          await runtime.invalidate(...endpoints.friendRoutes(agentId));
        }}
      />
      <div className="cbook-data-row">
        <span>{t('Bio')}</span>
        <p>{user.bio || '—'}</p>
      </div>
      <div className="cbook-actions">
        <button className="primary" onClick={onChat}>
          <Icon name="chat" />
          {t(agentId ? 'View chat' : 'Send message')}
        </button>
        {user.id !== protectedId && (
          <Confirm
            label={t('Remove friend')}
            description={t('Remove friend description')}
            destructive
            action={() =>
              runtime.api
                .request(endpoints.friend(user.id, base), { method: 'DELETE' })
                .then(() => runtime.invalidate(...endpoints.friendRoutes(agentId)))
                .then(onRemoved)
            }
          />
        )}
      </div>
    </div>
  );
}

/** Click-to-edit remark row shared by contacts and pending friend requests. */
export function RemarkField({
  remark,
  onSave,
}: {
  remark?: string | null;
  onSave: (remark: string) => Promise<void> | void;
}) {
  const { t } = useTranslation();
  const [draft, setDraft] = useState<string>();
  const [error, setError] = useState<unknown>();
  const [saving, setSaving] = useState(false);
  const tooLong = draft !== undefined && Array.from(draft).length > REMARK_LIMIT;
  const save = async () => {
    if (draft === undefined || tooLong || saving) return;
    setSaving(true);
    setError(undefined);
    try {
      await onSave(draft);
      setDraft(undefined);
    } catch (cause) {
      setError(cause);
    } finally {
      setSaving(false);
    }
  };
  return (
    <>
      <Failure error={error} />
      <div className="cbook-data-row">
        <span>{t('Remark')}</span>
        {draft === undefined ? (
          <button
            type="button"
            className={styles.cbookInline}
            onClick={() => setDraft(remark ?? '')}
          >
            {remark || <span className="cbook-placeholder">{t('Add a remark')}</span>}
            <Icon name="pencil" />
          </button>
        ) : (
          <div className={styles.cbookRemarkEditor}>
            <input
              // eslint-disable-next-line jsx-a11y/no-autofocus -- focus follows the action that opened this field
              autoFocus
              value={draft}
              aria-label={t('Remark')}
              aria-invalid={tooLong || undefined}
              onChange={(event) => setDraft(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) void save();
                if (event.key === 'Escape') setDraft(undefined);
              }}
            />
            <small className={tooLong ? 'cbook-alert-text' : ''}>
              {Array.from(draft).length}/{REMARK_LIMIT}
            </small>
            <button
              type="button"
              aria-label={t('Save')}
              disabled={tooLong || saving}
              onClick={() => void save()}
            >
              <Icon name="check" />
            </button>
            <button type="button" aria-label={t('Cancel')} onClick={() => setDraft(undefined)}>
              <Icon name="close" />
            </button>
          </div>
        )}
      </div>
    </>
  );
}

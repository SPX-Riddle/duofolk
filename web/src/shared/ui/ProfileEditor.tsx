import styles from './ProfileEditor.module.css';
import { cx } from '../cx';
import { endpoints } from '../endpoints';
import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { Profile } from '../protocol/common';
import { avatar, errors } from '../protocol/constants';
import { useRuntime } from '../../app/context';
import { Failure } from './Feedback';
import { ApiError } from '../api';
import * as Dialog from '@radix-ui/react-dialog';
import { CopyValue } from './CopyValue';
import { Toast } from './Toast';
import { errorText } from '../i18n';
import { IdentityAvatar } from './IdentityAvatar';

const FIELD_LIMITS = { nickname: 32, bio: 200 } as const;
const charCount = (value: string) => Array.from(value).length;
const clampChars = (value: string, max: number) =>
  charCount(value) > max ? Array.from(value).slice(0, max).join('') : value;

export function ProfileEditor({
  profile,
  agentId,
  onSaved,
  email,
}: {
  profile: Profile;
  agentId?: string;
  onSaved: (p: Profile) => void;
  email?: string;
}) {
  const { t } = useTranslation();
  const { api } = useRuntime();
  const [draft, setDraft] = useState({ nickname: profile.nickname, bio: profile.bio ?? '' });
  const [file, setFile] = useState<File>();
  const [preview, setPreview] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const [saved, setSaved] = useState(false);
  const saving = useRef(false);
  const fileInput = useRef<HTMLInputElement>(null);
  const path = agentId ? endpoints.agents.get(agentId) : endpoints.me;
  useEffect(
    () => () => {
      if (preview) URL.revokeObjectURL(preview);
    },
    [preview],
  );
  const selectFile = (selected?: File) => {
    if (!selected) return;
    if (
      selected.size > avatar.maxBytes ||
      !(avatar.contentTypes as readonly string[]).includes(selected.type)
    ) {
      setError(new ApiError(200, errors.INVALID_ARGUMENT));
      return;
    }
    if (preview) URL.revokeObjectURL(preview);
    setFile(selected);
    setPreview(URL.createObjectURL(selected));
  };
  // Saves one field (or, without one, the chosen avatar); the other field keeps its draft.
  const save = async (field?: 'nickname' | 'bio') => {
    if (saving.current) return;
    if (
      (field === 'nickname' &&
        (!draft.nickname.trim() || Array.from(draft.nickname).length > 32)) ||
      (field === 'bio' && Array.from(draft.bio).length > 200)
    ) {
      setError(new ApiError(200, errors.INVALID_ARGUMENT));
      return;
    }
    saving.current = true;
    setBusy(true);
    setError(undefined);
    setSaved(false);
    try {
      let result = profile;
      if (field)
        result = await api.request<Profile>(path, {
          method: 'PATCH',
          body: { [field]: draft[field] },
        });
      if (!field && file) {
        result = await api.request<Profile>(
          agentId ? endpoints.agents.avatar(agentId) : endpoints.myAvatar,
          {
            method: 'PUT',
            binary: file,
            headers: { 'Content-Type': file.type },
          },
        );
        setFile(undefined);
        if (preview) URL.revokeObjectURL(preview);
        setPreview('');
      }
      onSaved(result);
      if (field)
        setDraft((current) => ({
          ...current,
          [field]: field === 'nickname' ? result.nickname : (result.bio ?? ''),
        }));
      setSaved(true);
    } catch (cause) {
      setError(cause);
    } finally {
      saving.current = false;
      setBusy(false);
    }
  };
  const cancel = (field: 'nickname' | 'bio') => {
    setDraft((current) => ({
      ...current,
      [field]: field === 'nickname' ? profile.nickname : (profile.bio ?? ''),
    }));
  };
  return (
    <form className={styles.profileEditor} onSubmit={(event) => event.preventDefault()}>
      <div className={styles.profileLine}>
        <span className={styles.profileLabel}>{t('Avatar')}</span>
        <div className={styles.profileAvatarRow}>
          <button
            type="button"
            className={styles.profileAvatarTrigger}
            disabled={busy}
            aria-label={t('Change avatar')}
            onClick={() => fileInput.current?.click()}
          >
            <IdentityAvatar
              nickname={profile.nickname}
              type={profile.type}
              avatarUrl={profile.avatarUrl}
            />
          </button>
          <div>
            <button
              className="secondary"
              disabled={busy}
              type="button"
              onClick={() => fileInput.current?.click()}
            >
              {t('Change avatar')}
            </button>
            <input
              ref={fileInput}
              aria-label={t('Avatar')}
              hidden
              type="file"
              accept="image/png,image/jpeg,image/webp"
              onChange={(event) => {
                selectFile(event.target.files?.[0]);
                event.target.value = '';
              }}
            />
            <small>{t('PNG, JPEG or WebP, up to 20 MB.')}</small>
          </div>
        </div>
      </div>
      {(['nickname', 'bio'] as const).map((field) => {
        const label = t(field === 'nickname' ? 'Display name' : 'Bio');
        const limit = FIELD_LIMITS[field];
        const current = field === 'nickname' ? profile.nickname : (profile.bio ?? '');
        const changed = draft[field] !== current;
        const used = charCount(draft[field]);
        const Input = field === 'nickname' ? 'input' : 'textarea';
        return (
          <div className={styles.profileLine} key={field}>
            <label className={styles.profileLabel} htmlFor={`profile-${field}`}>
              {label}
            </label>
            <div className={styles.profileFieldBody}>
              <div className={styles.inlineEdit}>
                <Input
                  id={`profile-${field}`}
                  className={styles.profileInput}
                  value={draft[field]}
                  aria-label={label}
                  rows={field === 'bio' ? 3 : undefined}
                  placeholder={field === 'bio' ? t('Bio') : undefined}
                  disabled={busy}
                  onChange={(event) =>
                    setDraft({ ...draft, [field]: clampChars(event.target.value, limit) })
                  }
                  onKeyDown={(event) => {
                    if (field === 'nickname' && event.key === 'Enter') {
                      event.preventDefault();
                      if (!event.nativeEvent.isComposing) void save(field);
                    }
                    if (event.key === 'Escape' && !busy) cancel(field);
                  }}
                />
                {changed && (
                  <>
                    <button
                      type="button"
                      disabled={busy}
                      aria-label={t('Save')}
                      onClick={() => void save(field)}
                    >
                      ✓
                    </button>
                    <button
                      type="button"
                      disabled={busy}
                      aria-label={t('Cancel')}
                      onClick={() => cancel(field)}
                    >
                      ×
                    </button>
                  </>
                )}
              </div>
              <small
                className={cx(styles.fieldCounter, used >= limit ? styles.fieldCounterLimit : '')}
                aria-live="polite"
              >
                {used}/{limit}
              </small>
            </div>
          </div>
        );
      })}
      {email && (
        <div className={styles.profileLine}>
          <span>{t('auth.email')}</span>
          <strong>{email}</strong>
        </div>
      )}
      <div className={styles.profileLine}>
        <span>{t('User ID')}</span>
        <strong>
          {profile.id} <CopyValue value={profile.id} label={t('Copy user ID')} />
        </strong>
      </div>
      <Dialog.Root
        open={!!file}
        onOpenChange={(open) => {
          if (!open && !busy) {
            setFile(undefined);
            setPreview('');
          }
        }}
      >
        <Dialog.Portal>
          <Dialog.Overlay className="dialog-overlay" />
          <Dialog.Content className={cx('dialog-content', styles.imageDialog)}>
            <Dialog.Title>{t('Change avatar')}</Dialog.Title>
            <img
              src={preview}
              alt={t('Avatar')}
              className={profile.type === 'agent' ? styles.agentImage : undefined}
            />
            <Dialog.Description>
              {file?.name} · {file && (file.size / 1024 / 1024).toFixed(2)} MB
            </Dialog.Description>
            <Failure error={error} />
            <div className="actions">
              <Dialog.Close disabled={busy}>{t('Cancel')}</Dialog.Close>
              <button className="primary" disabled={busy} onClick={() => void save()}>
                {t(busy ? 'auth.sending' : 'Confirm')}
              </button>
            </div>
          </Dialog.Content>
        </Dialog.Portal>
      </Dialog.Root>
      {busy && <p role="status">{t('auth.sending')}</p>}
      {saved && <Toast kind="success" message={t('Saved')} onClose={() => setSaved(false)} />}
      {!!error && !file && (
        <Toast kind="error" message={errorText(error)} onClose={() => setError(undefined)} />
      )}
    </form>
  );
}

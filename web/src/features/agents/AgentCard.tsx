import styles from './AgentCard.module.css';
import * as Dialog from '@radix-ui/react-dialog';
import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { AiTag } from '../../shared/ui/AiTag';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { intervals } from '../../shared/intervals';
import { useRuntime } from '../../app/context';
import type { Conversation } from '../../shared/protocol/common';
import type {
  AgentsListData,
  AgentsRuntimesData,
  AgentsOperationsData,
} from '../../shared/protocol/http';
import { useResource } from '../../shared/resource';
import { operation } from '../../shared/operations';
import { AnchoredPopover } from '../../shared/ui/AnchoredPopover';
import { Confirm } from '../../shared/ui/Confirm';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
import { useFriendRemark } from '../../shared/displayName';
import type { AgentProfile } from './shared';
import { useAgentEditing } from './useAgentEditing';
import { AgentFacts } from './AgentFacts';
import { AgentAvatar } from './AgentAvatar';

const NICKNAME_LIMIT = 32;
const REMARK_LIMIT = 20;
const BIO_LIMIT = 200;
const charCount = (value: string) => Array.from(value).length;
const clampChars = (value: string, max: number) =>
  charCount(value) > max ? Array.from(value).slice(0, max).join('') : value;

export function AgentCard({
  item,
  runtime,
  archived,
  onReconnect,
  onRefresh,
  onSaved,
  onError,
}: {
  item: AgentsListData[number];
  runtime?: AgentsRuntimesData[number];
  archived?: boolean;
  onReconnect: () => void;
  onRefresh: () => void;
  onSaved: (profile: AgentProfile) => void;
  onError: (e: unknown) => void;
}) {
  const { t } = useTranslation();
  const runtimeContext = useRuntime();
  const navigate = useNavigate();
  const api = runtimeContext.api;
  const remarkOf = useFriendRemark();
  const remark = remarkOf(item.id);
  const editable = item.status === 'active';
  const details = useResource<AgentProfile>(
    editable ? endpoints.users.get(item.id) : null,
    true,
    intervals.poll,
  );
  const profile = details.data;
  const [deactivation] = useState(operation);
  const [editOpen, setEditOpen] = useState(false);
  const [editError, setEditError] = useState<unknown>();
  const [moreOpen, setMoreOpen] = useState(false);
  const [openingChat, setOpeningChat] = useState(false);
  const moreAnchor = useRef<HTMLButtonElement>(null);
  const {
    fileInputId,
    changed,
    resetAll,
    draft,
    setDraft,
    avatarFile,
    preview,
    busy,
    save,
    uploadAvatar,
  } = useAgentEditing({ item, profile, remark, onSaved, onError: setEditError });
  const current: AgentProfile = profile ?? {
    id: item.id,
    type: 'agent',
    nickname: item.nickname,
    language: 'en',
    bio: '',
    status: item.status,
  };
  const displayName = remark || current.nickname;
  const hasRemark = Boolean(remark && remark !== current.nickname);
  const runtimeStatus = runtime?.runtimeStatus;
  const status =
    item.status === 'banned'
      ? t('account.banned')
      : item.status === 'deactivated'
        ? item.cleanupStatus === 'pending'
          ? t('Cleanup in progress')
          : t('account.deactivated')
        : runtime === undefined
          ? t('Status unavailable')
          : runtime.online
            ? t('Online')
            : t('Offline');
  const statusClass =
    item.status === 'banned'
      ? 'banned'
      : item.status === 'deactivated'
        ? 'deactivated'
        : runtime === undefined
          ? 'unknown'
          : runtime.online
            ? 'online'
            : 'offline';
  const warning =
    editable && runtimeStatus && runtimeStatus.state !== 'ready'
      ? t(`runtime.help.${runtimeStatus.state}`)
      : undefined;

  const openEditor = () => {
    setEditError(undefined);
    setEditOpen(true);
  };
  const closeEditor = () => {
    if (busy) return;
    setEditError(undefined);
    setEditOpen(false);
    resetAll();
  };
  const submitEditor = async () => {
    setEditError(undefined);
    if (await save()) setEditOpen(false);
  };
  const openChat = async () => {
    if (openingChat) return;
    setOpeningChat(true);
    try {
      const conversation = await api.request<Conversation>(
        endpoints.conversations.direct(item.id),
        { active: true },
      );
      void navigate(`/chat/${conversation.id}`);
    } catch (error) {
      onError(error);
    } finally {
      setOpeningChat(false);
    }
  };

  return (
    <article className={cx(styles.agentManagementCard, archived ? styles.archived : '')}>
      <header className={styles.agentCardHead}>
        <AgentAvatar
          profile={current}
          preview={preview}
          onSelect={editable && profile ? openEditor : undefined}
        />
        <div className={styles.agentIdentity}>
          <div className={styles.agentNameRow}>
            <strong className={styles.agentName}>{displayName}</strong>
            <AiTag />
          </div>
          {hasRemark && (
            <p className={styles.agentOriginalName}>{`${t('Nickname')}：${current.nickname}`}</p>
          )}
          <p className={styles.agentBio}>{current.bio || t('No bio yet')}</p>
        </div>
        <span className={cx(styles.agentCardStatus, statusClass)}>
          <i />
          {status}
        </span>
      </header>

      <Failure error={details.error} />
      <AgentFacts item={item} current={current} runtime={runtime} onError={onError} />
      {warning && (
        <p className={styles.agentWarning}>
          <Icon name="alert-circle" />
          <span>{warning}</span>
        </p>
      )}
      {archived ? (
        item.cleanupStatus === 'completed' && (
          <footer className={styles.agentCardFoot}>
            <span>{t('Cleanup complete')}</span>
            <button className="primary" type="button" onClick={onReconnect}>
              {t('Reconnect Agent')}
            </button>
          </footer>
        )
      ) : (
        <footer className={styles.agentCardActions}>
          <button type="button" disabled={!editable || openingChat} onClick={() => void openChat()}>
            <Icon name="eye" />
            {t('View chat')}
          </button>
          <button type="button" disabled={!editable || !profile} onClick={openEditor}>
            <Icon name="pencil" />
            {t('Edit profile')}
          </button>
          {editable && (
            <button
              ref={moreAnchor}
              type="button"
              className={styles.agentMore}
              aria-label={t('More')}
              aria-expanded={moreOpen}
              onClick={() => setMoreOpen((value) => !value)}
            >
              <Icon name="more" />
            </button>
          )}
        </footer>
      )}
      {moreOpen && editable && (
        <AnchoredPopover
          anchor={moreAnchor}
          label={t('More')}
          role="menu"
          onClose={() => setMoreOpen(false)}
        >
          <div className={styles.agentMoreMenu}>
            <Confirm
              label={t('Deactivate Agent')}
              icon={<Icon name="trash" />}
              destructive
              triggerClassName={styles.agentDeactivate}
              description={
                <>
                  <p>{t('Deactivate agent explanation')}</p>
                  <p>
                    <strong>{displayName}</strong>
                  </p>
                </>
              }
              action={async () => {
                const result = await api.request<AgentsOperationsData>(
                  endpoints.agents.get(item.id),
                  {
                    method: 'DELETE',
                    body: deactivation,
                  },
                );
                if (result) onRefresh();
              }}
            />
          </div>
        </AnchoredPopover>
      )}

      <Dialog.Root
        open={editOpen}
        onOpenChange={(open) => {
          if (open) openEditor();
          else closeEditor();
        }}
      >
        <Dialog.Portal>
          <Dialog.Overlay className="dialog-overlay" />
          <Dialog.Content className={cx('dialog-content', styles.agentEditDialog)}>
            <header className={styles.agentEditHead}>
              <Dialog.Title>{t('Edit profile')}</Dialog.Title>
              <Dialog.Close asChild>
                <button type="button" aria-label={t('Close')} disabled={busy}>
                  <Icon name="close" />
                </button>
              </Dialog.Close>
            </header>
            <Dialog.Description className={styles.agentEditDescription}>
              {t('Update this Agent profile')}
            </Dialog.Description>
            <input
              id={fileInputId}
              hidden
              aria-label={t('Avatar')}
              type="file"
              accept="image/png,image/jpeg,image/webp"
              onChange={(event) => {
                setEditError(undefined);
                void uploadAvatar(event.target.files?.[0]);
                event.target.value = '';
              }}
            />
            <form
              className={styles.agentEditForm}
              onSubmit={(event) => {
                event.preventDefault();
                void submitEditor();
              }}
            >
              <div className={styles.agentEditAvatar}>
                <AgentAvatar
                  profile={current}
                  preview={preview}
                  onSelect={busy ? undefined : () => document.getElementById(fileInputId)?.click()}
                />
                <div>
                  <strong>{t('Avatar')}</strong>
                  <p>{t('PNG, JPEG or WebP, up to 20 MB.')}</p>
                </div>
              </div>
              <Failure error={editError} />
              {avatarFile && (
                <div className={styles.agentAvatarActions}>
                  <span>{avatarFile.name}</span>
                  <span role="status">{t('auth.sending')}</span>
                </div>
              )}
              <label className={styles.agentField}>
                <span className={styles.agentFieldCaption}>
                  <span>{t('Display name')}</span>
                  <small
                    className={
                      charCount(draft.nickname) >= NICKNAME_LIMIT
                        ? styles.agentCounterLimit
                        : undefined
                    }
                  >
                    {charCount(draft.nickname)}/{NICKNAME_LIMIT}
                  </small>
                </span>
                <input
                  aria-label={t('Display name')}
                  value={draft.nickname}
                  disabled={busy}
                  onChange={(event) =>
                    setDraft({ ...draft, nickname: clampChars(event.target.value, NICKNAME_LIMIT) })
                  }
                />
              </label>
              {remark !== undefined && (
                <label className={styles.agentField}>
                  <span className={styles.agentFieldCaption}>
                    <span>{t('Remark')}</span>
                    <small
                      className={
                        charCount(draft.remark) >= REMARK_LIMIT
                          ? styles.agentCounterLimit
                          : undefined
                      }
                    >
                      {charCount(draft.remark)}/{REMARK_LIMIT}
                    </small>
                  </span>
                  <input
                    aria-label={t('Remark')}
                    placeholder={t('Add a remark')}
                    value={draft.remark}
                    disabled={busy}
                    onChange={(event) =>
                      setDraft({ ...draft, remark: clampChars(event.target.value, REMARK_LIMIT) })
                    }
                  />
                </label>
              )}
              <label className={styles.agentField}>
                <span className={styles.agentFieldCaption}>
                  <span>{t('Bio')}</span>
                  <small
                    className={
                      charCount(draft.bio) >= BIO_LIMIT ? styles.agentCounterLimit : undefined
                    }
                    aria-live="polite"
                  >
                    {charCount(draft.bio)}/{BIO_LIMIT}
                  </small>
                </span>
                <textarea
                  aria-label={t('Bio')}
                  placeholder={t('Add a bio')}
                  rows={4}
                  value={draft.bio}
                  disabled={busy}
                  onChange={(event) =>
                    setDraft({ ...draft, bio: clampChars(event.target.value, BIO_LIMIT) })
                  }
                />
              </label>
              <footer className={styles.agentEditActions}>
                <Dialog.Close asChild>
                  <button type="button" disabled={busy}>
                    {t('Cancel')}
                  </button>
                </Dialog.Close>
                <button
                  className="primary"
                  type="submit"
                  disabled={
                    busy ||
                    (!changed.nickname && !changed.bio && !changed.remark) ||
                    !draft.nickname.trim()
                  }
                >
                  {busy ? t('auth.sending') : t('Save')}
                </button>
              </footer>
            </form>
          </Dialog.Content>
        </Dialog.Portal>
      </Dialog.Root>
    </article>
  );
}

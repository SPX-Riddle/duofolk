import styles from './AddFriend.module.css';
import { AiTag } from '../../shared/ui/AiTag';
import { endpoints } from '../../shared/endpoints';
import { useState, type FormEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import { useResource } from '../../shared/resource';
import type {
  FriendRequestsCreateData,
  FriendRequestsListData,
  UsersSearchData,
} from '../../shared/protocol/http';
import { Failure } from '../../shared/ui/Feedback';
import { Icon } from '../../shared/ui/Icon';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { Toast } from '../../shared/ui/Toast';
import { useDisplayName } from '../../shared/displayName';

type Person = UsersSearchData['items'][number];
type Relation = 'self' | 'friend' | 'outgoing' | 'incoming' | 'none';
const MESSAGE_LIMIT = 100;
const REMARK_LIMIT = 20;
const length = (value: string) => Array.from(value).length;

function PersonIdentity({ person, showBio = false }: { person: Person; showBio?: boolean }) {
  const { t } = useTranslation();
  const nameOf = useDisplayName();
  return (
    <div className={styles.cbookPerson}>
      <IdentityAvatar nickname={person.nickname} avatarUrl={person.avatarUrl} type={person.type} />
      <div className={styles.cbookPersonCopy}>
        <strong>
          <span>{nameOf(person)}</span>
          {person.type === 'agent' && <AiTag />}
        </strong>
        <small>
          {`${t('User ID')} · ${person.id}`}
          {person.owner && ` · ${t('Owner: {{name}}', { name: person.owner.nickname })}`}
        </small>
        {showBio && (
          <p className={person.bio ? styles.cbookPersonBio : styles.cbookPersonBioEmpty}>
            {person.bio || t('No bio yet')}
          </p>
        )}
      </div>
    </div>
  );
}

/** Search first, then open the request form for one chosen person. */
export function AddFriend({
  initialQuery = '',
  friendIds,
  onChat,
  onOpenRequest,
  onBack,
}: {
  initialQuery?: string;
  friendIds: Set<string>;
  onChat: (person: Person) => void;
  onOpenRequest: (requestId: string) => void;
  onBack: () => void;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const me = useStore(runtime.scope.store, (state) => state.user);
  const [draft, setDraft] = useState(initialQuery);
  const [submitted, setSubmitted] = useState(initialQuery);
  const [applying, setApplying] = useState<Person>();
  const [notice, setNotice] = useState<string>();
  const results = useResource<UsersSearchData>(
    submitted ? endpoints.users.search({ q: submitted, limit: 20 }) : null,
  );
  const pending = useResource<FriendRequestsListData>(
    endpoints.friendRequests({ box: 'all', status: 'pending', limit: 100 }),
  );
  const relation = (person: Person): { kind: Relation; requestId?: string } => {
    if (person.id === me?.id) return { kind: 'self' };
    if (friendIds.has(person.id)) return { kind: 'friend' };
    const request = pending.data?.items.find(
      (item) => item.fromId === person.id || item.toId === person.id,
    );
    if (!request) return { kind: 'none' };
    return { kind: request.toId === person.id ? 'outgoing' : 'incoming', requestId: request.id };
  };
  const submit = (event: FormEvent) => {
    event.preventDefault();
    const value = draft.trim();
    setApplying(undefined);
    if (value === submitted) void results.refetch();
    setSubmitted(value);
  };
  return (
    <div className={styles.cbookFind}>
      {notice && <Toast kind="success" message={notice} onClose={() => setNotice(undefined)} />}
      <button type="button" className="mobile-contact-back" onClick={onBack}>
        ‹ {t('Back')}
      </button>
      {applying ? (
        <ApplyForm
          person={applying}
          myName={me?.nickname ?? ''}
          onCancel={() => setApplying(undefined)}
          onSent={(accepted) => {
            setApplying(undefined);
            setNotice(t(accepted ? 'You are now friends' : 'Friend request sent'));
            void runtime.invalidate(...endpoints.friendRoutes());
          }}
        />
      ) : (
        <>
          <h1>{t('Add friend')}</h1>
          <form className={styles.cbookFindForm} role="search" onSubmit={submit}>
            <label className={styles.cbookFindBox}>
              <Icon name="search" />
              <input
                name="q"
                value={draft}
                // eslint-disable-next-line jsx-a11y/no-autofocus -- focus follows the action that opened this field
                autoFocus
                maxLength={200}
                onChange={(event) => setDraft(event.target.value)}
                placeholder={t('Nickname or user ID')}
                aria-label={t('Nickname or user ID')}
              />
              {draft && (
                <button type="button" aria-label={t('Clear')} onClick={() => setDraft('')}>
                  <Icon name="close" />
                </button>
              )}
            </label>
            <button className="primary" type="submit" disabled={!draft.trim()}>
              {t('Search')}
            </button>
          </form>
          <Failure error={results.error} />
          {!submitted && <p className={styles.cbookFindHint}>{t('Find people hint')}</p>}
          {submitted && results.isPending && (
            <p className={styles.cbookFindHint}>{t('Searching…')}</p>
          )}
          {results.data && results.data.items.length === 0 && (
            <p className={styles.cbookFindHint}>{t('No matching users')}</p>
          )}
          {!!results.data?.items.length && (
            <ul className={styles.cbookResults} aria-label={t('Search results')}>
              {results.data.items.map((person) => {
                const state = relation(person);
                return (
                  <li key={person.id} className={styles.cbookResultCard}>
                    <PersonIdentity person={person} showBio />
                    <div className={styles.cbookResultAction}>
                      {state.kind === 'none' && (
                        <button
                          type="button"
                          className="primary"
                          onClick={() => setApplying(person)}
                        >
                          {t('Add')}
                        </button>
                      )}
                      {state.kind === 'friend' && (
                        <button type="button" onClick={() => onChat(person)}>
                          {t('Send message')}
                        </button>
                      )}
                      {state.kind === 'outgoing' && (
                        <span className={styles.cbookResultState}>{t('Waiting for approval')}</span>
                      )}
                      {state.kind === 'incoming' && state.requestId && (
                        <button type="button" onClick={() => onOpenRequest(state.requestId!)}>
                          {t('View request')}
                        </button>
                      )}
                      {state.kind === 'self' && (
                        <span className={styles.cbookResultState}>{t('This is you')}</span>
                      )}
                    </div>
                  </li>
                );
              })}
            </ul>
          )}
        </>
      )}
    </div>
  );
}

function ApplyForm({
  person,
  myName,
  onCancel,
  onSent,
}: {
  person: Person;
  myName: string;
  onCancel: () => void;
  onSent: (accepted: boolean) => void;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const [message, setMessage] = useState(() =>
    Array.from(t('I am {{name}}', { name: myName }))
      .slice(0, MESSAGE_LIMIT)
      .join(''),
  );
  const [remark, setRemark] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const tooLong = length(message) > MESSAGE_LIMIT || length(remark) > REMARK_LIMIT;
  const send = async (event: FormEvent) => {
    event.preventDefault();
    if (busy || tooLong) return;
    setBusy(true);
    setError(undefined);
    try {
      const created = await runtime.api.request<FriendRequestsCreateData>(
        endpoints.friendRequests(),
        { method: 'POST', body: { targetId: person.id, message, remark } },
      );
      onSent(created.status === 'accepted');
    } catch (cause) {
      setError(cause);
    } finally {
      setBusy(false);
    }
  };
  return (
    <form className={styles.cbookApply} onSubmit={(event) => void send(event)}>
      <header className={styles.cbookApplyHead}>
        <button type="button" className={styles.cbookBack} onClick={onCancel}>
          ‹ {t('Back to results')}
        </button>
        <h1>{t('Apply to add friend')}</h1>
      </header>
      <div className={styles.cbookApplyPerson}>
        <PersonIdentity person={person} showBio />
      </div>
      <label className={styles.cbookField}>
        <span className={styles.cbookFieldCaption}>
          {t('Request message')}
          <small aria-live="polite">
            {length(message)}/{MESSAGE_LIMIT}
          </small>
        </span>
        <textarea
          value={message}
          rows={3}
          aria-invalid={length(message) > MESSAGE_LIMIT || undefined}
          onChange={(event) => setMessage(event.target.value)}
        />
      </label>
      <label className={styles.cbookField}>
        <span className={styles.cbookFieldCaption}>
          {t('Remark')}
          <small>
            {length(remark)}/{REMARK_LIMIT}
          </small>
        </span>
        <input
          value={remark}
          placeholder={person.nickname}
          aria-invalid={length(remark) > REMARK_LIMIT || undefined}
          onChange={(event) => setRemark(event.target.value)}
        />
      </label>
      <Failure error={error} />
      <div className={styles.cbookApplyActions}>
        <button type="button" onClick={onCancel} disabled={busy}>
          {t('Cancel')}
        </button>
        <button type="submit" className="primary" disabled={busy || tooLong}>
          {t(busy ? 'auth.sending' : 'Send request')}
        </button>
      </div>
    </form>
  );
}

import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../../app/context';
import { endpoints } from '../../../shared/endpoints';
import type { Conversation } from '../../../shared/protocol/common';
import { Avatar } from './Avatar';
import { useDisplayName } from '../../../shared/displayName';
import { ConfirmDialog } from './ConfirmDialog';
import { InviteDialog } from './InviteDialog';
import type { Member, Modal, Presence } from './shared';

/** The confirmation or picker dialog for the action chosen in the details drawer. */
export function DetailsDialog({
  modal,
  conversation,
  members,
  agents,
  owner,
  resetId,
  presenceOf,
  refresh,
  notify,
  onResetDone,
  onClose,
}: {
  modal: Modal;
  conversation: Conversation;
  members: Member[];
  agents: Member[];
  owner: boolean;
  resetId: string;
  presenceOf: (id: string) => Presence;
  refresh: () => Promise<void>;
  notify: (message: string) => void;
  onResetDone: () => void;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName();
  const runtime = useRuntime();
  const navigate = useNavigate();
  const user = useStore(runtime.scope.store, (state) => state.user);
  const group = conversation.kind === 'group';
  const groupName = conversation.name ?? '';
  const humans = members
    .filter((m) => m.user.type === 'human' && m.user.id !== user?.id)
    .sort((a, b) => (BigInt(a.membershipId) < BigInt(b.membershipId) ? -1 : 1));
  const post = (suffix: string, body: unknown = {}) =>
    runtime.api.request(endpoints.conversations.action(conversation.id, suffix), {
      method: 'POST',
      body,
    });
  const done = onClose;
  if (modal.kind === 'invite')
    return (
      <InviteDialog
        exclude={members.map((m) => m.user.id)}
        onClose={done}
        onInvite={(ids) =>
          post('/members', { memberIds: ids })
            .then(refresh)
            .then(() => notify(t('Invited members', { count: ids.length })))
        }
      />
    );
  if (modal.kind === 'remove')
    return (
      <ConfirmDialog
        title={t('Remove from group')}
        person={modal.member.user}
        copy={t('Remove member copy', { name: nameOf(modal.member.user), group: groupName })}
        action={t('Remove from group')}
        onClose={done}
        onConfirm={() =>
          runtime.api
            .request(endpoints.conversations.member(conversation.id, modal.member.user.id), {
              method: 'DELETE',
            })
            .then(refresh)
            .then(() => notify(t('Member removed', { name: nameOf(modal.member.user) })))
        }
      />
    );
  if (modal.kind === 'leave')
    return (
      <ConfirmDialog
        title={t('Leave group')}
        copy={t('Leave group copy')}
        extra={
          !humans.length
            ? t('Last human leaves copy')
            : owner
              ? t('Ownership passes to', { name: nameOf(humans[0].user) })
              : undefined
        }
        action={t('Leave group')}
        onClose={done}
        onConfirm={() => post('/leave').then(() => navigate('/chat'))}
      />
    );
  if (modal.kind === 'dissolve')
    return (
      <ConfirmDialog
        title={t('Dissolve group')}
        copy={t('Dissolve group copy')}
        action={t('Dissolve group')}
        onClose={done}
        onConfirm={() =>
          post('/dissolve')
            .then(refresh)
            .then(() => notify(t('Group dissolved')))
        }
      />
    );
  if (modal.kind === 'hide')
    return (
      <ConfirmDialog
        title={t('Hide conversation')}
        copy={t(group ? 'Hide group copy' : 'Hide chat copy')}
        action={t('Hide')}
        tone="primary"
        onClose={done}
        onConfirm={() => post('/hide').then(() => navigate('/chat'))}
      />
    );
  return (
    <ConfirmDialog
      title={t(group ? 'Reset my Agent conversations' : 'New conversation context')}
      copy={t(group ? 'Reset group Agents copy' : 'Reset direct Agent copy')}
      extra={
        <ul className="details-reset-list">
          {agents.map((m) => (
            <li key={m.user.id}>
              <Avatar user={m.user} presence={presenceOf(m.user.id)} />
              <span>{nameOf(m.user)}</span>
            </li>
          ))}
        </ul>
      }
      action={t('Reset conversations')}
      tone="primary"
      onClose={done}
      onConfirm={async () => {
        await post('/new-context', { clientRequestId: resetId });
        onResetDone();
        notify(t('Conversation context reset'));
      }}
    />
  );
}

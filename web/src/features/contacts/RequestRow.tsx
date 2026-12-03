import { useTranslation } from 'react-i18next';
import { AiTag } from '../../shared/ui/AiTag';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import { useProfile } from '../../shared/resource';
import { IdentityAvatar } from '../../shared/ui/IdentityAvatar';
import { formatTime } from '../../shared/time';
import type { Request } from './contactsTypes';
import { useDisplayName } from '../../shared/displayName';

export function RequestRow({
  request,
  viewer,
  agentId,
  selected,
  onSelect,
}: {
  request: Request;
  viewer?: string;
  agentId?: string;
  selected: boolean;
  onSelect: () => void;
}) {
  const { t } = useTranslation();
  const nameOf = useDisplayName(agentId);
  const runtime = useRuntime();
  const zone = useStore(runtime.ui, (state) => state.displayTimeZone);
  const peerId = request.fromId === viewer ? request.toId : request.fromId;
  // The list carries the counterpart's profile; what the page already knows covers an older server.
  const known = useProfile(peerId);
  const person = request.peer ?? known;
  const incoming = request.toId === viewer;
  const status =
    request.status === 'pending'
      ? t(incoming ? 'friendRequest.pending' : 'Waiting for approval')
      : t(`friendRequest.${request.status}`);
  return (
    <button type="button" className={`cbook-row ${selected ? 'selected' : ''}`} onClick={onSelect}>
      <IdentityAvatar
        nickname={person?.nickname ?? '?'}
        avatarUrl={person?.avatarUrl}
        type={person?.type}
      />
      <span className="cbook-row-copy">
        <span className="cbook-row-name">
          <span>{person ? nameOf(person) : '…'}</span>
          {person?.type === 'agent' && <AiTag />}
        </span>
        <small>
          {formatTime(request.createdAt, zone)} ·{' '}
          <span className={request.status === 'pending' && incoming ? 'cbook-alert-text' : ''}>
            {status}
          </span>
        </small>
      </span>
    </button>
  );
}

import styles from './MemberPicker.module.css';
import { AiTag } from '../../shared/ui/AiTag';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useStore } from 'zustand';
import { useRuntime } from '../../app/context';
import { useResource } from '../../shared/resource';
import type { FriendsListData, AgentsListData } from '../../shared/protocol/http';
import { Failure } from '../../shared/ui/Feedback';
import { useInfiniteQuery } from '@tanstack/react-query';
import { Icon } from '../../shared/ui/Icon';
import { Candidate, CandidateAvatar } from './CandidateAvatar';

/** Mixed friend and own-Agent picker shared by group creation and invitation (09-groups v1.1). */
export function MemberPicker({
  onSelect,
  exclude = [],
  note,
  emptySelection,
}: {
  onSelect: (ids: string[]) => void;
  exclude?: string[];
  note?: string;
  emptySelection?: string;
}) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const user = useStore(runtime.scope.store, (state) => state.user);
  const [selected, setSelected] = useState<string[]>([]);
  const [filter, setFilter] = useState('');
  const friends = useInfiniteQuery({
    queryKey: [runtime.scope.generation, 'member-candidates'],
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam, signal }) =>
      runtime.api.request<FriendsListData>(endpoints.friends({ cursor: pageParam, limit: 100 }), {
        signal,
      }),
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  const agents = useResource<AgentsListData>(endpoints.agents.list);
  const options: Candidate[] = [
    ...new Map(
      [
        ...(agents.data ?? [])
          .filter((agent) => agent.status === 'active')
          .map((agent) => ({
            id: agent.id,
            nickname: agent.nickname,
            original: agent.nickname,
            avatarUrl: undefined,
            type: 'agent',
          })),
        ...(friends.data?.pages
          .flatMap((page) => page.items)
          .filter(
            (item) =>
              (!item.user.status || item.user.status === 'active') &&
              (item.user.type === 'human' || item.user.owner?.id === user?.id),
          )
          .map((item) => ({
            id: item.user.id,
            nickname: item.remark || item.user.nickname,
            original: item.user.nickname,
            avatarUrl: item.user.avatarUrl,
            type: item.user.type,
          })) ?? []),
      ].map((candidate) => [candidate.id, candidate]),
    ).values(),
  ]
    .filter((candidate) => candidate.id !== user?.id && !exclude.includes(candidate.id))
    .sort((a, b) => a.nickname.localeCompare(b.nickname));
  const choose = (id: string) => {
    const next = selected.includes(id)
      ? selected.filter((value) => value !== id)
      : [...selected, id];
    setSelected(next);
    onSelect(next);
  };
  const needle = filter.trim().toLocaleLowerCase();
  const visible = options.filter((candidate) =>
    `${candidate.nickname} ${candidate.original}`.toLocaleLowerCase().includes(needle),
  );
  const chosen = options.filter((candidate) => selected.includes(candidate.id));
  const loaded = !!friends.data && !!agents.data;
  return (
    <div className={styles.memberPickerPanel}>
      <section className={styles.pickerAvailable}>
        <label className={styles.pickerSearch}>
          <Icon name="search" />
          <input
            aria-label={t('Search members')}
            placeholder={t('Search names or remarks')}
            value={filter}
            onChange={(event) => setFilter(event.target.value)}
          />
        </label>
        <Failure error={friends.error ?? agents.error} />
        <p className={styles.pickerLabel}>{t('Select members')}</p>
        <div className={styles.pickerCandidates}>
          {visible.map((candidate) => (
            <label
              key={candidate.id}
              className={cx(
                styles.pickerPerson,
                selected.includes(candidate.id) ? styles.checked : '',
              )}
            >
              <input
                type="checkbox"
                checked={selected.includes(candidate.id)}
                onChange={() => choose(candidate.id)}
                aria-label={candidate.nickname}
              />
              <CandidateAvatar candidate={candidate} />
              <span className={styles.pickerName}>
                <span>{candidate.nickname}</span>
                {candidate.type === 'agent' && <AiTag />}
              </span>
            </label>
          ))}
          {loaded && !visible.length && (
            <p className={styles.pickerEmpty}>
              {t(needle ? 'No matching members' : 'No members available to add')}
            </p>
          )}
          {friends.hasNextPage && (
            <button
              type="button"
              className={styles.pickerMore}
              disabled={friends.isFetchingNextPage}
              onClick={() => void friends.fetchNextPage()}
            >
              {t('chat.loadMore')}
            </button>
          )}
        </div>
      </section>
      <section className={styles.pickerSelected}>
        <h3>
          {t('Selected members')} <span className={styles.pickerCount}>{selected.length}</span>
        </h3>
        <div className={styles.pickerChosenList}>
          {chosen.length ? (
            chosen.map((candidate) => (
              <div className={styles.pickerChosen} key={candidate.id}>
                <CandidateAvatar candidate={candidate} />
                <span className={styles.pickerName}>
                  <span>{candidate.nickname}</span>
                  {candidate.type === 'agent' && <AiTag />}
                </span>
                <button
                  type="button"
                  className={styles.pickerRemove}
                  onClick={() => choose(candidate.id)}
                  aria-label={`${t('Remove')} ${candidate.nickname}`}
                >
                  <Icon name="close" />
                </button>
              </div>
            ))
          ) : (
            <p className={styles.pickerEmpty}>{emptySelection ?? t('No members selected yet')}</p>
          )}
        </div>
        {note && <p className={styles.pickerNote}>{note}</p>}
      </section>
    </div>
  );
}

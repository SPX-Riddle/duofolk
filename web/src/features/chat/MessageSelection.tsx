import styles from './MessageSelection.module.css';
import { cx } from '../../shared/cx';
import { endpoints } from '../../shared/endpoints';
import { useMessageInteractions } from './useMessageInteractions';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import { Confirm } from '../../shared/ui/Confirm';
import { Icon } from '../../shared/ui/Icon';
import { sequence, userContent } from './model';
import { useStore } from 'zustand';

export function MessageSelection({ id }: { id: string }) {
  const { t } = useTranslation();
  const runtime = useRuntime();
  const actions = useMessageInteractions();
  const room = useStore(runtime.chat.store, (state) => state.rooms[id]);
  if (!actions?.selection) return null;
  const messages = room?.messages ?? {};
  const selectedIds = [...actions.selection].sort((a, b) =>
    sequence(messages[a]?.seq ?? '0', messages[b]?.seq ?? '0'),
  );
  const canForward =
    selectedIds.length > 0 &&
    selectedIds.length <= 50 &&
    selectedIds.every((key) => {
      const content = messages[key] && userContent(messages[key]);
      return content && !content.forwarded;
    });
  return (
    <div className={styles.multiBar} role="group" aria-label={t('Selected messages')}>
      <p>
        {t('Selected')} <strong>{actions.selection.length}</strong> {t('messages unit')}
      </p>
      <div className={styles.multiActions}>
        {(['individual', 'merged'] as const).map((mode) => (
          <button
            type="button"
            key={mode}
            className={styles.batchAction}
            disabled={!canForward}
            onClick={() => actions.forward({ conversationId: id, messageIds: selectedIds, mode })}
          >
            <span>
              <Icon name={mode === 'merged' ? 'layers' : 'forward'} />
            </span>
            {t(mode === 'merged' ? 'Forward merged record' : 'Forward individually')}
          </button>
        ))}
        <Confirm
          label={t('Delete')}
          destructive
          icon={
            <span>
              <Icon name="trash" />
            </span>
          }
          triggerClassName={cx(styles.batchAction, 'delete')}
          disabled={!actions.selection.length}
          description={t('Delete many copy')}
          confirmLabel={t('Delete')}
          action={async () => {
            // Each deletion comes back as its own event; the list follows without a reload.
            for (const message of actions.selection ?? []) {
              await runtime.api.request(endpoints.conversations.message(id, message), {
                method: 'DELETE',
              });
              actions.select(message);
            }
            actions.cancelSelection();
          }}
        />
        <button
          type="button"
          className={styles.multiCancel}
          aria-label={t('Cancel selection')}
          data-tooltip={t('Cancel selection')}
          onClick={actions.cancelSelection}
        >
          <Icon name="close" />
        </button>
      </div>
    </div>
  );
}

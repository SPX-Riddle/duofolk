import styles from './GroupName.module.css';
import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Failure } from '../../../shared/ui/Feedback';
import { Icon } from '../../../shared/ui/Icon';
import { NAME_LIMIT, length } from './shared';

export function GroupName({
  name,
  editable,
  onSave,
}: {
  name: string;
  editable: boolean;
  onSave: (name: string) => Promise<unknown>;
}) {
  const { t } = useTranslation();
  const [draft, setDraft] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const trigger = useRef<HTMLButtonElement>(null);
  const issue =
    draft === undefined
      ? undefined
      : !draft.trim()
        ? t('Enter a group name')
        : length(draft.trim()) > NAME_LIMIT
          ? t('Up to 32 characters')
          : undefined;
  const cancel = () => {
    setDraft(undefined);
    setError(undefined);
    requestAnimationFrame(() => trigger.current?.focus());
  };
  const save = () => {
    if (draft === undefined || issue || busy) return;
    setBusy(true);
    setError(undefined);
    onSave(draft.trim())
      .then(cancel, setError)
      .finally(() => setBusy(false));
  };
  if (draft === undefined)
    return editable ? (
      <button
        ref={trigger}
        type="button"
        className={styles.detailsGroupName}
        aria-label={t('Edit group name')}
        onClick={() => setDraft(name)}
      >
        <span>{name}</span>
        <Icon name="pencil" />
      </button>
    ) : (
      <div className={styles.detailsGroupName}>
        <span>{name}</span>
      </div>
    );
  return (
    <>
      <div className="details-name-edit">
        <input
          // eslint-disable-next-line jsx-a11y/no-autofocus -- focus follows the action that opened this field
          autoFocus
          value={draft}
          disabled={busy}
          aria-label={t('Group name')}
          aria-invalid={!!issue}
          aria-describedby="details-name-hint"
          onChange={(event) => setDraft(event.target.value)}
          onKeyDown={(event) => {
            if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
              event.preventDefault();
              save();
            }
            if (event.key === 'Escape') {
              event.stopPropagation();
              cancel();
            }
          }}
        />
        <button
          type="button"
          className="details-icon save"
          disabled={!!issue || busy}
          aria-label={t('Save group name')}
          onClick={save}
        >
          <Icon name="check" />
        </button>
        <button
          type="button"
          className="details-icon"
          disabled={busy}
          aria-label={t('Cancel edit')}
          onClick={cancel}
        >
          <Icon name="close" />
        </button>
      </div>
      <div className="details-edit-meta" id="details-name-hint">
        <span className="details-edit-error" role="status">
          {issue}
        </span>
        <span>
          {length(draft.trim())}/{NAME_LIMIT}
        </span>
      </div>
      <Failure error={error} />
    </>
  );
}

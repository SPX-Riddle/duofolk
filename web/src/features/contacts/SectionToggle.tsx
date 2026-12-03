import styles from './SectionToggle.module.css';
import { cx } from '../../shared/cx';
import { Icon } from '../../shared/ui/Icon';

export function SectionToggle({
  open,
  label,
  count,
  alert,
  onToggle,
}: {
  open: boolean;
  label: string;
  count?: number;
  alert?: boolean;
  onToggle: () => void;
}) {
  return (
    <button type="button" className={styles.cbookToggle} aria-expanded={open} onClick={onToggle}>
      <Icon name="chevron-right" />
      <span>{label}</span>
      {count !== undefined && count > 0 && (
        <span className={cx(styles.cbookCount, alert ? 'alert' : '')}>{count}</span>
      )}
    </button>
  );
}

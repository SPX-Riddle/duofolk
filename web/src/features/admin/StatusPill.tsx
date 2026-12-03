import styles from './StatusPill.module.css';
import { cx } from '../../shared/cx';

export type StatusTone = 'success' | 'danger' | 'muted' | 'info';

export function StatusPill({ label, tone }: { label: string; tone: StatusTone }) {
  return <span className={cx(styles.pill, styles[tone])}>{label}</span>;
}

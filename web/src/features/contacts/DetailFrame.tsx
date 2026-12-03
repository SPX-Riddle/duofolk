import styles from './DetailFrame.module.css';
import { type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';

export function DetailFrame({ onBack, children }: { onBack: () => void; children: ReactNode }) {
  const { t } = useTranslation();
  return (
    <div className={styles.cbookDetail}>
      <button type="button" className="mobile-contact-back" onClick={onBack}>
        ‹ {t('Back')}
      </button>
      {children}
    </div>
  );
}

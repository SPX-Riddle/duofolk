import styles from './AuthIntro.module.css';
import { useTranslation } from 'react-i18next';
import illustration from '../../assets/digital-citizens-v1.webp';

/** Product pitch and artwork beside the form. */
export function AuthIntro() {
  const { t } = useTranslation();
  return (
    <section className={styles.authIntro}>
      <h1>
        {t('app.taglineLead')}
        <br />
        {t('app.taglinePrefix')}
        <em>{t('app.taglineHighlight')}</em>
        {t('app.taglineSuffix')}
      </h1>
      <p>{t('app.intro')}</p>
      <img src={illustration} alt="" className={styles.authArt} />
    </section>
  );
}

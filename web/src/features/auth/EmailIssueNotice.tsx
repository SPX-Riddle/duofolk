import { Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { config } from '../../config';
import { errors } from '../../shared/protocol/constants';

/** Explains, next to the email field, why the address cannot be used here and what to do next. */
export function EmailIssueNotice({ code, email }: { code: number; email: string }) {
  const { t } = useTranslation();
  const query = `?email=${encodeURIComponent(email)}`;
  if (code === errors.EMAIL_ALREADY_REGISTERED)
    return (
      <>
        {t('auth.emailRegistered')} <Link to={`/login${query}`}>{t('auth.goLogin')}</Link>
        {' · '}
        <Link to={`/reset-password${query}`}>{t('auth.goReset')}</Link>
      </>
    );
  return (
    <>
      {t('auth.emailNotRegistered')}
      {config.registrationMode !== 'closed' && (
        <>
          {' '}
          <Link to={`/register${query}`}>{t('auth.goRegister')}</Link>
        </>
      )}
    </>
  );
}

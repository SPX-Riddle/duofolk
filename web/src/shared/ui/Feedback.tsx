import { useTranslation } from 'react-i18next';
import { errorText } from '../i18n';
export function Failure({ error, retry }: { error: unknown; retry?: () => void }) {
  const { t } = useTranslation();
  return error ? (
    <div className="error" role="alert">
      {errorText(error)} {retry && <button onClick={retry}>{t('app.retry')}</button>}
    </div>
  ) : null;
}

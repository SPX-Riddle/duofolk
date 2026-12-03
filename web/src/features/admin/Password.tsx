import { formText } from '../../shared/operations';
import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import type { AdminRuntime } from './runtime';
import { Field } from '../../shared/ui/Field';
import { useTranslation } from 'react-i18next';
import { Failure } from '../../shared/ui/Feedback';
export function Password({ runtime }: { runtime: AdminRuntime }) {
  const { t } = useTranslation();
  const [error, setError] = useState<unknown>();
  const navigate = useNavigate();
  return (
    <section className="panel">
      <h1>{t('Change administrator password')}</h1>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          const data = new FormData(e.currentTarget);
          void runtime
            .password(formText(data, 'old'), formText(data, 'new'))
            .then(() => navigate('/admin'))
            .catch(setError);
        }}
      >
        <Field
          label={t('Current password')}
          name="old"
          type="password"
          required
          autoComplete="current-password"
        />
        <Field
          label={t('auth.newPassword')}
          name="new"
          type="password"
          minLength={15}
          maxLength={128}
          required
          autoComplete="new-password"
        />
        <button>{t('Change password')}</button>
      </form>
      <Failure error={error} />
    </section>
  );
}

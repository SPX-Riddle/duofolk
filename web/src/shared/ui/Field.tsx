import styles from './Field.module.css';
import * as Label from '@radix-ui/react-label';
import { useId, useState, type InputHTMLAttributes, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Icon } from './Icon';
export function Field({
  label,
  error,
  ...props
}: InputHTMLAttributes<HTMLInputElement> & { label: string; error?: ReactNode }) {
  const id = useId();
  const errorId = `${id}-error`;
  const { t } = useTranslation();
  const [visible, setVisible] = useState(false);
  const password = props.type === 'password';
  return (
    <div className="field">
      <Label.Root htmlFor={id}>{label}</Label.Root>
      <div className={password ? styles.inputWrap : undefined}>
        <input
          id={id}
          {...props}
          type={password && visible ? 'text' : props.type}
          aria-invalid={error ? true : props['aria-invalid']}
          aria-describedby={
            [props['aria-describedby'], error ? errorId : undefined].filter(Boolean).join(' ') ||
            undefined
          }
        />
        {password && (
          <button
            type="button"
            className={styles.passwordToggle}
            aria-label={visible ? t('auth.hidePassword') : t('auth.showPassword')}
            onClick={() => setVisible((value) => !value)}
          >
            <Icon name={visible ? 'eye-off' : 'eye'} />
          </button>
        )}
      </div>
      {error && (
        <p id={errorId} className={styles.fieldError} role="alert">
          {error}
        </p>
      )}
    </div>
  );
}

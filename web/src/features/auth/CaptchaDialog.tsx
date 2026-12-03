import styles from './CaptchaDialog.module.css';
import { cx } from '../../shared/cx';
import * as Dialog from '@radix-ui/react-dialog';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { AuthChallengesData } from '../../shared/protocol/http';
import { Field } from '../../shared/ui/Field';

export type Captcha = NonNullable<AuthChallengesData>;

function ChallengeImage({ base64, alt }: { base64: string; alt: string }) {
  const image = useRef<HTMLImageElement>(null);
  useEffect(() => {
    const bytes = Uint8Array.from(atob(base64), (char) => char.charCodeAt(0));
    // A blob URL is permitted by the image CSP; data URLs are not.
    const url = URL.createObjectURL(new Blob([bytes], { type: 'image/png' }));
    if (image.current) image.current.src = url;
    return () => URL.revokeObjectURL(url);
  }, [base64]);
  return <img ref={image} alt={alt} width={180} height={56} />;
}

/** Asks the user to solve the arithmetic image before an email code is sent. */
export function CaptchaDialog({
  challenge,
  message,
  onSubmit,
  onRefresh,
  onCancel,
}: {
  challenge: Captcha;
  message?: string;
  onSubmit: (answer: string) => Promise<void>;
  onRefresh: () => Promise<void>;
  onCancel: () => void;
}) {
  const { t } = useTranslation();
  const [busy, setBusy] = useState(false);
  const run = async (action: () => Promise<void>) => {
    setBusy(true);
    try {
      await action();
    } finally {
      setBusy(false);
    }
  };
  return (
    <Dialog.Root open onOpenChange={(open) => !open && !busy && onCancel()}>
      <Dialog.Portal>
        <Dialog.Overlay className="dialog-overlay" />
        <Dialog.Content className={cx('dialog-content', styles.captchaDialog)}>
          <Dialog.Title>{t('auth.captchaTitle')}</Dialog.Title>
          <Dialog.Description>{t('auth.captchaPrompt')}</Dialog.Description>
          <AnswerForm
            key={challenge.challengeId}
            challenge={challenge}
            message={message}
            busy={busy}
            onSubmit={(answer) => void run(() => onSubmit(answer))}
            onRefresh={() => void run(onRefresh)}
          />
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}

function AnswerForm({
  challenge,
  message,
  busy,
  onSubmit,
  onRefresh,
}: {
  challenge: Captcha;
  message?: string;
  busy: boolean;
  onSubmit: (answer: string) => void;
  onRefresh: () => void;
}) {
  const { t } = useTranslation();
  const [answer, setAnswer] = useState('');
  const [empty, setEmpty] = useState(false);
  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (busy) return;
    if (!answer) setEmpty(true);
    else onSubmit(answer);
  };
  return (
    <form noValidate onSubmit={submit}>
      <div className={styles.captchaQuestion}>
        <ChallengeImage base64={challenge.image} alt={t('auth.captchaImage')} />
        <button type="button" disabled={busy} onClick={onRefresh}>
          {t('auth.captchaRefresh')}
        </button>
      </div>
      <Field
        label={t('auth.captchaAnswer')}
        name="captchaAnswer"
        inputMode="numeric"
        autoComplete="off"
        // eslint-disable-next-line jsx-a11y/no-autofocus -- focus follows the action that opened this field
        autoFocus
        maxLength={3}
        value={answer}
        readOnly={busy}
        onChange={(event) => {
          setAnswer(event.currentTarget.value.replace(/\D/g, ''));
          setEmpty(false);
        }}
        error={empty ? t('auth.captchaEmpty') : message}
      />
      <div className="actions">
        <Dialog.Close asChild>
          <button type="button" disabled={busy}>
            {t('Cancel')}
          </button>
        </Dialog.Close>
        <button type="submit" className="primary" disabled={busy}>
          {t(busy ? 'auth.sending' : 'Confirm')}
        </button>
      </div>
    </form>
  );
}

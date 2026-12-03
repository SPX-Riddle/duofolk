import styles from './AuthPage.module.css';
import { cx } from '../../shared/cx';
import { intervals } from '../../shared/intervals';
import { Link, Navigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { config, productName } from '../../config';
import { Field } from '../../shared/ui/Field';
import { LanguagePicker } from '../../shared/ui/LanguagePicker';
import { Toast } from '../../shared/ui/Toast';
import { errorText } from '../../shared/i18n';
import { ApiError } from '../../shared/api';
import { errors } from '../../shared/protocol/constants';
import { type AuthMode } from './validation';
import { AuthIntro } from './AuthIntro';
import { EmailIssueNotice } from './EmailIssueNotice';
import { useAuthForm } from './useAuthForm';
import { CaptchaDialog } from './CaptchaDialog';

export function AuthPage({ mode }: { mode: AuthMode }) {
  const { t } = useTranslation();
  const {
    session,
    error,
    notice,
    busy,
    toast,
    setToast,
    captcha,
    setCaptcha,
    emailIssue,
    remaining,
    form,
    emailFromQuery,
    resetNotice,
    fieldValidation,
    submit,
    sendCode,
    answerCaptcha,
    newChallenge,
  } = useAuthForm(mode);
  if (session.status === 'authenticated') return <Navigate to="/chat" replace />;
  const copy = {
    login: { title: 'auth.welcome', subtitle: 'auth.hint' },
    register: { title: 'auth.register', subtitle: 'auth.join' },
    reset: { title: 'auth.resetTitle', subtitle: 'auth.resetHint' },
  }[mode];

  return (
    <main className={cx('auth-page', styles.authPage)} data-mode={mode}>
      {captcha && (
        <CaptchaDialog
          challenge={captcha.challenge}
          message={captcha.message}
          onSubmit={answerCaptcha}
          onRefresh={() => newChallenge()}
          onCancel={() => setCaptcha(undefined)}
        />
      )}
      {toast && (
        <Toast
          message={toast.loginFailure ? t('auth.loginInvalid') : errorText(toast.cause)}
          kind="error"
          duration={toast.loginFailure ? null : intervals.errorFeedback}
          onClose={() => setToast(undefined)}
        />
      )}
      <header className={styles.brandRow}>
        <Link to="/" className="brand">
          <span className="brand-mark" aria-hidden="true">
            d
          </span>
          {productName}
        </Link>
        <LanguagePicker variant="pill" />
      </header>
      <div className={styles.authLayout}>
        <AuthIntro />
        <section className={cx('auth-card', styles.card)} aria-labelledby="auth-heading">
          <h2 id="auth-heading">{t(copy.title)}</h2>
          <p className={styles.subtitle}>{t(copy.subtitle)}</p>
          {resetNotice && mode === 'login' && (
            <div className="toast toast-success" role="status">
              {t('auth.resetDone')}
            </div>
          )}
          {mode === 'register' && config.registrationMode === 'closed' ? (
            <p role="status" className={styles.closedCopy}>
              {t('auth.closed')}
            </p>
          ) : (
            <form ref={form} noValidate onSubmit={(event) => void submit(event)}>
              <fieldset disabled={busy}>
                {mode === 'register' && config.registrationMode === 'invite' && (
                  <Field
                    label={t('auth.invite')}
                    name="inviteCode"
                    required
                    autoComplete="off"
                    {...fieldValidation('inviteCode')}
                  />
                )}
                <Field
                  label={t('auth.email')}
                  name="email"
                  type="email"
                  defaultValue={emailFromQuery}
                  autoComplete="email"
                  required
                  maxLength={254}
                  {...fieldValidation('email')}
                  {...(emailIssue && { error: <EmailIssueNotice {...emailIssue} /> })}
                />
                {mode !== 'login' && (
                  <div className="code-row">
                    <Field
                      label={t('auth.code')}
                      name="code"
                      inputMode="numeric"
                      autoComplete="one-time-code"
                      required
                      pattern="[0-9]{6}"
                      {...fieldValidation('code')}
                    />
                    <button
                      type="button"
                      className={styles.sendCode}
                      disabled={remaining > 0}
                      onMouseDown={(event) => event.preventDefault()}
                      onClick={() => void sendCode()}
                    >
                      {remaining > 0 ? `${remaining}s` : t('auth.sendCode')}
                    </button>
                  </div>
                )}
                {mode === 'register' && (
                  <Field
                    label={t('auth.nickname')}
                    name="nickname"
                    autoComplete="nickname"
                    required
                    {...fieldValidation('nickname')}
                  />
                )}
                <Field
                  label={t(mode === 'reset' ? 'auth.newPassword' : 'auth.password')}
                  name="password"
                  type="password"
                  autoComplete={mode === 'login' ? 'current-password' : 'new-password'}
                  required
                  {...fieldValidation('password')}
                />
                {mode !== 'login' && <p className="password-helper">{t('auth.passwordHelper')}</p>}
                {mode === 'login' && (
                  <div className={styles.forgotRow}>
                    <Link to="/reset-password">{t('auth.forgot')}</Link>
                  </div>
                )}
                <button
                  className={cx('primary', styles.submit)}
                  type="submit"
                  // Keep blur feedback from moving the button before the pointer click completes.
                  onMouseDown={(event) => event.preventDefault()}
                >
                  {t(busy ? 'auth.sending' : `auth.${mode}`)}
                </button>
              </fieldset>
            </form>
          )}
          {mode === 'reset' && (
            <details className={styles.recoveryHelp}>
              <summary>{t('auth.noCode')}</summary>
              <p>{t('auth.noCodeHelp')}</p>
            </details>
          )}
          {notice && (
            <p role="status" className="success">
              {t(notice)}
            </p>
          )}
          {error instanceof ApiError &&
            (error.code === errors.ACCOUNT_BANNED || error.code === errors.USER_DEACTIVATED) &&
            !toast && (
              <p className="error" role="alert">
                {errorText(error)}
              </p>
            )}
          {session.reason && !error && (
            <p className="error" role="alert">
              {session.reason === errors.AUTH_REQUIRED ||
              session.reason === errors.CREDENTIAL_INVALID
                ? t('auth.sessionExpired')
                : t(`errors.${session.reason}`)}
              {session.banReason ? ` ${session.banReason}` : ''}
            </p>
          )}
          {(mode !== 'login' || config.registrationMode !== 'closed') && (
            <p className={styles.alternative}>
              {mode === 'login' ? (
                <>
                  {t('auth.new')}
                  <Link to="/register">{t('auth.register')}</Link>
                </>
              ) : mode === 'register' ? (
                <>
                  {t('auth.existing')}
                  <Link to="/login">{t('auth.login')}</Link>
                </>
              ) : (
                <Link to="/login">{t('auth.backToLogin')}</Link>
              )}
            </p>
          )}
        </section>
      </div>
      <p className={styles.authFooter}>{t('auth.join')}</p>
    </main>
  );
}

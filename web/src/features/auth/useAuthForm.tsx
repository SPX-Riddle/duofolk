import { formText } from '../../shared/operations';
import {
  useEffect,
  useRef,
  useState,
  type ChangeEvent,
  type FocusEvent,
  type FormEvent,
} from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useStore } from 'zustand';
import { useTranslation } from 'react-i18next';
import { useRuntime } from '../../app/context';
import { config } from '../../config';
import { ApiError } from '../../shared/api';
import { errors } from '../../shared/protocol/constants';
import { authFieldIssue, type AuthField, type AuthMode } from './validation';
import { StaleResponseError } from '../../shared/session';
import { type Captcha } from './CaptchaDialog';
import type { AuthEmailCodesRequest } from '../../shared/protocol/http';

/** State and handlers of the sign-in, registration and password reset form. */
export function useAuthForm(mode: AuthMode) {
  const runtime = useRuntime();
  const session = useStore(runtime.scope.store);
  const { t } = useTranslation();
  const [params] = useSearchParams();
  const navigate = useNavigate();
  const [error, setError] = useState<unknown>(null);
  const [notice, setNotice] = useState('');
  const [busy, setBusy] = useState(false);
  const [toast, setToast] = useState<{ cause: unknown; loginFailure: boolean }>();
  const [fieldErrors, setFieldErrors] = useState<
    Partial<Record<AuthField, ReturnType<typeof authFieldIssue>>>
  >({});
  const [cooldownUntil, setCooldownUntil] = useState(0);
  const [captcha, setCaptcha] = useState<{
    request: AuthEmailCodesRequest;
    challenge: Captcha;
    message?: string;
  }>();
  const [emailIssue, setEmailIssue] = useState<{ code: number; email: string }>();
  const [clock, setClock] = useState(Date.now);
  const form = useRef<HTMLFormElement>(null);
  const emailFromQuery = params.get('email') ?? '';
  const resetNotice = params.get('reset') === '1';
  const remaining = Math.max(0, Math.ceil((cooldownUntil - clock) / 1000));

  useEffect(() => {
    if (!cooldownUntil) return;
    const timer = window.setInterval(() => setClock(Date.now()), 250);
    return () => window.clearInterval(timer);
  }, [cooldownUntil]);

  const showError = (cause: unknown, submitting = false, email = '') => {
    if (cause instanceof StaleResponseError) return;
    if (
      cause instanceof ApiError &&
      (cause.code === errors.EMAIL_ALREADY_REGISTERED || cause.code === errors.EMAIL_NOT_REGISTERED)
    ) {
      // Shown beside the email field with the next step instead of as a transient toast.
      setEmailIssue({ code: cause.code, email });
      return;
    }
    setError(cause);
    setToast({
      cause,
      loginFailure:
        submitting &&
        mode === 'login' &&
        cause instanceof ApiError &&
        cause.code === errors.CREDENTIAL_INVALID,
    });
  };

  const fieldValidation = (name: AuthField) => ({
    error: fieldErrors[name] ? t(`auth.${fieldErrors[name]}`) : undefined,
    onBlur: (event: FocusEvent<HTMLInputElement>) => {
      const issue = authFieldIssue(mode, name, event.currentTarget.value);
      setFieldErrors((previous) => ({ ...previous, [name]: issue }));
    },
    onChange: (event: ChangeEvent<HTMLInputElement>) => {
      const issue = authFieldIssue(mode, name, event.currentTarget.value);
      setFieldErrors((previous) => (name in previous ? { ...previous, [name]: issue } : previous));
      if (name === 'email') setEmailIssue(undefined);
      if (
        name === 'email' &&
        error instanceof ApiError &&
        (error.code === errors.ACCOUNT_BANNED || error.code === errors.USER_DEACTIVATED)
      ) {
        setError(null);
        setToast(undefined);
      }
    },
  });
  const validate = (names: AuthField[]) => {
    const issues: typeof fieldErrors = {};
    let firstInvalid: HTMLInputElement | undefined;
    for (const name of names) {
      const input = form.current?.elements.namedItem(name) as HTMLInputElement | null;
      if (!input) continue;
      issues[name] = authFieldIssue(mode, name, input.value);
      if (issues[name] && !firstInvalid) firstInvalid = input;
    }
    setFieldErrors((previous) => ({ ...previous, ...issues }));
    firstInvalid?.focus();
    return !firstInvalid;
  };

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (busy) return;
    if (!validate(['inviteCode', 'email', 'code', 'nickname', 'password'])) return;
    const data = new FormData(event.currentTarget);
    const get = (key: string) => formText(data, key);
    setBusy(true);
    setError(null);
    setToast(undefined);
    setEmailIssue(undefined);
    setNotice('');
    try {
      if (mode === 'login') {
        await runtime.auth.login({ email: get('email'), password: get('password') });
      } else if (mode === 'register') {
        await runtime.auth.register({
          email: get('email'),
          password: get('password'),
          nickname: get('nickname'),
          code: get('code'),
          ...(config.registrationMode === 'invite' ? { inviteCode: get('inviteCode') } : {}),
        });
      } else {
        await runtime.auth.resetPassword({
          email: get('email'),
          code: get('code'),
          newPassword: get('password'),
        });
        form.current?.reset();
        setFieldErrors({});
        setNotice('auth.resetDone');
        void navigate(`/login?email=${encodeURIComponent(get('email'))}&reset=1`, {
          replace: true,
        });
      }
    } catch (cause) {
      showError(cause, true, get('email'));
    } finally {
      setBusy(false);
    }
  };

  const delivered = () => {
    setNotice('auth.sent');
    setCooldownUntil(Date.now() + 60_000);
    setClock(Date.now());
  };
  const sendCode = async () => {
    if (remaining > 0 || busy || !validate(['inviteCode', 'email'])) return;
    const emailInput = form.current?.elements.namedItem('email') as HTMLInputElement | null;
    const invitation = form.current?.elements.namedItem('inviteCode') as HTMLInputElement | null;
    if (!emailInput) return;
    const request: AuthEmailCodesRequest = {
      email: emailInput.value,
      purpose: mode === 'register' ? 'register' : 'resetPassword',
      ...(invitation ? { inviteCode: invitation.value } : {}),
    };
    setBusy(true);
    setError(null);
    setToast(undefined);
    setEmailIssue(undefined);
    setNotice('');
    try {
      const challenge = await runtime.auth.challenge();
      if (challenge) setCaptcha({ request, challenge });
      else {
        await runtime.auth.emailCode(request);
        delivered();
      }
    } catch (cause) {
      showError(cause, false, request.email);
    } finally {
      setBusy(false);
    }
  };
  const newChallenge = async (message?: string) => {
    try {
      const challenge = await runtime.auth.challenge();
      setCaptcha((current) =>
        current && challenge ? { ...current, challenge, message } : undefined,
      );
    } catch (cause) {
      setCaptcha(undefined);
      showError(cause);
    }
  };
  const answerCaptcha = async (answer: string) => {
    if (!captcha) return;
    const { request, challenge } = captcha;
    try {
      await runtime.auth.emailCode({
        ...request,
        captchaToken: `${challenge.challengeId}.${answer}`,
      });
      setCaptcha(undefined);
      delivered();
    } catch (cause) {
      // Each challenge allows one attempt, so a rejected answer always needs a new image.
      if (cause instanceof ApiError && cause.code === errors.HUMAN_VERIFICATION_FAILED)
        await newChallenge(t('auth.captchaWrong'));
      else {
        setCaptcha(undefined);
        showError(cause, false, request.email);
      }
    }
  };
  return {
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
  };
}

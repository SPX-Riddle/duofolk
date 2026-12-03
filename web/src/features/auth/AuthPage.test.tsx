import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { I18nextProvider } from 'react-i18next';
import { AuthPage } from './AuthPage';
import { createRuntime } from '../../app/runtime';
import { RuntimeContext } from '../../app/context';
import { config } from '../../config';
import { i18n, setLanguage } from '../../shared/i18n';
import { ApiError } from '../../shared/api';
beforeEach(async () => {
  await setLanguage('en');
  config.registrationMode = 'open';
});
function show(mode: 'login' | 'register' | 'reset') {
  const runtime = createRuntime();
  runtime.scope.invalidate(0);
  render(
    <RuntimeContext.Provider value={runtime}>
      <I18nextProvider i18n={i18n}>
        <MemoryRouter>
          <AuthPage mode={mode} />
        </MemoryRouter>
      </I18nextProvider>
    </RuntimeContext.Provider>,
  );
  return runtime;
}
describe('authentication forms', () => {
  it('keeps login failures in a single persistent toast and never moves them into the form', async () => {
    const runtime = show('login');
    const login = vi.spyOn(runtime.auth, 'login').mockRejectedValue(new ApiError(200, 10003));
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'alice@example.org');
    await user.type(screen.getByLabelText('Password'), 'wrong-password');
    vi.useFakeTimers();
    try {
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
      });
      expect(login).toHaveBeenCalledOnce();
      const toast = screen.getByRole('alert');
      expect(toast).toHaveTextContent('Email or password is incorrect.');
      expect(toast.parentElement).toBe(document.body);
      act(() => {
        vi.advanceTimersByTime(10000);
      });
      expect(screen.getByRole('alert')).toBe(toast);
      await act(async () => {
        await setLanguage('zh-CN');
      });
      expect(toast).toHaveTextContent('邮箱或密码不正确。');
      expect(toast).not.toHaveTextContent('失效');
      fireEvent.click(toast.querySelector('button')!);
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
      expect(screen.getByLabelText('密码')).toHaveValue('wrong-password');
      await act(async () => {
        await setLanguage('en');
      });
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
      });
      expect(screen.getAllByRole('alert')).toHaveLength(1);
      fireEvent.keyDown(document, { key: 'Escape' });
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });
  it('does not move a transient service error into the form after the toast expires', async () => {
    const runtime = show('login');
    vi.spyOn(runtime.auth, 'login').mockRejectedValue(new ApiError(503, 10008));
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'alice@example.org');
    await user.type(screen.getByLabelText('Password'), 'password');
    vi.useFakeTimers();
    try {
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
      });
      expect(screen.getByRole('alert')).toHaveTextContent(
        'The service is temporarily unavailable.',
      );
      act(() => {
        vi.advanceTimersByTime(6000);
      });
      expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    } finally {
      vi.useRealTimers();
    }
  });
  it('distinguishes an expired session from an incorrect login password', () => {
    const runtime = show('login');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    act(() => runtime.scope.invalidate(runtime.scope.generation, 10003));
    expect(screen.getByRole('alert')).toHaveTextContent(
      'Your session has expired. Please sign in again.',
    );
    expect(screen.getByRole('alert')).not.toHaveTextContent('password is incorrect');
  });
  it('retains account restrictions after closing the toast and clears them when changing accounts', async () => {
    const runtime = show('login');
    vi.spyOn(runtime.auth, 'login').mockRejectedValue(
      new ApiError(200, 20001, { reason: 'Test restriction' }),
    );
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'alice@example.org');
    await user.type(screen.getByLabelText('Password'), 'password');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    await user.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.getByRole('alert')).toHaveTextContent('Test restriction');
    await user.clear(screen.getByLabelText('Email'));
    expect(screen.queryByText(/Test restriction/)).not.toBeInTheDocument();
  });
  it('shows inline email errors on blur, updates their language and clears them after correction', async () => {
    show('login');
    const user = userEvent.setup();
    const email = screen.getByLabelText('Email');
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
    await user.type(email, 'invalid-address');
    await user.tab();
    expect(email).toHaveAttribute('aria-invalid', 'true');
    expect(email).toHaveAccessibleDescription(
      'Enter a valid email address, such as name@example.com.',
    );
    await user.click(screen.getByRole('combobox', { name: 'Language' }));
    await user.click(screen.getByRole('option', { name: '简体中文' }));
    await waitFor(() =>
      expect(email).toHaveAccessibleDescription('请输入有效的邮箱地址，例如 name@example.com。'),
    );
    await user.clear(email);
    await user.type(email, 'alice@example.org');
    expect(email).not.toHaveAttribute('aria-invalid', 'true');
    expect(email).not.toHaveAttribute('aria-describedby');
  });
  it('blocks empty login, focuses the first error and preserves existing passwords', async () => {
    const runtime = show('login');
    const login = vi.spyOn(runtime.auth, 'login').mockResolvedValue(undefined);
    const user = userEvent.setup();
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(login).not.toHaveBeenCalled();
    expect(screen.getByLabelText('Email')).toHaveFocus();
    expect(screen.getByLabelText('Password')).toHaveAccessibleDescription('Enter a password.');
    await user.type(screen.getByLabelText('Email'), 'alice@example.org');
    await user.type(screen.getByLabelText('Password'), ' x ');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(login).toHaveBeenCalledWith({ email: 'alice@example.org', password: ' x ' });
  });
  it('blocks malformed registration and submits corrected values without truncation', async () => {
    const runtime = show('register');
    const register = vi.spyOn(runtime.auth, 'register').mockResolvedValue(undefined);
    const user = userEvent.setup();
    const email = screen.getByLabelText('Email');
    const code = screen.getByLabelText('Email verification code');
    const nickname = screen.getByLabelText('Display name');
    const password = screen.getByLabelText('Password');
    await user.type(email, 'invalid');
    await user.type(code, 'abc1234');
    await user.type(nickname, '  ');
    await user.type(password, '12345678');
    await user.click(screen.getByRole('button', { name: 'Create account' }));
    expect(register).not.toHaveBeenCalled();
    expect(email).toHaveFocus();
    expect(code).toHaveValue('abc1234');
    expect(code).toHaveAccessibleDescription('Enter a 6-digit verification code.');
    expect(nickname).toHaveAccessibleDescription('Enter a display name.');
    expect(password).toHaveAccessibleDescription('Use at least two of: numbers, letters, symbols.');
    await user.clear(email);
    await user.type(email, 'alice@example.org');
    await user.clear(code);
    await user.type(code, '001234');
    await user.clear(nickname);
    await user.type(nickname, '😀'.repeat(32));
    await user.clear(password);
    await user.type(password, ' abc123 ');
    await user.click(screen.getByRole('button', { name: 'Create account' }));
    expect(register).toHaveBeenCalledWith({
      email: 'alice@example.org',
      code: '001234',
      nickname: '😀'.repeat(32),
      password: ' abc123 ',
    });
  });
  it.each(['register', 'reset'] as const)(
    'validates only email before sending a %s code',
    async (mode) => {
      const runtime = show(mode);
      vi.spyOn(runtime.auth, 'challenge').mockResolvedValue(null);
      const send = vi.spyOn(runtime.auth, 'emailCode').mockResolvedValue(null);
      const user = userEvent.setup();
      await user.type(screen.getByLabelText('Email'), 'invalid');
      await user.click(screen.getByRole('button', { name: 'Send code' }));
      expect(send).not.toHaveBeenCalled();
      expect(screen.getByLabelText('Email')).toHaveFocus();
      expect(screen.getAllByRole('alert')).toHaveLength(1);
      await user.clear(screen.getByLabelText('Email'));
      await user.type(screen.getByLabelText('Email'), 'alice@example.org');
      await user.click(screen.getByRole('button', { name: 'Send code' }));
      expect(send).toHaveBeenCalledWith({
        email: 'alice@example.org',
        purpose: mode === 'register' ? 'register' : 'resetPassword',
      });
    },
  );
  it('submits login without persisting credentials', async () => {
    const runtime = show('login');
    const login = vi.spyOn(runtime.auth, 'login').mockResolvedValue(undefined);
    const storage = vi.spyOn(Storage.prototype, 'setItem');
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'alice@example.org');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(login).toHaveBeenCalledWith({ email: 'alice@example.org', password: 'password123' });
    expect(storage).not.toHaveBeenCalled();
  });
  it('requires an invitation and passes it to code issuance', async () => {
    config.registrationMode = 'invite';
    const runtime = show('register');
    vi.spyOn(runtime.auth, 'challenge').mockResolvedValue(null);
    const issue = vi.spyOn(runtime.auth, 'emailCode').mockResolvedValue(null);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'alice@example.org');
    await user.click(screen.getByRole('button', { name: 'Send code' }));
    expect(issue).not.toHaveBeenCalled();
    await user.type(screen.getByLabelText('Invitation code'), 'sample-code');
    await user.click(screen.getByRole('button', { name: 'Send code' }));
    expect(issue).toHaveBeenCalledWith({
      email: 'alice@example.org',
      purpose: 'register',
      inviteCode: 'sample-code',
    });
    expect(await screen.findByRole('status')).toHaveTextContent('Verification code sent');
  });
  it('hides registration form when registration is closed', () => {
    config.registrationMode = 'closed';
    show('register');
    expect(screen.getByRole('status')).toHaveTextContent('Registration is currently closed');
    expect(screen.queryByLabelText('Email')).toBeNull();
  });
  it('shows localized business errors instead of server messages', async () => {
    const runtime = show('login');
    vi.spyOn(runtime.auth, 'login').mockRejectedValue(
      new ApiError(200, 10006, { retryAfterSeconds: 12 }),
    );
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'alice@example.org');
    await user.type(screen.getByLabelText('Password'), 'password');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Try again in 12 seconds');
  });
  it('resets password independently and clears the form', async () => {
    const runtime = show('reset');
    const reset = vi.spyOn(runtime.auth, 'resetPassword').mockResolvedValue(null);
    const user = userEvent.setup();
    await user.type(screen.getByLabelText('Email'), 'alice@example.org');
    await user.type(screen.getByLabelText('Email verification code'), '123456');
    await user.type(screen.getByLabelText('New password'), 'new-password');
    await user.click(screen.getByRole('button', { name: 'Reset password' }));
    expect(reset).toHaveBeenCalledWith({
      email: 'alice@example.org',
      code: '123456',
      newPassword: 'new-password',
    });
    expect(await screen.findByRole('status')).toHaveTextContent('Password reset');
    expect(screen.getByLabelText('New password')).toHaveValue('');
  });
  it.each([
    ['reset', 20020, 'No account uses this email.', ['Create account'], '/register'],
    [
      'register',
      20003,
      'This email is already registered.',
      ['Sign in', 'Reset password'],
      '/login',
    ],
  ] as const)(
    'explains a %s email that cannot receive a code and offers the next step',
    async (mode, code, message, links, first) => {
      const runtime = show(mode);
      vi.spyOn(runtime.auth, 'challenge').mockResolvedValue(null);
      vi.spyOn(runtime.auth, 'emailCode').mockRejectedValue(new ApiError(200, code));
      const user = userEvent.setup();
      await user.type(screen.getByLabelText('Email'), 'new@example.org');
      await user.click(screen.getByRole('button', { name: 'Send code' }));
      const alert = await screen.findByRole('alert');
      expect(alert).toHaveTextContent(message);
      expect(screen.getByLabelText('Email')).toHaveAccessibleDescription(new RegExp(message));
      expect(screen.queryByRole('status')).not.toBeInTheDocument();
      for (const name of links)
        expect(within(alert).getByRole('link', { name })).toBeInTheDocument();
      expect(within(alert).getByRole('link', { name: links[0] })).toHaveAttribute(
        'href',
        `${first}?email=new%40example.org`,
      );
      await user.type(screen.getByLabelText('Email'), 'x');
      expect(screen.queryByText(message)).not.toBeInTheDocument();
    },
  );
  describe('arithmetic check', () => {
    const challenge = (challengeId: string) => ({
      challengeId,
      image: 'iVBORw0KGgo=',
      expiresInSeconds: 120,
    });
    beforeEach(() => {
      URL.createObjectURL = vi.fn(() => 'blob:challenge');
      URL.revokeObjectURL = vi.fn();
    });
    async function open(mode: 'register' | 'reset' = 'reset') {
      const runtime = show(mode);
      const issue = vi
        .spyOn(runtime.auth, 'challenge')
        .mockResolvedValueOnce(challenge('first-challenge-01'))
        .mockResolvedValueOnce(challenge('second-challenge-2'));
      const user = userEvent.setup();
      await user.type(screen.getByLabelText('Email'), 'alice@example.org');
      await user.click(screen.getByRole('button', { name: 'Send code' }));
      await screen.findByRole('dialog', { name: 'Security check' });
      return { runtime, issue, user };
    }
    it('sends the code only after the answer to the image is confirmed', async () => {
      const { runtime, user } = await open();
      const send = vi.spyOn(runtime.auth, 'emailCode').mockResolvedValue(null);
      expect(screen.getByRole('img', { name: 'Arithmetic question' })).toHaveAttribute(
        'src',
        'blob:challenge',
      );
      expect(send).not.toHaveBeenCalled();
      await user.click(screen.getByRole('button', { name: 'Confirm' }));
      expect(screen.getByLabelText('Answer')).toHaveAccessibleDescription('Enter the answer.');
      await user.type(screen.getByLabelText('Answer'), '4a2');
      expect(screen.getByLabelText('Answer')).toHaveValue('42');
      await user.keyboard('{Enter}');
      expect(send).toHaveBeenCalledWith({
        email: 'alice@example.org',
        purpose: 'resetPassword',
        captchaToken: 'first-challenge-01.42',
      });
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
      expect(screen.getByRole('status')).toHaveTextContent('Verification code sent');
    });
    it('replaces a rejected question and lets the user answer the new one', async () => {
      const { runtime, issue, user } = await open('register');
      const send = vi
        .spyOn(runtime.auth, 'emailCode')
        .mockRejectedValueOnce(new ApiError(200, 20019))
        .mockResolvedValueOnce(null);
      await user.type(screen.getByLabelText('Answer'), '7');
      await user.click(screen.getByRole('button', { name: 'Confirm' }));
      expect(await screen.findByText(/That answer is incorrect or expired/)).toBeInTheDocument();
      expect(issue).toHaveBeenCalledTimes(2);
      expect(screen.getByLabelText('Answer')).toHaveValue('');
      await user.type(screen.getByLabelText('Answer'), '9');
      await user.click(screen.getByRole('button', { name: 'Confirm' }));
      expect(send).toHaveBeenLastCalledWith(
        expect.objectContaining({ captchaToken: 'second-challenge-2.9' }),
      );
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    });
    it('closes for an email that cannot receive a code and can be cancelled', async () => {
      const { runtime, user } = await open();
      const send = vi.spyOn(runtime.auth, 'emailCode').mockRejectedValue(new ApiError(200, 20020));
      await user.type(screen.getByLabelText('Answer'), '3');
      await user.click(screen.getByRole('button', { name: 'Confirm' }));
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
      expect(screen.getByLabelText('Email')).toHaveAccessibleDescription(
        /No account uses this email/,
      );
      await user.click(screen.getByRole('button', { name: 'Send code' }));
      await screen.findByRole('dialog');
      await user.click(screen.getByRole('button', { name: 'Cancel' }));
      expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
      expect(send).toHaveBeenCalledOnce();
    });
  });
});

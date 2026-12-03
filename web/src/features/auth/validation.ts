import { passwordIssue } from '../../shared/password';

export type AuthMode = 'login' | 'register' | 'reset';
export type AuthField = 'email' | 'password' | 'code' | 'nickname' | 'inviteCode';

export function authFieldIssue(mode: AuthMode, field: AuthField, value: string) {
  switch (field) {
    case 'email':
      if (!value.trim()) return 'emailEmpty';
      if (value.trim().length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value.trim()))
        return 'emailInvalid';
      return undefined;
    case 'code':
      if (!value) return 'codeEmpty';
      return /^[0-9]{6}$/.test(value) ? undefined : 'codeFormat';
    case 'nickname': {
      const name = value.trim();
      if (!name) return 'nicknameEmpty';
      if (Array.from(name).length > 32) return 'nicknameLong';
      if (
        Array.from(name).some((character) => {
          const code = character.charCodeAt(0);
          return code < 32 || (code >= 127 && code <= 159);
        })
      )
        return 'nicknameInvalid';
      return undefined;
    }
    case 'inviteCode':
      return value.trim() ? undefined : 'inviteEmpty';
    case 'password': {
      if (mode === 'login') return value ? undefined : 'passwordEmpty';
      const issue = passwordIssue(value);
      const keys = {
        empty: 'passwordEmpty',
        short: 'passwordShort',
        long: 'passwordLong',
        categories: 'passwordCategories',
      } as const;
      return issue ? keys[issue] : undefined;
    }
  }
}

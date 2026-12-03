import { describe, expect, it } from 'vitest';
import { authFieldIssue } from './validation';

describe('authentication field rules', () => {
  it.each(['name', 'name@', 'name@domain', 'name@@example.org', 'name @example.org'])(
    'rejects malformed email %s',
    (email) => expect(authFieldIssue('login', 'email', email)).toBe('emailInvalid'),
  );
  it('accepts email aliases and distinguishes missing email', () => {
    expect(authFieldIssue('register', 'email', 'alice+news@example.org')).toBeUndefined();
    expect(authFieldIssue('login', 'email', '  ')).toBe('emailEmpty');
  });
  it.each(['abc123', '12345', '1234567', '１２３４５６', '123 45'])(
    'rejects non-six-digit code %s',
    (code) => expect(authFieldIssue('register', 'code', code)).toBe('codeFormat'),
  );
  it('preserves leading zeroes in valid verification codes', () => {
    expect(authFieldIssue('reset', 'code', '001234')).toBeUndefined();
  });
  it('checks nickname whitespace, control characters and Unicode character count', () => {
    expect(authFieldIssue('register', 'nickname', '  ')).toBe('nicknameEmpty');
    expect(authFieldIssue('register', 'nickname', 'a\u007fb')).toBe('nicknameInvalid');
    expect(authFieldIssue('register', 'nickname', '😀'.repeat(32))).toBeUndefined();
    expect(authFieldIssue('register', 'nickname', '😀'.repeat(33))).toBe('nicknameLong');
  });
  it('applies the new password policy only to registration and reset', () => {
    expect(authFieldIssue('login', 'password', '')).toBe('passwordEmpty');
    expect(authFieldIssue('login', 'password', ' x ')).toBeUndefined();
    expect(authFieldIssue('login', 'password', 'a'.repeat(64))).toBeUndefined();
    expect(authFieldIssue('register', 'password', 'abc')).toBe('passwordShort');
    expect(authFieldIssue('reset', 'password', 'abcdefgh')).toBe('passwordCategories');
    expect(authFieldIssue('register', 'password', 'a'.repeat(17))).toBe('passwordLong');
    expect(authFieldIssue('register', 'password', ' abc123 ')).toBeUndefined();
  });
});

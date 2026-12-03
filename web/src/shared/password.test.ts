import { describe, expect, it } from 'vitest';
import { passwordIssue } from './password';

describe('password policy', () => {
  it.each([
    ['', 'empty'],
    ['1234567', 'short'],
    ['12345678901234567', 'long'],
    ['12345678', 'categories'],
    ['abcdefgh', 'categories'],
    ['!!!!!!!!', 'categories'],
    ['abc12345', undefined],
    ['密码123456', undefined],
    ['密码 123456', undefined],
    ['😀😀😀😀😀😀😀😀', 'categories'],
  ])('classifies %j as %j', (value, issue) => {
    expect(passwordIssue(value)).toBe(issue);
  });
});

import { describe, expect, it } from 'vitest';
import en from './en.json';
import zh from './zh-CN.json';
import { errors } from '../protocol/constants';

type Tree = { [key: string]: string | Tree };

function entries(value: Tree, prefix = ''): [string, string][] {
  return Object.entries(value)
    .flatMap(([key, child]) =>
      typeof child === 'string'
        ? [[prefix + key, child] as [string, string]]
        : entries(child, `${prefix}${key}.`),
    )
    .sort(([a], [b]) => a.localeCompare(b));
}
const placeholders = (text: string) =>
  [...text.matchAll(/\{\{([^}]+)\}\}/g)].map((m) => m[1]).sort();

// System message types the chat service emits; update together with its system messages.
const systemTypes = [
  'accountDeactivated',
  'adminWarning',
  'agentBanned',
  'agentCreated',
  'agentWarning',
  'contextReset',
  'friendAdded',
  'friendRemoved',
  'friendRequestAccepted',
  'friendRequestCreated',
  'groupCreated',
  'groupDissolved',
  'groupRenamed',
  'memberJoined',
  'memberLeft',
  'memberRemoved',
];

describe('locales', () => {
  const english = entries(en as Tree);
  const chinese = new Map(entries(zh as Tree));

  it('have the same keys and placeholders in every language', () => {
    expect([...chinese.keys()]).toEqual(english.map(([key]) => key));
    for (const [key, text] of english)
      expect(placeholders(chinese.get(key)!), key).toEqual(placeholders(text));
  });

  it('translate every protocol error code', () => {
    for (const code of Object.values(errors)) {
      expect((en.errors as Record<string, string>)[code], `en ${code}`).toBeTruthy();
      expect((zh.errors as Record<string, string>)[code], `zh-CN ${code}`).toBeTruthy();
    }
  });

  it('describe every system message type', () => {
    for (const type of systemTypes)
      expect((en.system as Record<string, string>)[type], type).toBeTruthy();
  });
});

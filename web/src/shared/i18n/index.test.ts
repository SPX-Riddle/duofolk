import i18next from 'i18next';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import en from './en.json';
import zh from './zh-CN.json';

beforeEach(() => {
  vi.resetModules();
  localStorage.clear();
});

describe('language loading', () => {
  it.each([
    ['en', en],
    ['zh-CN', zh],
  ] as const)('initializes %s with translations and interpolation', async (language, resources) => {
    const { i18n, setLanguage, storedLanguage, errorText } = await import('./index');
    await setLanguage(language, true);

    expect(i18n.language).toBe(language);
    expect(document.documentElement.lang).toBe(language);
    expect(storedLanguage()).toBe(language);
    expect(i18n.t('auth.login')).toBe(resources.auth.login);
    expect(i18n.t('auth.rateLimit', { seconds: 5 })).toBe(
      resources.auth.rateLimit.replace('{{seconds}}', '5'),
    );
    expect(errorText(new Error('offline'))).toBe(resources.app.network);
  });

  it('switches languages without changing the stored preference unless requested', async () => {
    const { i18n, setLanguage, storedLanguage } = await import('./index');
    await setLanguage('en', true);
    await setLanguage('zh-CN');
    expect(i18n.t('auth.login')).toBe(zh.auth.login);
    expect(document.documentElement.lang).toBe('zh-CN');
    expect(storedLanguage()).toBe('en');

    await setLanguage('en');
    expect(i18n.t('auth.login')).toBe(en.auth.login);
    expect(document.documentElement.lang).toBe('en');
  });
});

it('deep resource merges leave inherited built-in functions unchanged', async () => {
  const instance = i18next.createInstance();
  const inherited = Object.getOwnPropertyDescriptor(Object.prototype, 'valueOf')!.value as object;
  const marker = 'translationMergeProbe';
  const before = Object.getOwnPropertyDescriptor(inherited, marker);
  try {
    await instance.init({
      lng: 'en',
      fallbackLng: false,
      resources: { en: { translation: {} } },
    });
    instance.addResourceBundle(
      'en',
      'translation',
      { valueOf: { [marker]: 'local resource' } },
      true,
      true,
    );
    expect(Object.getOwnPropertyDescriptor(inherited, marker)).toEqual(before);
    expect(instance.getResource('en', 'translation', `valueOf.${marker}`)).toBe('local resource');
  } finally {
    if (before) Object.defineProperty(inherited, marker, before);
    else Reflect.deleteProperty(inherited, marker);
  }
});

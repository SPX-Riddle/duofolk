import i18next from 'i18next';
import { initReactI18next } from 'react-i18next';
import { ApiError } from '../api';
import { errors } from '../protocol/constants';
export const i18n = i18next.createInstance();
let revision = 0;
export function storedLanguage(): 'en' | 'zh-CN' | undefined {
  try {
    const saved = localStorage.getItem('duofolk.language');
    if (saved === 'en' || saved === 'zh-CN') return saved;
  } catch {
    /* Preference storage can be unavailable. */
  }
  return undefined;
}
export function preferredLanguage(): 'en' | 'zh-CN' {
  return storedLanguage() ?? (navigator.language.startsWith('zh') ? 'zh-CN' : 'en');
}
export async function setLanguage(language: 'en' | 'zh-CN', persist = false) {
  const current = ++revision;
  const resources = language === 'zh-CN' ? await import('./zh-CN.json') : await import('./en.json');
  if (current !== revision) return;
  if (!i18n.isInitialized)
    await i18n.use(initReactI18next).init({
      lng: language,
      fallbackLng: false,
      resources: { [language]: { translation: resources.default } },
      interpolation: { escapeValue: false },
    });
  else {
    i18n.addResourceBundle(language, 'translation', resources.default);
    await i18n.changeLanguage(language);
  }
  document.documentElement.lang = language;
  if (persist)
    try {
      localStorage.setItem('duofolk.language', language);
    } catch {
      /* Only this UI preference is persisted. */
    }
}
export function errorText(error: unknown): string {
  if (error instanceof ApiError) {
    if (
      error.code === errors.RATE_LIMITED &&
      error.data &&
      typeof error.data === 'object' &&
      'retryAfterSeconds' in error.data &&
      typeof error.data.retryAfterSeconds === 'number'
    )
      return i18n.t('auth.rateLimit', { seconds: error.data.retryAfterSeconds });
    if (
      error.code === errors.ACCOUNT_BANNED &&
      error.data &&
      typeof error.data === 'object' &&
      'reason' in error.data &&
      typeof error.data.reason === 'string'
    )
      return `${i18n.t(`errors.${error.code}`)} ${error.data.reason}`;
    return i18n.t(`errors.${error.code}`, {
      defaultValue: i18n.t('app.error', { code: error.code }),
    });
  }
  return i18n.t('app.network');
}

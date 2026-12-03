import { expect, it, vi } from 'vitest';
import { waitFor } from '@testing-library/react';
import { createRuntime } from './runtime';
import { alice } from '../test/fixtures';
import { i18n, setLanguage } from '../shared/i18n';

it('keeps the saved global language when authentication restores an older profile preference', async () => {
  const runtime = createRuntime();
  vi.spyOn(runtime.auth, 'refresh').mockResolvedValue();
  vi.spyOn(runtime.ws, 'start').mockImplementation(() => {});
  await setLanguage('zh-CN', true);
  const change = vi.spyOn(i18n, 'changeLanguage');
  runtime.start();
  try {
    runtime.scope.accept(0, { ...alice, language: 'en' });
    await waitFor(() => expect(change).toHaveBeenCalledWith('zh-CN'));
    await waitFor(() => expect(i18n.language).toBe('zh-CN'));
  } finally {
    runtime.stop();
    localStorage.removeItem('duofolk.language');
    await setLanguage('en');
  }
});

it('does not poll the session while checking or signed out and resumes once signed in', async () => {
  const runtime = createRuntime();
  const refresh = vi.spyOn(runtime.auth, 'refresh').mockResolvedValue();
  vi.spyOn(runtime.ws, 'start').mockImplementation(() => {});
  vi.spyOn(runtime.ws, 'wake').mockImplementation(() => {});
  runtime.start();
  try {
    refresh.mockClear();
    window.dispatchEvent(new Event('pageshow'));
    await Promise.resolve();
    expect(refresh).not.toHaveBeenCalled();
    runtime.scope.invalidate(runtime.scope.generation);
    window.dispatchEvent(new Event('focus'));
    await Promise.resolve();
    expect(refresh).not.toHaveBeenCalled();

    runtime.scope.accept(runtime.scope.generation, alice);
    window.dispatchEvent(new Event('focus'));
    await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));
  } finally {
    runtime.stop();
  }
});

it('does not reconcile the session or Agent list on a timer', async () => {
  vi.useFakeTimers();
  const runtime = createRuntime();
  const refresh = vi.spyOn(runtime.auth, 'refresh').mockResolvedValue();
  vi.spyOn(runtime.ws, 'start').mockImplementation(() => {});
  runtime.start();
  try {
    await Promise.resolve();
    refresh.mockClear();
    await vi.advanceTimersByTimeAsync(10 * 60 * 1000);
    expect(refresh).not.toHaveBeenCalled();
  } finally {
    runtime.stop();
    vi.useRealTimers();
  }
});

it('refreshes the session and Agent list when the page becomes active', async () => {
  const runtime = createRuntime();
  const refresh = vi.spyOn(runtime.auth, 'refresh').mockResolvedValue();
  const invalidate = vi.spyOn(runtime.queries, 'invalidateQueries');
  vi.spyOn(runtime.ws, 'start').mockImplementation(() => {});
  runtime.start();
  try {
    runtime.scope.accept(runtime.scope.generation, alice);
    refresh.mockClear();
    invalidate.mockClear();
    window.dispatchEvent(new Event('focus'));
    await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));
    expect(invalidate).toHaveBeenCalledTimes(1);
  } finally {
    runtime.stop();
  }
});

it('reconciles the session on focus without any chat synchronization', async () => {
  const runtime = createRuntime();
  const refresh = vi.spyOn(runtime.auth, 'refresh').mockResolvedValue();
  const load = vi.spyOn(runtime.chat, 'synchronize');
  const reset = vi.spyOn(runtime.chat, 'reset');
  vi.spyOn(runtime.ws, 'start').mockImplementation(() => {});
  runtime.start();
  try {
    runtime.scope.accept(runtime.scope.generation, alice);
    window.dispatchEvent(new Event('focus'));
    window.dispatchEvent(new Event('pageshow'));
    await waitFor(() => expect(refresh).toHaveBeenCalled());
    expect(load).not.toHaveBeenCalled();
    expect(reset).not.toHaveBeenCalled();
  } finally {
    runtime.stop();
  }
});

it('reloads at once when the code of a newer release is missing', () => {
  const runtime = createRuntime();
  vi.spyOn(runtime.auth, 'refresh').mockResolvedValue();
  vi.spyOn(runtime.ws, 'start').mockImplementation(() => {});
  const reload = vi.fn();
  vi.stubGlobal('location', { ...window.location, reload });
  sessionStorage.clear();
  runtime.start();
  try {
    window.dispatchEvent(new Event('vite:preloadError', { cancelable: true }));
    expect(reload).toHaveBeenCalledTimes(1);
    window.dispatchEvent(new Event('vite:preloadError', { cancelable: true }));
    expect(reload).toHaveBeenCalledTimes(1);
    expect(runtime.ui.getState().updateAvailable).toBe(true);
  } finally {
    runtime.stop();
    vi.unstubAllGlobals();
    sessionStorage.clear();
  }
});

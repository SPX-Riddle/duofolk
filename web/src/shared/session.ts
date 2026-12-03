import { createStore } from 'zustand/vanilla';
import type { Profile } from './protocol/common';

type SessionState = {
  generation: number;
  status: 'checking' | 'authenticated' | 'anonymous' | 'unavailable';
  user: Profile | null;
  reason: number | null;
  banReason: string | null;
};
export class SessionScope {
  readonly store = createStore<SessionState>(() => ({
    generation: 0,
    status: 'checking',
    user: null,
    reason: null,
    banReason: null,
  }));
  private cleaners = new Set<() => void>();
  get generation() {
    return this.store.getState().generation;
  }
  current(generation: number) {
    return this.generation === generation;
  }
  onClear(cleaner: () => void) {
    this.cleaners.add(cleaner);
    return () => {
      this.cleaners.delete(cleaner);
    };
  }
  begin() {
    const generation = this.generation + 1;
    this.store.setState({
      generation,
      status: 'checking',
      user: null,
      reason: null,
      banReason: null,
    });
    for (const clear of this.cleaners) clear();
    return generation;
  }
  accept(generation: number, user: Profile) {
    if (!this.current(generation)) return false;
    const previous = this.store.getState().user;
    if (previous && previous.id !== user.id) this.begin();
    this.store.setState({ status: 'authenticated', user, reason: null, banReason: null });
    return true;
  }
  invalidate(generation: number, reason: number | null = null, data: unknown = null) {
    if (!this.current(generation)) return;
    this.begin();
    const banReason =
      data && typeof data === 'object' && 'reason' in data && typeof data.reason === 'string'
        ? data.reason
        : null;
    this.store.setState({ status: 'anonymous', reason, banReason });
  }
  unavailable(generation: number) {
    if (!this.current(generation)) return;
    // Known identity is retained during dependency outages; no new authenticated state is inferred.
    if (!this.store.getState().user) this.store.setState({ status: 'unavailable' });
  }
}
export class StaleResponseError extends Error {
  constructor() {
    super('Response belongs to an earlier login');
    this.name = 'StaleResponseError';
  }
}

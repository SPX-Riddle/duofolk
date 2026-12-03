import type { Profile } from '../shared/protocol/common';
export const alice: Profile = {
  id: '1',
  type: 'human',
  nickname: 'Alice',
  language: 'en',
};
export const bob: Profile = {
  id: '2',
  type: 'human',
  nickname: 'Bob',
  language: 'zh-CN',
};
export function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((yes, no) => {
    resolve = yes;
    reject = no;
  });
  return { promise, resolve, reject };
}
export const envelope = (data: unknown, code = 200) => ({
  code,
  message: 'ok',
  data,
  traceId: 'test',
});
/** Answers the friend list that display names load, and passes every other request to `rest`. */
export const withFriends =
  <O>(rest: (path: string, options?: O) => Promise<unknown>, items: unknown[] = []) =>
  async (path: string, options?: O) =>
    path.includes('/friends?') ? { items, nextCursor: null } : rest(path, options);

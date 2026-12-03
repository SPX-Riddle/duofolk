const upgradeReloadKey = 'duofolk.upgradeReload';

/**
 * A page older than the release the server runs reloads at once, whatever changed, and drops anything
 * unsent. One reload a minute keeps a half-finished rollout, where the server still
 * serves the old page, from reloading in a loop; the banner then stays.
 */
export function reloadForUpgrade(storage: Storage = window.sessionStorage, now = Date.now()) {
  if (now - Number(storage.getItem(upgradeReloadKey) ?? 0) < 60_000) return false;
  storage.setItem(upgradeReloadKey, String(now));
  window.location.reload();
  return true;
}

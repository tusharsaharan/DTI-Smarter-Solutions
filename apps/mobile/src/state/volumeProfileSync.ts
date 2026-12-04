import { getAttuneNative } from '../../modules/attune-native';
import { encodeVolumeProfiles } from './volumeProfiles';
import { getState, subscribe } from './store';

let active: (() => void) | null = null;

/**
 * Mirrors the JS profile list into the native config store so Kotlin resolves the same data.
 * Configuration only: never changes the ringer, samples audio or schedules work.
 * Safe before hydration and when native is absent (Expo Go, web).
 */
export function startVolumeProfileSync(): () => void {
  if (active) return active;

  let disposed = false;
  let inFlight = false;
  let lastSent: string | null = null;

  const push = () => {
    if (disposed || inFlight) return;
    const native = getAttuneNative();
    if (!native || !getState().hydrated) return;
    // An OTA JS update can run before the new native method ships; never throw in that window.
    if (typeof native.syncVolumeProfiles !== 'function') return;
    const payload = encodeVolumeProfiles(getState().volumeProfiles);
    if (payload === lastSent) return;
    inFlight = true;
    Promise.resolve()
      .then(() => native.syncVolumeProfiles(payload))
      .then((result) => {
        if (result?.ok) lastSent = payload;
      })
      .catch(() => {
        // Native unavailable or busy: keep the old payload so the next change retries.
      })
      .finally(() => {
        inFlight = false;
        if (disposed) return;
        const latest = encodeVolumeProfiles(getState().volumeProfiles);
        if (latest !== payload && latest !== lastSent) push();
      });
  };

  const unsubscribe = subscribe(push);
  const stop = () => {
    disposed = true;
    unsubscribe();
    if (active === stop) active = null;
  };
  active = stop;
  push();
  return stop;
}

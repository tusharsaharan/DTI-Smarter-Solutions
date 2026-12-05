import { getAttuneNative } from '../../modules/attune-native';
import { mapFocusStatus } from './focusContract';
import { setState } from './store';

/** Refresh only verified Android state. Never turn an estimate into a system action. */
export async function refreshFocusState(): Promise<void> {
  const native = getAttuneNative();
  if (!native) return;
  const raw = await native.getFocusStatus();
  const focus = mapFocusStatus(raw);
  if (!focus) return;
  // Older development APKs still expose the Android filter on the general snapshot only.
  const legacyFilter = 'dndFilter' in raw ? null : (await native.getStatusSnapshot()).dndFilter;
  const filter = focus.dndFilter ?? (typeof legacyFilter === 'number' ? legacyFilter : null);
  setState((state) => ({
    focus,
    dndActive: filter === null ? state.dndActive : [2, 3, 4].includes(filter),
    features: { ...state.features, focus: { ...state.features.focus, enabled: focus.enabled,
      headline: focus.reason, mode: focus.enabled ? 'reduced' : 'off' } },
  }));
}

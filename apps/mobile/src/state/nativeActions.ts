import type { FeatureKey } from '@attune/design-tokens';
import { getAttuneNative } from '../../modules/attune-native';
import { getState, setState } from './store';

/** Keep platform actions in one place so screens never silently pretend a local toggle changed Android. */
export async function syncNativeFeature(feature: FeatureKey, enabled: boolean): Promise<boolean> {
  const native = getAttuneNative();
  if (!native) return false;

  if (feature === 'attention') {
    return enabled ? native.startService('attention') : native.stopService('attention');
  }
  if (feature === 'volume') {
    if (!enabled) return native.stopService('ambient');
    // After a denial, leave microphone settings to the user's explicit action.
    const { requestMicrophone } = await import('./permissionInfo');
    const permission = getState().permissions.microphone === 'denied' ? 'denied' : await requestMicrophone(false);
    setState((state) => ({
      permissions: { ...state.permissions, microphone: permission === 'granted' ? 'granted' : 'denied' },
    }));
    return native.startService(permission === 'granted' ? 'ambient' : 'ambient_context');
  }
  if (feature === 'notify') {
    // Android controls listener access in Settings. This native gate lets the user turn Attune's
    // adaptation off without revoking the system-level listener permission.
    const configured = await native.setNotificationAdaptationEnabled(enabled);
    if (!enabled) return configured;
    const started = configured && (await native.startService('notification'));
    if (!started) await native.setNotificationAdaptationEnabled(false);
    return started;
  }
  if (feature === 'focus') {
    const focus = getState().focus;
    // Enabling prediction is NOT enabling DND. Native code owns the visible countdown,
    // fresh revalidation, cancellation and automatic session restoration.
    return native.configureFocus(enabled, focus?.allowPrioritySenders ?? true, focus?.allowRepeatCallers ?? true);
  }
  // Keyboard selection is deliberately user-mediated through Android settings.
  return true;
}

export async function toggleFeature(feature: FeatureKey, enabled: boolean): Promise<boolean> {
  let nativeReady = false;
  try {
    nativeReady = await syncNativeFeature(feature, enabled);
  } catch {
    nativeReady = false;
  }
  if (!nativeReady) return false;
  setState((state) => ({
    ...(feature === 'attention' && !enabled ? { attentionLive: null } : {}),
    features: {
      ...state.features,
      [feature]: { ...state.features[feature], enabled, mode: enabled ? state.features[feature].mode : 'off' },
    },
  }));
  return nativeReady;
}

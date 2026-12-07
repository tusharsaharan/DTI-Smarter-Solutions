import { Linking, PermissionsAndroid, Platform } from 'react-native';
import type { FeatureKey } from '@attune/design-tokens';
import { getAttuneNative } from '../../modules/attune-native';
import type { PermissionKey } from './types';

export interface PermissionInfo {
  key: PermissionKey;
  title: string;
  why: string;
  powers: FeatureKey[];
  optional?: boolean;
  /** Android settings action that opens the right screen. Null = the app's own settings page. */
  intent: string | null;
}

/** Permissions shown in onboarding and the You tab. Order is the order they are asked. */
export const permissionList: PermissionInfo[] = [
  {
    key: 'notificationAccess',
    title: 'Notification access',
    why: 'So Attune can read incoming messages on this phone and rank them. Nothing leaves the device.',
    powers: ['notify', 'focus'],
    intent: 'android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS',
  },
  {
    key: 'postNotifications',
    title: 'Post notifications',
    why: 'So Attune can show a priority alert or a quiet digest after it ranks a real notification.',
    powers: ['notify'],
    intent: null,
  },
  {
    key: 'dndPolicy',
    title: 'Do Not Disturb access',
    why: 'So Smart Focus can switch Do Not Disturb on and off for you at the right moments.',
    powers: ['focus'],
    intent: 'android.settings.NOTIFICATION_POLICY_ACCESS_SETTINGS',
  },
  {
    key: 'usageAccess',
    title: 'Usage access',
    why: 'To read which apps were on screen and for how long, the baseline for true screen time.',
    powers: ['attention', 'focus'],
    intent: 'android.settings.USAGE_ACCESS_SETTINGS',
  },
  {
    key: 'activityRecognition',
    title: 'Activity',
    why: 'To tell whether you are still, walking or travelling, so interruptions fit the moment.',
    powers: ['focus', 'attention'],
    intent: null,
  },
  {
    key: 'calendar',
    title: 'Calendar',
    why: 'To know when you are in a class, viva or meeting. Event titles stay on this phone.',
    powers: ['focus'],
    intent: null,
  },
  {
    key: 'location',
    title: 'Location',
    why: 'To recognise the campus you save. A matching saved Wi-Fi network can help when Android provides it.',
    powers: ['focus', 'volume'],
    intent: null,
  },
  {
    key: 'microphone',
    title: 'Microphone',
    why: 'To measure room loudness for one second at a time. Audio is never recorded or stored.',
    powers: ['volume'],
    intent: null,
  },
  {
    key: 'camera',
    title: 'Camera',
    why: 'Optional on-device eye and head-direction checks while True Screen Time is enabled. Without camera access, motion sensors and recent interactions provide estimates, not gaze measurements.',
    powers: ['attention'],
    optional: true,
    intent: null,
  },
  {
    key: 'batteryExemption',
    title: 'Battery optimisation',
    why: 'So Android does not stop Attune in the background. It is duty-cycled to stay light.',
    powers: ['notify', 'focus', 'attention', 'volume'],
    intent: 'android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS',
  },
  {
    key: 'keyboardEnabled',
    title: 'Keyboard',
    why: 'To turn on the Attune keyboard in Android, then choose it when you type.',
    powers: ['keyboard'],
    intent: 'android.settings.INPUT_METHOD_SETTINGS',
  },
];

/**
 * Asks for Android's runtime microphone permission only when the user explicitly turns Ambient
 * Volume on. After a permanent denial Android stops showing the dialog, so we open Attune's
 * settings instead of silently failing or asking again on every toggle.
 */
export async function requestMicrophone(openSettingsOnDenial = true): Promise<'granted' | 'denied' | 'settings'> {
  const native = getAttuneNative();
  const openSettings = async () => {
    try {
      if (native && (await native.openSettings('microphone'))) return;
    } catch {}
    await Linking.openSettings().catch(() => {});
  };
  if (Platform.OS !== 'android') return 'denied';
  try {
    const result = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.RECORD_AUDIO);
    if (result === PermissionsAndroid.RESULTS.GRANTED) return 'granted';
    if (result === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN) {
      if (openSettingsOnDenial) await openSettings();
      return 'settings';
    }
    return 'denied';
  } catch {
    if (openSettingsOnDenial) await openSettings();
    return 'settings';
  }
}

/**
 * Android 13+ shows the real runtime dialog for posting notifications. If the user already chose
 * "Don't allow" twice, Android stops showing it, so we open Attune's notification settings instead.
 */
export async function requestPostNotifications(): Promise<'granted' | 'denied' | 'settings'> {
  const native = getAttuneNative();
  const openSettings = async () => {
    try {
      if (native && (await native.openSettings('app_notifications'))) return;
    } catch {}
    await Linking.openSettings().catch(() => {});
  };
  if (Platform.OS !== 'android') return 'denied';
  if (typeof Platform.Version === 'number' && Platform.Version < 33) {
    await openSettings();
    return 'settings';
  }
  try {
    const result = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
    if (result === PermissionsAndroid.RESULTS.GRANTED) return 'granted';
    if (result === PermissionsAndroid.RESULTS.NEVER_ASK_AGAIN) {
      await openSettings();
      return 'settings';
    }
    return 'denied';
  } catch {
    await openSettings();
    return 'settings';
  }
}

/** Opens the right Android settings screen. Never throws; never claims the permission was granted. */
export async function openPermissionSettings(info: PermissionInfo): Promise<void> {
  if (info.key === 'postNotifications') {
    await requestPostNotifications();
    return;
  }
  if (info.key === 'microphone') {
    await requestMicrophone();
    return;
  }
  try {
    if (info.intent) {
      await Linking.sendIntent(info.intent);
      return;
    }
  } catch {
    // fall through to app settings
  }
  try {
    await Linking.openSettings();
  } catch {
    // nothing else we can do
  }
}

import { AppState, type AppStateStatus } from 'react-native';
import type { FeatureKey } from '@attune/design-tokens';
import {
  getAttuneNative,
  type AmbientSampleEvent,
  type NativeInboxEntry,
  type NativeNotificationHealth,
  type NativePerson,
  type NotificationRankedEvent,
} from '../../modules/attune-native';
import { getState, setState } from './store';
import { normalizeEnvironment, normalizeRingVolume } from './nativeContract';
import { applyRankedEvent, mapHealth, mapPerson, mergeNotifications } from './notifyMapping';
import type {
  AttentionDay,
  ContextSnapshot,
  FeatureMode,
  FeatureStatus,
  PermissionKey,
  PermissionStatus,
  VolumeSample,
} from './types';

type JsonMap = Record<string, unknown>;
type NativeSubscription = { remove: () => void };

const FEATURE_KEYS: FeatureKey[] = ['notify', 'keyboard', 'focus', 'attention', 'volume'];
const PERMISSION_KEYS: PermissionKey[] = [
  'notificationAccess',
  'postNotifications',
  'dndPolicy',
  'usageAccess',
  'activityRecognition',
  'calendar',
  'location',
  'camera',
  'microphone',
  'batteryExemption',
  'keyboardEnabled',
];

const asMap = (value: unknown): JsonMap => (value && typeof value === 'object' ? (value as JsonMap) : {});
const asBoolean = (value: unknown): boolean | undefined => (typeof value === 'boolean' ? value : undefined);
const asNumber = (value: unknown): number | undefined => (typeof value === 'number' && Number.isFinite(value) ? value : undefined);
const asString = (value: unknown): string | undefined => (typeof value === 'string' && value.length > 0 ? value : undefined);
const asStringArray = (value: unknown): string[] => (Array.isArray(value) ? value.filter((v): v is string => typeof v === 'string') : []);

function permissionStatus(value: unknown): PermissionStatus | undefined {
  const bool = asBoolean(value);
  return bool === undefined ? undefined : bool ? 'granted' : 'denied';
}

function readPermission(snapshot: JsonMap, key: PermissionKey): PermissionStatus | undefined {
  const nested = asMap(snapshot.permissions);
  const nativeKeys: Record<PermissionKey, string> = {
    notificationAccess: 'notificationAccess',
    postNotifications: 'postNotifications',
    dndPolicy: 'dndPolicy',
    usageAccess: 'usageAccess',
    activityRecognition: 'activityRecognition',
    calendar: 'calendar',
    location: 'location',
    camera: 'camera',
    microphone: 'microphone',
    batteryExemption: 'batteryExemption',
    keyboardEnabled: 'keyboardEnabled',
  };
  const directFallback: Partial<Record<PermissionKey, string>> = {
    notificationAccess: 'notificationAccess',
    dndPolicy: 'dndPolicyAccess',
    usageAccess: 'usageStatsAccess',
    calendar: 'calendarAccess',
    camera: 'cameraPermission',
    microphone: 'microphonePermission',
    keyboardEnabled: 'keyboardSelected',
  };
  return permissionStatus(nested[nativeKeys[key]]) ?? permissionStatus(snapshot[directFallback[key] ?? '']);
}

export function mapPermissionTruth(snapshot: JsonMap, previous: Record<PermissionKey, PermissionStatus>): Record<PermissionKey, PermissionStatus> {
  return Object.fromEntries(
    PERMISSION_KEYS.map((key) => [key, readPermission(snapshot, key) ?? previous[key] ?? 'unknown']),
  ) as Record<PermissionKey, PermissionStatus>;
}

function nativeMode(enabled: boolean, available: boolean, fallback: boolean): FeatureMode {
  if (!enabled) return 'off';
  if (available) return 'full';
  if (fallback) return 'reduced';
  return 'off';
}

export function deriveFeatureStatuses(
  snapshot: JsonMap,
  permissions: Record<PermissionKey, PermissionStatus>,
  enabled: Record<FeatureKey, boolean>,
): Record<FeatureKey, FeatureStatus> {
  const connected = asBoolean(snapshot.notificationListenerConnected) === true;
  const notifyHealth = mapHealth(asMap(snapshot.notificationHealth) as unknown as NativeNotificationHealth);
  const priorityBlocked = notifyHealth?.issues.includes('priority_channel_blocked') ?? false;
  const appNotificationsBlocked = notifyHealth?.issues.includes('app_notifications_blocked') ?? false;
  const camera = asMap(snapshot.camera);
  const ambient = asMap(snapshot.ambient);
  const usage = asMap(snapshot.usageWindow);
  const usageReady = permissions.usageAccess === 'granted';
  const micReady = permissions.microphone === 'granted';
  const notifyAccessReady = permissions.notificationAccess === 'granted';
  const postReady = permissions.postNotifications !== 'denied';
  const notifyReady = notifyAccessReady && connected && postReady;
  const dndReady = permissions.dndPolicy === 'granted';
  const keyboardReady = permissions.keyboardEnabled === 'granted';
  const cameraRunning = asBoolean(camera.running) === true;
  const ambientRunning = asBoolean(ambient.running) === true;
  const usageForeground = asNumber(usage.foregroundMs) ?? 0;
  const contextStatus = asMap(snapshot.context);
  const contextAvailable = snapshot.calendarBusy === true || asString(snapshot.foregroundPackage) !== undefined || contextStatus.foregroundAppAvailable === true;

  return {
    notify: {
      key: 'notify',
      enabled: enabled.notify,
      mode: nativeMode(enabled.notify, notifyReady, false),
      headline: !notifyAccessReady
        ? 'Notification access is required'
        : !postReady
          ? 'Allow Attune to post priority alerts'
          : !connected
            ? 'Access granted · waiting for listener'
            : appNotificationsBlocked
              ? "Attune's notifications are turned off"
              : priorityBlocked
                ? 'Priority channel is blocked in settings'
                : 'Listening for real notifications',
      missing: !notifyAccessReady
        ? ['notificationAccess']
        : permissions.postNotifications === 'denied'
          ? ['postNotifications']
          : [],
    },
    keyboard: {
      key: 'keyboard',
      enabled: enabled.keyboard,
      mode: nativeMode(enabled.keyboard, keyboardReady, true),
      headline: keyboardReady
        ? 'Attune is the active system keyboard'
        : 'Enable Attune in Android keyboard settings',
      missing: keyboardReady ? [] : ['keyboardEnabled'],
    },
    focus: {
      key: 'focus',
      enabled: enabled.focus,
      mode: nativeMode(enabled.focus, dndReady && contextAvailable, dndReady),
      headline: !dndReady
        ? 'Do Not Disturb access is required'
        : contextAvailable
          ? 'Context-aware DND is ready'
          : 'DND ready · waiting for context signals',
      missing: dndReady ? [] : ['dndPolicy'],
    },
    attention: {
      key: 'attention',
      enabled: enabled.attention,
      mode: nativeMode(enabled.attention, false, usageReady),
      headline: !usageReady
        ? 'Usage access is required'
        : cameraRunning
          ? 'Camera frames read locally · gaze model pending'
          : usageForeground > 0
            ? 'Usage baseline active · camera optional'
            : 'Waiting for real usage on this phone',
      missing: usageReady ? [] : ['usageAccess'],
    },
    volume: {
      key: 'volume',
      enabled: enabled.volume,
      mode: nativeMode(enabled.volume, micReady && ambientRunning, false),
      headline: !micReady
        ? 'Microphone access is required for live sensing'
        : ambientRunning
          ? 'Measuring room loudness on-device'
          : 'Microphone ready · sensing is off',
      missing: micReady ? [] : ['microphone'],
    },
  };
}

export function mapAmbientSample(event: AmbientSampleEvent): VolumeSample | null {
  const db = asNumber(event.db);
  if (db === undefined) return null;
  return {
    at: asNumber(event.atMs) ?? Date.now(),
    db,
    environment: normalizeEnvironment(event.environment),
    ringVolume: normalizeRingVolume(event.ringVolume),
  };
}

function reasonLabel(reason: string): string {
  return reason.replaceAll('_', ' ').replace(/\b\w/g, (letter) => letter.toUpperCase());
}

function mapContext(snapshot: JsonMap, ambient: VolumeSample | null): ContextSnapshot | null {
  const score = asNumber(snapshot.score);
  if (score === undefined) return null;
  const status = asMap(snapshot.contextStatus);
  const reasons = asStringArray(snapshot.reasonCodes).map(reasonLabel);
  return {
    at: asNumber(snapshot.capturedAtMs) ?? Date.now(),
    place: 'unknown',
    activity: 'unknown',
    event: snapshot.calendarBusy === true ? 'Calendar event' : null,
    appCategory: asString(snapshot.foregroundPackage) ?? null,
    noiseDb: ambient?.db ?? null,
    environment: ambient?.environment ?? null,
    interruptibility: Math.max(0, Math.min(100, score)),
    reasons: reasons.length > 0 ? reasons : asStringArray(status.captureWarnings).map(reasonLabel),
  };
}

function historyRecords(value: unknown, key: string): JsonMap[] {
  const map = asMap(value);
  const records = map[key];
  return Array.isArray(records) ? records.map(asMap) : [];
}

function mapFocusEvents(records: JsonMap[]): import('./types').FocusEvent[] {
  return records
    .map((record, index) => {
      const applied = record.applied === true;
      const enabled = record.enabled === true;
      const restored = record.restored === true;
      const action: import('./types').FocusEvent['action'] = !applied
        ? 'held'
        : restored || !enabled
          ? 'dnd_off'
          : 'dnd_on';
      return {
        id: asString(record.id) ?? `native-dnd-${index}`,
        at: asNumber(record.atMs) ?? Date.now(),
        action,
        reason: asString(record.reason) ?? 'Native DND state changed',
      };
    })
    .sort((a, b) => b.at - a.at)
    .slice(0, 100);
}

function mapAttentionHistory(records: JsonMap[]): AttentionDay[] {
  return records
    .map((record) => {
      const foregroundMs = asNumber(record.foregroundMs) ?? 0;
      const source: AttentionDay['source'] = asString(record.source) === 'camera' ? 'camera' : 'usage';
      return {
        date: new Date(asNumber(record.dayStartMs) ?? Date.now()).toISOString().slice(0, 10),
        screenOnMin: Math.round(foregroundMs / 60_000),
        attendedMin: Math.round((asNumber(record.attendedMs) ?? 0) / 60_000),
        // Native history has glance duration, not a count of glance events.
        glances: 0,
        source,
        apps: [],
        hourly: Array.from({ length: 24 }, () => 0),
      };
    })
    .sort((a, b) => b.date.localeCompare(a.date));
}


function appendVolumeSample(items: VolumeSample[], sample: VolumeSample): VolumeSample[] {
  const next = items.filter((item) => item.at !== sample.at);
  return [...next, sample].sort((a, b) => a.at - b.at).slice(-240);
}

function applyNativeState(
  snapshot: JsonMap,
  interruptibility: JsonMap,
  records: NotificationRankedEvent[],
  inbox: NativeInboxEntry[] | null,
  people: NativePerson[] | null,
  ambientHistory: JsonMap[],
  dndHistory: JsonMap[] | null,
  attentionHistory: JsonMap[] | null,
) {
  const ambientMap = asMap(snapshot.ambient);
  const latestAmbient = asNumber(ambientMap.lastDb) === undefined
    ? null
    : {
        at: Date.now(),
        db: asNumber(ambientMap.lastDb) ?? 0,
        environment: normalizeEnvironment(ambientMap.environment),
        ringVolume: normalizeRingVolume(ambientMap.ringVolume),
      };
  setState((state) => {
    const permissions = mapPermissionTruth(snapshot, state.permissions);
    const enabled = Object.fromEntries(FEATURE_KEYS.map((key) => [key, state.features[key].enabled])) as Record<FeatureKey, boolean>;
    // The encrypted inbox is the source of truth for held/priority messages, so they stay
    // readable after the app restarts. If it could not be read, keep what is on screen.
    const notifications = inbox === null ? state.notifications : mergeNotifications(inbox, records, state.notifications);
    const context = mapContext(
      { ...interruptibility, ...asMap(snapshot) },
      latestAmbient ?? state.volume[state.volume.length - 1] ?? null,
    );
    const nativeAmbient = ambientHistory
      .map((record) => mapAmbientSample({
        atMs: asNumber(record.atMs),
        db: asNumber(record.db) ?? NaN,
        applied: record.applied === true,
        targetVolume: asNumber(record.targetVolume) ?? 0,
        reason: asString(record.reason) ?? '',
        ringVolume: asNumber(record.ringVolume),
        environment: asString(record.environment),
      }))
      .filter((sample): sample is VolumeSample => sample !== null);
    return {
      permissions,
      features: deriveFeatureStatuses({ ...snapshot, ...interruptibility }, permissions, enabled),
      context,
      notifications,
      notifyPeople: people === null ? state.notifyPeople : people.map(mapPerson),
      notifyHealth: mapHealth(asMap(snapshot.notificationHealth) as unknown as NativeNotificationHealth) ?? state.notifyHealth,
      keyboard: (() => {
        const keyboard = asMap(snapshot.keyboard);
        if (Object.keys(keyboard).length === 0) return state.keyboard;
        const federated = asMap(keyboard.federated);
        return {
          wordsLearned: asNumber(keyboard.wordsLearned) ?? 0,
          correctionsAvoided: asNumber(keyboard.correctionsAvoided) ?? 0,
          keystrokesSaved: asNumber(keyboard.keystrokesSaved) ?? 0,
          languageMix: { english: 0, hinglish: 0, other: 0 },
          federated: {
            joined: asBoolean(federated.joined) ?? false,
            rounds: asNumber(federated.rounds) ?? 0,
            modelVersion: asString(federated.modelVersion) ?? null,
            lastSync: asNumber(federated.lastSync) ?? null,
            epsilon: asNumber(federated.epsilon) ?? null,
          },
        };
      })(),
      dndActive: [2, 3].includes(asNumber(snapshot.dndFilter) ?? -1),
      focusLog: dndHistory === null ? state.focusLog : mapFocusEvents(dndHistory),
      attention: attentionHistory === null ? state.attention : mapAttentionHistory(attentionHistory),
      volume: nativeAmbient.length > 0
        ? nativeAmbient.reduce(appendVolumeSample, state.volume)
        : latestAmbient
          ? appendVolumeSample(state.volume, latestAmbient)
          : state.volume,
    };
  });
}

/** Re-reads only Priority Inbox state (inbox, records, people, health) after a native change. */
export async function refreshNotifications(): Promise<void> {
  const native = getAttuneNative();
  if (!native) return;
  const [inboxResult, recordsResult, peopleResult, healthResult] = await Promise.allSettled([
    native.getInbox(300),
    native.getNotificationRecords(200),
    native.getPeople(),
    native.getNotificationHealth(),
  ]);
  setState((state) => ({
    notifications:
      inboxResult.status === 'fulfilled'
        ? mergeNotifications(inboxResult.value, recordsResult.status === 'fulfilled' ? recordsResult.value : [], state.notifications)
        : state.notifications,
    notifyPeople: peopleResult.status === 'fulfilled' ? peopleResult.value.map(mapPerson) : state.notifyPeople,
    notifyHealth: healthResult.status === 'fulfilled' ? (mapHealth(healthResult.value) ?? state.notifyHealth) : state.notifyHealth,
  }));
}

export function startNativeHydration(): () => void {
  const native = getAttuneNative();
  if (!native) return () => {};

  let disposed = false;
  const subscriptions: NativeSubscription[] = [];
  const refresh = async () => {
    if (disposed) return;
    const [statusResult, contextResult, recordsResult, inboxResult, peopleResult, ambientResult, dndResult, attentionResult] =
      await Promise.allSettled([
        native.getStatusSnapshot(),
        native.getInterruptibility(),
        native.getNotificationRecords(200),
        native.getInbox(300),
        native.getPeople(),
        native.getAmbientHistory(240),
        native.getHistory('dnd', 100),
        native.getHistory('attention', 90),
      ]);
    if (disposed) return;
    const status = statusResult.status === 'fulfilled' ? asMap(statusResult.value) : {};
    const context = contextResult.status === 'fulfilled' ? asMap(contextResult.value) : {};
    const records = recordsResult.status === 'fulfilled' ? recordsResult.value : [];
    const inbox = inboxResult.status === 'fulfilled' ? inboxResult.value : null;
    const people = peopleResult.status === 'fulfilled' ? peopleResult.value : null;
    const ambientHistory = ambientResult.status === 'fulfilled' ? ambientResult.value : [];
    const dndHistory = dndResult.status === 'fulfilled' ? historyRecords(dndResult.value, 'records') : null;
    const attentionHistory = attentionResult.status === 'fulfilled' ? historyRecords(attentionResult.value, 'records') : null;
    applyNativeState(status, context, records, inbox, people, ambientHistory, dndHistory, attentionHistory);
    const focusEnabled = getState().features.focus.enabled;
    if (focusEnabled && context.shouldSuppress === true) {
      void native.applyDnd(true, true, true);
    }
  };

  subscriptions.push(native.addListener('onNotificationRanked', (event) => {
    setState((state) => ({ notifications: applyRankedEvent(state.notifications, event) }));
  }));
  subscriptions.push(native.addListener('onInboxChanged', () => {
    void refreshNotifications();
  }));
  subscriptions.push(native.addListener('onAmbientSample', (event) => {
    const sample = mapAmbientSample(event);
    if (!sample) return;
    setState((state) => ({ volume: appendVolumeSample(state.volume, sample) }));
  }));
  subscriptions.push(native.addListener('onNativeStatusChanged', () => {
    void refresh();
  }));

  const appStateListener = AppState.addEventListener('change', (next: AppStateStatus) => {
    if (next === 'active') void refresh();
  });
  void refresh();

  return () => {
    disposed = true;
    subscriptions.forEach((subscription) => subscription.remove());
    appStateListener.remove();
  };
}

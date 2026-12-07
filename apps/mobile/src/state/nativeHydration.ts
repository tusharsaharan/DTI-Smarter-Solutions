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
import { readContextEvidence } from '../../modules/attune-native/contextEvidence';
import { getState, setState } from './store';
import { normalizeEnvironment, normalizeRingVolume } from './nativeContract';
import { applyRankedEvent, mapHealth, mapPerson, mergeNotifications } from './notifyMapping';
import { expireAttentionLive, mapAttentionHistory, mapAttentionLive, withAttentionDisplayGrace } from './attentionContract';
import { restoreAttentionSensing } from './attentionActions';
import { mapFocusStatus } from './focusContract';
import type {
  AttentionLiveStatus,
  ContextSnapshot,
  FeatureMode,
  FeatureStatus,
  PermissionKey,
  PermissionStatus,
  VolumeSample,
} from './types';

type JsonMap = Record<string, unknown>;
type NativeSubscription = { remove: () => void };

// A slower snapshot must not overwrite a newer inbox event or data refresh.
let inboxReadGeneration = 0;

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

function deriveAttentionStatus(
  snapshot: JsonMap,
  permissions: Record<PermissionKey, PermissionStatus>,
  enabled: boolean,
  live = mapAttentionLive(asMap(snapshot.attention)),
): FeatureStatus {
  const usageReady = permissions.usageAccess === 'granted';
  const cameraRunning = asMap(snapshot.camera).running === true;
  const sensorsRunning = asMap(snapshot.attentionSensors).running === true;
  const knownGaze = live.source === 'camera' && live.confidence > 0 &&
    ['Likely looking at screen', 'Likely looking away'].includes(live.label);
  const source = live.source === 'camera' ? 'camera' : live.source === 'sensors' ? 'sensor estimate' : 'usage baseline';
  return {
    key: 'attention', enabled,
    mode: nativeMode(enabled, usageReady && cameraRunning && knownGaze, usageReady || sensorsRunning),
    headline: !enabled ? 'True Screen Time is off' : !usageReady ? 'Usage access is required'
      : cameraRunning || sensorsRunning ? `${live.label} · ${source}`
        : (asNumber(asMap(snapshot.usageWindow).foregroundMs) ?? 0) > 0 ? 'Usage baseline active · camera optional'
          : 'Waiting for real usage on this phone',
    missing: usageReady ? [] : ['usageAccess'],
  };
}

export function deriveFeatureStatuses(
  snapshot: JsonMap,
  permissions: Record<PermissionKey, PermissionStatus>,
  enabled: Record<FeatureKey, boolean>,
): Record<FeatureKey, FeatureStatus> {
  const connected = asBoolean(snapshot.notificationListenerConnected) === true;
  const nativeNotifyHealth = asMap(snapshot.notificationHealth);
  const notifyHealth = mapHealth(nativeNotifyHealth as unknown as NativeNotificationHealth);
  const notifyEnabled = asBoolean(nativeNotifyHealth.adaptationEnabled) ?? enabled.notify;
  const priorityBlocked = notifyHealth?.issues.includes('priority_channel_blocked') ?? false;
  const appNotificationsBlocked = notifyHealth?.issues.includes('app_notifications_blocked') ?? false;
  const ambient = asMap(snapshot.ambient);
  const micReady = permissions.microphone === 'granted';
  const notifyAccessReady = permissions.notificationAccess === 'granted';
  const postReady = permissions.postNotifications !== 'denied';
  const notifyReady = notifyAccessReady && connected && postReady;
  const dndReady = permissions.dndPolicy === 'granted';
  const focus = mapFocusStatus(snapshot.focus);
  const keyboardReady = permissions.keyboardEnabled === 'granted';
  const ambientRunning = asBoolean(ambient.running) === true;
  const ambientContext = asMap(snapshot.ambientProfiles);
  const contextMode = ambientContext.contextModeActive === true;
  const contextResult = asString(ambientContext.contextLastResult) ?? '';
  const contextStatus = asMap(snapshot.context);
  const contextAvailable = snapshot.calendarBusy === true || asString(snapshot.foregroundPackage) !== undefined || contextStatus.foregroundAppAvailable === true;

  return {
    notify: {
      key: 'notify',
      enabled: notifyEnabled,
      mode: nativeMode(notifyEnabled, notifyReady && !priorityBlocked && !appNotificationsBlocked &&
        asMap(snapshot.notificationSemantics).state === 'ready', notifyReady),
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
                : asMap(snapshot.notificationSemantics).state === 'ready'
              ? 'On-device meaning and context ranking active'
              : asMap(snapshot.notificationSemantics).state === 'unavailable'
                ? `Context rules active · meaning model failed to load (${String(asMap(snapshot.notificationSemantics).error ?? 'unknown').replaceAll('_', ' ')})`
                : asMap(snapshot.notificationSemantics).state === 'loading'
                  ? 'Context rules active · meaning model loading'
                  : 'Context rules active · meaning model not loaded yet',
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
      mode: nativeMode(enabled.focus, dndReady && postReady && !!focus &&
        (focus.entries.length > 0 || focus.feedbackSamples > 0 || contextAvailable), dndReady),
      headline: !dndReady
        ? 'Do Not Disturb access is required'
        : permissions.postNotifications === 'denied'
          ? 'Allow notifications to show the countdown'
          : focus?.reason ?? 'Upload your timetable to learn busy times',
      missing: !dndReady ? ['dndPolicy'] : permissions.postNotifications === 'denied' ? ['postNotifications'] : [],
    },
    attention: deriveAttentionStatus(snapshot, permissions, enabled.attention),
    volume: {
      key: 'volume',
      enabled: enabled.volume,
      mode: nativeMode(enabled.volume, micReady && ambientRunning, contextMode),
      headline: !enabled.volume ? 'Ambient Volume is off'
        : contextMode && !(micReady && ambientRunning)
          ? contextResult.includes('volume_warning_unavailable') ? 'Context Mode · warning unavailable'
            : contextResult.includes('context_volume_reduced') ? 'Context Mode · ringer lowered'
              : contextResult.includes('volume_reduction_stopped') ? 'Context Mode · reduction cancelled'
                : 'Context Mode · live noise measurement off'
        : !micReady
        ? 'Microphone access is required for live sensing'
        : ambientRunning
          ? 'Measuring room loudness on-device'
          : 'Microphone ready · sensing is off',
      missing: contextMode ? permissions.postNotifications === 'denied' ? ['postNotifications'] : []
        : micReady ? [] : ['microphone'],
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
    source: asString(event.source),
    confidence: asNumber(event.confidence) ?? null,
    reason: asString(event.reason),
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
  const evidence = readContextEvidence(snapshot.evidence) ?? readContextEvidence(status.evidence);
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
    evidence,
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
  applyAttentionSnapshot = true,
  applyInboxSnapshot = true,
) {
  const ambientMap = asMap(snapshot.ambient);
  const latestAmbient = asNumber(ambientMap.lastDb) === undefined
    ? null
    : {
        at: Date.now(),
        db: asNumber(ambientMap.lastDb) ?? 0,
        environment: normalizeEnvironment(ambientMap.environment),
        ringVolume: normalizeRingVolume(ambientMap.ringVolume),
        source: asString(ambientMap.source),
        confidence: asNumber(ambientMap.confidence) ?? null,
        reason: asString(ambientMap.lastReason),
      };
  setState((state) => {
    const permissions = mapPermissionTruth(snapshot, state.permissions);
    const focus = mapFocusStatus(snapshot.focus);
    const enabled = Object.fromEntries(FEATURE_KEYS.map((key) => [key,
      key === 'focus' && focus ? focus.enabled : state.features[key].enabled])) as Record<FeatureKey, boolean>;
    // The encrypted inbox is the source of truth for held/priority messages, so they stay
    // readable after the app restarts. If it could not be read, keep what is on screen.
    const notifications = !applyInboxSnapshot || inbox === null ? state.notifications : mergeNotifications(inbox, records, state.notifications);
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
        source: asString(record.source),
        confidence: asNumber(record.confidence),
      }))
      .filter((sample): sample is VolumeSample => sample !== null);
    return {
      permissions,
      features: {
        ...deriveFeatureStatuses({ ...snapshot, ...interruptibility }, permissions, enabled),
        ...(!applyAttentionSnapshot ? { attention: deriveAttentionStatus(snapshot, permissions, enabled.attention,
          state.attentionLive ?? mapAttentionLive({})) } : {}),
      },
      context,
      notifications,
      notifyPeople: !applyInboxSnapshot || people === null ? state.notifyPeople : people.map(mapPerson),
      notifyHealth: mapHealth(asMap(snapshot.notificationHealth) as unknown as NativeNotificationHealth) ?? state.notifyHealth,
      keyboard: (() => {
        const keyboard = asMap(snapshot.keyboard);
        if (Object.keys(keyboard).length === 0) return state.keyboard;
        const federated = asMap(keyboard.federated);
        const languageMix = asMap(keyboard.languageMix);
        return {
          wordsLearned: asNumber(keyboard.wordsLearned) ?? 0,
          correctionsAvoided: asNumber(keyboard.correctionsAvoided) ?? asNumber(keyboard.suggestionsAccepted) ?? 0,
          keystrokesSaved: asNumber(keyboard.keystrokesSaved) ?? 0,
          languageMix: {
            english: asNumber(languageMix.english) ?? 0,
            hinglish: asNumber(languageMix.hinglish) ?? 0,
            other: asNumber(languageMix.other) ?? 0,
          },
          federated: {
            joined: asBoolean(federated.joined) ?? false,
            rounds: asNumber(federated.rounds) ?? 0,
            modelVersion: asString(federated.modelVersion) ?? null,
            lastSync: asNumber(federated.lastSync) ?? null,
            epsilon: asNumber(federated.epsilon) ?? null,
          },
        };
      })(),
      dndActive: [2, 3, 4].includes(asNumber(snapshot.dndFilter) ?? -1),
      focus,
      focusLog: dndHistory === null ? state.focusLog : mapFocusEvents(dndHistory),
      attention: attentionHistory === null ? state.attention : mapAttentionHistory(attentionHistory),
      attentionLive: !enabled.attention ? null : applyAttentionSnapshot
        ? withAttentionDisplayGrace(mapAttentionLive(asMap(snapshot.attention)), state.attentionLive)
        : state.attentionLive,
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
  const generation = ++inboxReadGeneration;
  const [inboxResult, recordsResult, peopleResult, healthResult] = await Promise.allSettled([
    native.getInbox?.(300),
    native.getNotificationRecords(200),
    native.getPeople?.(),
    native.getNotificationHealth?.(),
  ]);
  if (generation !== inboxReadGeneration) return;
  setState((state) => ({
    notifications: inboxResult.status === 'fulfilled' && recordsResult.status === 'fulfilled'
      ? mergeNotifications(inboxResult.value ?? [], recordsResult.value, state.notifications)
      : state.notifications,
    notifyPeople: peopleResult.status === 'fulfilled' && peopleResult.value ? peopleResult.value.map(mapPerson) : state.notifyPeople,
    notifyHealth: healthResult.status === 'fulfilled' ? (mapHealth(healthResult.value) ?? state.notifyHealth) : state.notifyHealth,
  }));
}

export function startNativeHydration(): () => void {
  const native = getAttuneNative();
  if (!native) return () => {};

  let disposed = false;
  let refreshing = false;
  let lastAttentionRefresh = 0;
  let restoreOnForeground = true;
  let attentionEventGeneration = 0;
  let attentionExpiry: ReturnType<typeof setTimeout> | undefined;
  const subscriptions: NativeSubscription[] = [];
  const armAttentionExpiry = () => {
    if (attentionExpiry !== undefined) clearTimeout(attentionExpiry);
    const current = getState().attentionLive;
    const deadlines = [current?.validUntilMs, current?.motionValidUntilMs, current?.lookingGraceUntilMs,
      current?.motionEstimate?.validUntilMs]
      .filter((value): value is number => value !== undefined);
    if (deadlines.length === 0 || disposed) return;
    const deadline = Math.min(...deadlines);
    attentionExpiry = setTimeout(() => {
      if (disposed) return;
      setState((state) => {
        const live = state.attentionLive ? expireAttentionLive(state.attentionLive) : null;
        if (live === state.attentionLive) return {};
        return {
          attentionLive: live,
          features: live?.label === state.attentionLive?.label ? state.features
            : { ...state.features, attention: { ...state.features.attention,
              mode: state.features.attention.mode === 'full' ? 'reduced' : state.features.attention.mode,
              headline: 'Waiting for a fresh attention reading',
            } },
        };
      });
      armAttentionExpiry();
    }, Math.max(0, deadline - Date.now()) + 1);
  };
  const refresh = async () => {
    if (disposed || refreshing) return;
    refreshing = true;
    const attentionGeneration = attentionEventGeneration;
    const inboxGeneration = ++inboxReadGeneration;
    const [statusResult, contextResult, recordsResult, inboxResult, peopleResult, ambientResult, dndResult, attentionResult] = await Promise.allSettled([
      native.getStatusSnapshot(),
      native.getInterruptibility(),
      native.getNotificationRecords(100),
      native.getInbox?.(200),
      native.getPeople?.(),
      native.getAmbientHistory(240),
      native.getHistory('dnd', 100),
      native.getHistory('attention', 90),
    ]);
    if (disposed) { refreshing = false; return; }
    let status = statusResult.status === 'fulfilled' ? asMap(statusResult.value) : {};
    if (restoreOnForeground && statusResult.status === 'fulfilled' && AppState.currentState === 'active') {
      restoreOnForeground = false;
      const restarted = await restoreAttentionSensing({
        enabled: getState().features.attention.enabled,
        foreground: AppState.currentState === 'active',
        sensorsRunning: asMap(status.attentionSensors).running === true,
        cameraRunning: asMap(status.camera).running === true,
        cameraGranted: readPermission(status, 'camera') === 'granted',
      }, () => native.startService('attention'));
      if (restarted) {
        if (!getState().features.attention.enabled) await native.stopService('attention').catch(() => false);
        if (!disposed) status = await native.getStatusSnapshot().then(asMap).catch(() => status);
      }
    }
    refreshing = false;
    if (disposed) return;
    const context = contextResult.status === 'fulfilled' ? asMap(contextResult.value) : {};
    const records = recordsResult.status === 'fulfilled' ? recordsResult.value : [];
    const inbox = inboxResult.status === 'fulfilled' && recordsResult.status === 'fulfilled' ? inboxResult.value ?? [] : null;
    const people = peopleResult.status === 'fulfilled' ? peopleResult.value ?? null : null;
    const ambientHistory = ambientResult.status === 'fulfilled' ? ambientResult.value : [];
    const dndHistory = dndResult.status === 'fulfilled' ? historyRecords(dndResult.value, 'records') : null;
    const attentionHistory = attentionResult.status === 'fulfilled' ? historyRecords(attentionResult.value, 'records') : null;
    applyNativeState(status, context, records, inbox, people, ambientHistory, dndHistory, attentionHistory,
      attentionGeneration === attentionEventGeneration, inboxGeneration === inboxReadGeneration);
    armAttentionExpiry();
  };

  subscriptions.push(native.addListener('onNotificationRanked', (event) => {
    inboxReadGeneration += 1;
    setState((state) => ({ notifications: applyRankedEvent(state.notifications, event) }));
  }));
  subscriptions.push(native.addListener('onInboxChanged', () => {
    void refreshNotifications();
  }));
  subscriptions.push(native.addListener('onAmbientSample', (event) => {
    const sample = mapAmbientSample(event);
    if (!sample) return;
    setState((state) => {
      const volume = appendVolumeSample(state.volume, sample);
      if (!state.features.volume.enabled) return { volume };
      // A live sample is proof the microphone path is working, so reflect it without waiting for
      // the next whole-app snapshot. A future context-only estimate must use a distinct source.
      const measured = !sample.source || sample.source.startsWith('microphone');
      const mode: FeatureMode = measured ? 'full' : 'reduced';
      return {
        volume,
        features: {
          ...state.features,
          volume: {
            ...state.features.volume,
            mode,
            headline: measured ? 'Measuring room loudness on-device' : 'Estimating from context, not live audio',
            missing: [],
          },
        },
      };
    });
  }));
  subscriptions.push(native.addListener('onNativeStatusChanged', () => {
    void refresh();
  }));
  subscriptions.push(native.addListener('onAttentionFrame', (event) => {
    attentionEventGeneration += 1;
    if (!getState().features.attention.enabled) return;
    const live: AttentionLiveStatus = mapAttentionLive(event);
    setState((state) => ({
      attentionLive: withAttentionDisplayGrace(live, state.attentionLive),
      features: { ...state.features, attention: deriveAttentionStatus({
        camera: { running: event.source === 'camera' }, attentionSensors: event.sensorStatus,
      }, state.permissions, state.features.attention.enabled, live) },
    }));
    armAttentionExpiry();
    if (Date.now() - lastAttentionRefresh >= 15_000) {
      lastAttentionRefresh = Date.now();
      void refresh();
    }
  }));

  const appStateListener = AppState.addEventListener('change', (next: AppStateStatus) => {
    if (next === 'active') {
      restoreOnForeground = true;
      // Correct a Doze-delayed profile boundary as soon as the user returns; idempotent when unchanged.
      if (typeof native.reconcileVolumeProfiles === 'function') {
        void native.reconcileVolumeProfiles().catch(() => {});
      }
      void refresh();
    }
  });
  void refresh();

  return () => {
    disposed = true;
    if (attentionExpiry !== undefined) clearTimeout(attentionExpiry);
    subscriptions.forEach((subscription) => subscription.remove());
    appStateListener.remove();
  };
}

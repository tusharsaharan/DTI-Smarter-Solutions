import { NativeModule, requireNativeModule } from 'expo-modules-core';

export * from './contextEvidence';

export type AttuneNativeStatus = Record<string, unknown>;

export type NativeExplanationLine = { code: string; label: string; points: number };

export type NativeScoreComponents = { sender: number; message: number; app: number; history: number; rule: number };

/** One message Attune took out of the shade (priority or held). Persisted encrypted on the phone. */
export type NativeInboxEntry = {
  id: string;
  notificationId: string;
  packageName: string;
  appLabel?: string | null;
  postedAtMs: number;
  messageAtMs?: number | null;
  chatName?: string | null;
  sender?: string | null;
  isGroup?: boolean;
  text: string;
  verdict: 'PRIORITY' | 'HELD' | string;
  state: 'ACTIVE' | 'OPENED' | 'REPLIED' | 'DISMISSED' | 'READ_ELSEWHERE' | string;
  score: number;
  confidence: number;
  uncertain?: boolean;
  reasonCodes: string[];
  explanation?: NativeExplanationLine[];
  components?: NativeScoreComponents | null;
  senderKey?: string | null;
  conversationKey?: string | null;
  updatedAtMs?: number;
  canReply?: boolean;
  canOpenOriginal?: boolean;
  canMarkRead?: boolean;
};

/** Derived record of a source notification (one per chat). Text is present only on live events. */
export type NotificationRankedEvent = {
  id: string;
  packageName: string;
  appLabel?: string | null;
  postedAtMs: number;
  score: number;
  baseScore: number;
  senderTier: string;
  urgencyScore: number;
  confidence?: number;
  uncertain?: boolean;
  reasonCodes: string[];
  explanation?: NativeExplanationLine[];
  feedback?: string | null;
  senderKey?: string | null;
  conversationKey?: string | null;
  sender?: string | null;
  conversation?: string | null;
  text?: string | null;
  adaptation?: string;
  adaptationReason?: string;
  hasOpenOriginalFallback?: boolean;
  semanticIntent?: string;
  semanticSource?: string;
  semanticConfidence?: number;
  latestEntryId?: string | null;
  sourceRemoved?: boolean;
  entry?: NativeInboxEntry | null;
};

export type NativePerson = {
  key: string;
  kind: 'conversation' | 'sender' | string;
  name?: string | null;
  packageName?: string | null;
  appLabel?: string | null;
  tier: string;
  rule: string;
  learnedPoints: number;
  responses: number;
  lastSeenAtMs: number;
};

export type NativeNotificationHealth = {
  accessGranted: boolean;
  listenerConnected: boolean;
  postPermission: boolean;
  appNotificationsEnabled: boolean;
  priorityChannelEnabled: boolean;
  digestChannelEnabled: boolean;
  adaptationEnabled: boolean;
  batteryExempt: boolean;
  lastConnectedAtMs?: number | null;
  lastDisconnectedAtMs?: number | null;
  lastEventAtMs?: number | null;
  issues: string[];
};

export type AmbientSampleEvent = {
  atMs?: number;
  db: number;
  applied: boolean;
  targetVolume: number;
  reason: string;
  ringVolume?: number | null;
  environment?: string | null;
  source?: string | null;
  confidence?: number | null;
  speechDetected?: boolean | null;
  protectedContext?: boolean | null;
};

export type NativeHistoryRecord = Record<string, unknown>;

export type AmbientRingerProposal = {
  id: number;
  from: number;
  to: number;
  max: number;
  endsAtMs: number | null;
};

/** Saved Ambient Volume profile, mirrored from the JS store into the native config store. */
export type NativeVolumeProfile = {
  id: string;
  name: string;
  targetVolumeFraction: number;
  enabled: boolean;
  weekdays: number[];
  startMinute: number;
  endMinute: number;
  priority: number;
};

export type NativeVolumeProfileSync = { ok: boolean; count: number; error?: string | null };

/** Read-only status of the native scheduled-profile scheduler. */
export type NativeAmbientProfileStatus = {
  armed: boolean;
  enabledProfileCount: number;
  activeProfileId: string | null;
  nextBoundaryAtMs: number | null;
  lastResult: string | null;
  lastTargetVolume: number | null;
  lastAppliedAtMs: number | null;
  ownsRingVolume: boolean;
  originalRingVolume: number | null;
  timeZone: string;
  source: string;
  confidence: number | null;
  limitations: string[];
};

export type GazeCalibrationStatus = {
  state: 'idle' | 'ready' | 'collecting' | 'finalizing' | 'review' | 'failed' | 'complete';
  step: string;
  stepIndex: number;
  stepCount: number;
  remainingMs: number;
  samples: number;
  reason: string | null;
  calibrated: boolean;
  cameraReady: boolean;
};

export type AttentionSampleEvent = {
  timestampMs: number;
  validUntilMs?: number;
  motionTimestampMs?: number;
  motionValidUntilMs?: number;
  label?: string;
  source?: string;
  confidence?: number | null;
  reason?: string;
  motion?: Record<string, unknown>;
  motionEstimate?: Record<string, unknown> | null;
  sensorStatus?: Record<string, unknown>;
  cameraReason?: string | null;
  calibrationStatus?: string;
};

type AttuneNativeEvents = {
  onNotificationRanked(event: NotificationRankedEvent): void;
  onInboxChanged(event: { atMs: number }): void;
  onAmbientSample(event: AmbientSampleEvent): void;
  onAmbientRingerCountdown(event: { proposal: AmbientRingerProposal | null }): void;
  onAttentionFrame(event: AttentionSampleEvent): void;
  onNativeStatusChanged(event: AttuneNativeStatus): void;
};

export declare class AttuneNativeModule extends NativeModule<AttuneNativeEvents> {
  getStatusSnapshot(): Promise<AttuneNativeStatus>;
  gazeCalibration(action: 'status' | 'begin' | 'collect' | 'confirm' | 'cancel' | 'delete'): Promise<GazeCalibrationStatus>;
  checkPermission(permission: string): Promise<boolean>;
  openSettings(setting: string): Promise<boolean>;
  showKeyboardPicker?(): Promise<boolean>;
  getNotificationRecords(limit?: number): Promise<NotificationRankedEvent[]>;
  reviewVisibleNotifications?(): Promise<void>;
  setAmbientCountdownAvailable?(available: boolean): Promise<void>;
  showAmbientCountdown?(id: number): Promise<void>;
  cancelAmbientCountdown?(id: number): Promise<void>;
  dismissOriginalNotification?(id: string, postedAtMs: number): Promise<boolean>;
  clearNotificationRecords(): Promise<boolean>;
  reviewVisibleNotifications?(): Promise<void>;
  dismissOriginalNotification?(id: string, postedAtMs: number): Promise<boolean>;
  deleteNotificationRecord(id: string): Promise<boolean>;
  setNotificationAdaptationEnabled(enabled: boolean): Promise<boolean>;
  /** Returns the re-scored inbox entry or record, or null if the id is unknown. */
  submitNotificationFeedback(
    id: string,
    feedback: 'MARKED_IMPORTANT' | 'MARKED_NOT_IMPORTANT' | 'OPENED' | 'REPLIED' | 'DISMISSED',
  ): Promise<NativeInboxEntry | NotificationRankedEvent | null>;
  getInbox(limit?: number): Promise<NativeInboxEntry[]>;
  /** 'opened_original' | 'opened_app' | 'unavailable' */
  openNotification(id: string): Promise<string>;
  /** 'sent' | 'unavailable' | 'failed' | 'empty' */
  replyToNotification(id: string, text: string): Promise<string>;
  markNotificationRead(id: string): Promise<boolean>;
  getPeople(): Promise<NativePerson[]>;
  setConversationTier(key: string, tier: string): Promise<NativePerson | null>;
  setConversationRule(key: string, rule: string): Promise<NativePerson | null>;
  clearNotificationLearning(): Promise<boolean>;
  getNotificationHealth(): Promise<NativeNotificationHealth>;
  clearKeyboardLearning(): Promise<boolean>;
  getKeyboardSuggestions(prefix: string, limit?: number): Promise<Array<{ token: string; count: number }>>;
  setFederatedKeyboardEnabled(enabled: boolean): Promise<boolean>;
  setFederatedKeyboardEndpoint(endpoint: string, apiKey?: string | null): Promise<boolean>;
  syncFederatedKeyboard(): Promise<Record<string, unknown>>;
  getAmbientHistory(limit?: number): Promise<NativeHistoryRecord[]>;
  getAmbientConfig(): Promise<Record<string, unknown>>;
  setAmbientTimetableOnly?(allowed: boolean): Promise<boolean>;
  setAmbientConfig(minVolumeFraction: number, maxVolumeFraction: number, leaveHeadphonesAlone: boolean): Promise<boolean>;
  clearAmbientConfig(): Promise<boolean>;
  /** Persists the canonical profile list and reconciles the native scheduler (ring stream only). */
  syncVolumeProfiles(raw: string): Promise<NativeVolumeProfileSync>;
  getVolumeProfiles(): Promise<NativeVolumeProfile[]>;
  getAmbientVolumeStatus(): Promise<NativeAmbientProfileStatus>;
  /** Re-resolves the active window and arms the next boundary; no-op when unchanged. */
  reconcileVolumeProfiles(): Promise<NativeAmbientProfileStatus>;
  getHistory(kind?: string, limit?: number): Promise<Record<string, unknown>>;
  clearAmbientHistory(): Promise<boolean>;
  clearHistory(kind?: string): Promise<boolean>;
  getInterruptibility(): Promise<Record<string, unknown>>;
  applyDnd(enabled: boolean, allowPrioritySenders?: boolean, allowRepeatCallers?: boolean): Promise<Record<string, unknown>>;
  getFocusStatus(): Promise<Record<string, unknown>>;
  configureFocus(enabled: boolean, allowPrioritySenders: boolean, allowRepeatCallers: boolean): Promise<boolean>;
  pickFocusTimetable(): Promise<Record<string, unknown>>;
  saveFocusTimetable(entries: Array<Record<string, unknown>>, validFrom: string, validUntil: string): Promise<Record<string, unknown>>;
  skipFocusPrediction(id: string): Promise<boolean>;
  clearFocusLearning(): Promise<boolean>;
  saveFocusPlace(): Promise<Record<string, unknown>>;
  clearFocusPlace(): Promise<Record<string, unknown>>;
  startService(service: string): Promise<boolean>;
  stopService(service: string): Promise<boolean>;
}

let cachedModule: AttuneNativeModule | null | undefined;

/**
 * Native-only lookup. The UI can still render honest empty/unknown states in Expo Go,
 * web builds, and unsupported platforms instead of crashing during module evaluation.
 */
export function getAttuneNative(): AttuneNativeModule | null {
  if (cachedModule !== undefined) return cachedModule;
  try {
    cachedModule = requireNativeModule<AttuneNativeModule>('AttuneNative');
  } catch {
    cachedModule = null;
  }
  return cachedModule;
}

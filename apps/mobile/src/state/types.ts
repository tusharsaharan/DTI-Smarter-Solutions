/**
 * Shapes of the data the Kotlin services will emit (Phase 2+).
 * UI reads only these types, so screens don't change when real services plug in.
 */
import type { FeatureKey } from '@attune/design-tokens';
import type { NativeContextEvidence } from '../../modules/attune-native/contextEvidence';

export type PermissionKey =
  | 'notificationAccess'
  | 'postNotifications'
  | 'dndPolicy'
  | 'usageAccess'
  | 'activityRecognition'
  | 'calendar'
  | 'location'
  | 'camera'
  | 'microphone'
  | 'batteryExemption'
  | 'keyboardEnabled';

export type PermissionStatus = 'granted' | 'denied' | 'unknown';

/** Which quality tier a feature is running in, given the permissions it has (PLAN.md §6). */
export type FeatureMode = 'full' | 'reduced' | 'minimal' | 'off';

export interface FeatureStatus {
  key: FeatureKey;
  enabled: boolean;
  mode: FeatureMode;
  /** Short live line for the Today tile, e.g. "3 held back · 1 priority". */
  headline: string;
  missing: PermissionKey[];
}

// ── Context Engine (Idea 3 backbone) ──────────────────────────────────────────
export type Place = 'home' | 'college' | 'library' | 'work' | 'transit' | 'outside' | 'unknown';
export type Activity = 'still' | 'walking' | 'running' | 'vehicle' | 'cycling' | 'unknown';

export interface ContextSnapshot {
  at: number;
  place: Place;
  activity: Activity;
  /** Current calendar event title if inside one. */
  event: string | null;
  appCategory: string | null;
  noiseDb: number | null;
  environment: NoiseEnvironment | null;
  /** 0 = do not interrupt, 100 = fully available. */
  interruptibility: number;
  reasons: string[];
  /**
   * Additive per-signal availability evidence from native. Absent/null when the native build
   * predates the evidence surface or the payload is malformed; never fabricated on the JS side.
   */
  evidence?: NativeContextEvidence | null;
}

// ── 1 · Priority Inbox ────────────────────────────────────────────────────────
export type SenderTier = 'family' | 'close' | 'class' | 'work' | 'unknown';
export type ChatRule = 'auto' | 'always_priority' | 'quiet';
export type InboxState = 'active' | 'opened' | 'replied' | 'dismissed' | 'read_elsewhere';

/** One line of "why": a generic label (never message text) and the points it added or removed. */
export interface ExplanationLine {
  code: string;
  label: string;
  points: number;
}

export interface ScoreComponents {
  sender: number;
  message: number;
  app: number;
  history: number;
  rule: number;
}

export interface RankedNotification {
  /** Inbox entry id for held/priority messages; the record id for notifications left in place. */
  id: string;
  /** The source notification (one per chat) this message belongs to. */
  notificationId: string;
  app: string;
  appPackage: string;
  sender: string;
  conversation: string | null;
  isGroup: boolean;
  /** Null when the text was deliberately not kept (left in the shade, after an app restart). */
  text: string | null;
  postedAt: number;
  score: number; // 0..1
  tier: SenderTier;
  urgency: number; // 0..1 from the message signals
  verdict: 'priority' | 'digest' | 'original';
  state: InboxState;
  reasons: string[];
  meaning?: { intent: string; source: string; confidence: number };
  explanation: ExplanationLine[];
  confidence: number; // 0..1
  uncertain: boolean;
  components: ScoreComponents | null;
  conversationKey: string | null;
  senderKey: string | null;
  canReply: boolean;
  canOpenOriginal: boolean;
  canMarkRead: boolean;
  adaptationReason: string | null;
}

/** A chat or person Attune has seen, with the user's explicit tag/rule and what it learned. */
export interface NotifyPerson {
  key: string;
  kind: 'conversation' | 'sender';
  name: string;
  app: string | null;
  tier: SenderTier;
  rule: ChatRule;
  learnedPoints: number;
  responses: number;
  lastSeenAt: number;
}

export interface NotifyHealth {
  accessGranted: boolean;
  listenerConnected: boolean;
  postPermission: boolean;
  appNotificationsEnabled: boolean;
  priorityChannelEnabled: boolean;
  digestChannelEnabled: boolean;
  adaptationEnabled: boolean;
  batteryExempt: boolean;
  lastConnectedAt: number | null;
  lastEventAt: number | null;
  issues: string[];
}

// ── 2 · Keyboard ──────────────────────────────────────────────────────────────
export interface KeyboardStats {
  wordsLearned: number;
  correctionsAvoided: number;
  keystrokesSaved: number;
  languageMix: { english: number; hinglish: number; other: number };
  federated: { joined: boolean; rounds: number; modelVersion: string | null; lastSync: number | null; epsilon: number | null };
}

// ── 3 · Smart Focus ───────────────────────────────────────────────────────────
export interface FocusEvent {
  id: string;
  at: number;
  action: 'dnd_on' | 'dnd_off' | 'let_through' | 'held';
  reason: string;
}

// ── 4 · True Screen Time ──────────────────────────────────────────────────────
export interface AppAttention {
  appPackage: string;
  app: string;
  screenOnMin: number;
  attendedMin: number;
  glanceMin: number;
  passiveMin: number;
}

export type AttentionSource = 'camera' | 'hybrid' | 'sensors' | 'mixed' | 'usage';

export interface AttentionLiveStatus {
  label: string;
  source: AttentionSource;
  confidence: number;
  reason: string;
  phonePosition?: string;
  phoneTiltDegrees?: number;
  phoneMovement?: string;
  sensorSummary?: string;
  cameraHint?: string;
  validUntilMs?: number;
  motionValidUntilMs?: number;
  lookingGraceUntilMs?: number;
  cameraUncertain?: boolean;
  motionEstimate?: { label: string; validUntilMs: number };
}

export interface AttentionDay {
  date: string; // YYYY-MM-DD
  screenOnMin: number;
  attendedMin: number;
  glances: number;
  classifiedMin?: number;
  source: AttentionSource;
  apps: AppAttention[];
  /** 24 buckets, attended minutes per hour. */
  hourly: number[];
}

export interface AttentionSummary {
  screenOnMin: number;
  attendedMin: number;
  classifiedMin: number;
  unknownMin: number;
  hourly: number[];
  days: number;
}

// ── 5 · Ambient Volume ────────────────────────────────────────────────────────
export type NoiseEnvironment = 'quiet' | 'conversation' | 'street' | 'transit' | 'music' | 'unknown';

export interface VolumeSample {
  at: number;
  db: number;
  environment: NoiseEnvironment;
  ringVolume: number; // 0..1
  source?: string;
  confidence?: number | null;
  reason?: string;
}

/** A saved ringer profile for a recurring local-time window, applied natively on schedule. */
export interface VolumeProfile {
  id: string;
  name: string;
  /** Target ring volume as a fraction of the device range, 0..1. */
  targetVolumeFraction: number;
  enabled: boolean;
  /** ISO weekdays, Monday=1 … Sunday=7. For overnight windows this is the start day. */
  weekdays: number[];
  /** Local minutes after midnight, 0..1439. */
  startMinute: number;
  /** Local minutes after midnight, 0..1439. end < start crosses midnight. */
  endMinute: number;
  /** Higher wins when several profiles are active; ties break by latest start then id. */
  priority: number;
}

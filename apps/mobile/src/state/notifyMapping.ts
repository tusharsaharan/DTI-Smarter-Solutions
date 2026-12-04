/**
 * Pure mapping from the native Priority Inbox contract to UI state. No React Native imports, so
 * it is unit-tested directly.
 */
import type {
  NativeExplanationLine,
  NativeInboxEntry,
  NativeNotificationHealth,
  NativePerson,
  NativeScoreComponents,
  NotificationRankedEvent,
} from '../../modules/attune-native';
import { normalizeNativeScore, normalizeNativeUrgency, normalizeSenderTier, notificationMeaning, normalizeRingVolume } from './nativeContract';
import type { ChatRule, ExplanationLine, InboxState, NotifyHealth, NotifyPerson, RankedNotification, ScoreComponents } from './types';

const INBOX_STATES: InboxState[] = ['active', 'opened', 'replied', 'dismissed', 'read_elsewhere'];

function explanationOf(lines: NativeExplanationLine[] | undefined | null): ExplanationLine[] {
  if (!Array.isArray(lines)) return [];
  return lines
    .filter((line) => line && typeof line.label === 'string' && typeof line.code === 'string')
    .map((line) => ({ code: line.code, label: line.label, points: Number.isFinite(line.points) ? line.points : 0 }));
}

function componentsOf(value: NativeScoreComponents | null | undefined): ScoreComponents | null {
  if (!value || typeof value !== 'object') return null;
  const n = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : 0);
  return { sender: n(value.sender), message: n(value.message), app: n(value.app), history: n(value.history), rule: n(value.rule) };
}

function messageUrgency(components: ScoreComponents | null, fallback: unknown): number {
  return components ? Math.max(0, Math.min(1, components.message / 40)) : normalizeNativeUrgency(fallback);
}

export function inboxState(value: unknown): InboxState {
  const normalized = String(value ?? 'active').toLowerCase() as InboxState;
  return INBOX_STATES.includes(normalized) ? normalized : 'active';
}

/** A held or priority message from the encrypted native inbox. */
export function mapInboxEntry(entry: NativeInboxEntry): RankedNotification {
  const components = componentsOf(entry.components);
  const confidence = normalizeRingVolume(entry.confidence);
  return {
    id: entry.id,
    notificationId: entry.notificationId,
    app: entry.appLabel || entry.packageName,
    appPackage: entry.packageName,
    sender: entry.sender || entry.chatName || entry.appLabel || entry.packageName,
    conversation: entry.isGroup ? (entry.chatName ?? null) : null,
    isGroup: !!entry.isGroup,
    text: entry.text,
    postedAt: entry.messageAtMs ?? entry.postedAtMs,
    score: normalizeNativeScore(entry.score),
    tier: tierFromExplanation(entry.explanation),
    urgency: messageUrgency(components, undefined),
    verdict: String(entry.verdict).toUpperCase() === 'PRIORITY' ? 'priority' : 'digest',
    state: inboxState(entry.state),
    reasons: Array.isArray(entry.reasonCodes) ? entry.reasonCodes : [],
    explanation: explanationOf(entry.explanation),
    confidence,
    uncertain: entry.uncertain ?? confidence < 0.4,
    components,
    conversationKey: entry.conversationKey ?? null,
    senderKey: entry.senderKey ?? null,
    canReply: !!entry.canReply,
    canOpenOriginal: !!entry.canOpenOriginal,
    canMarkRead: !!entry.canMarkRead,
    adaptationReason: null,
  };
}

/** A notification Attune left in the shade. Its text exists only on the live event. */
export function mapKeptRecord(event: NotificationRankedEvent): RankedNotification {
  const confidence = normalizeRingVolume(event.confidence ?? event.semanticConfidence);
  return {
    id: event.id,
    notificationId: event.id,
    app: event.appLabel || event.packageName,
    appPackage: event.packageName,
    sender: event.sender || event.conversation || event.appLabel || event.packageName,
    conversation: event.conversation ?? null,
    isGroup: false,
    text: typeof event.text === 'string' && event.text.length > 0 ? event.text : null,
    postedAt: event.postedAtMs,
    score: normalizeNativeScore(event.score),
    tier: normalizeSenderTier(event.senderTier),
    urgency: normalizeNativeUrgency(event.urgencyScore),
    verdict: 'original',
    state: event.sourceRemoved ? 'read_elsewhere' : 'active',
    reasons: Array.isArray(event.reasonCodes) ? event.reasonCodes : [],
    meaning: notificationMeaning(event.semanticIntent, event.semanticSource, event.semanticConfidence),
    explanation: explanationOf(event.explanation),
    confidence,
    uncertain: event.uncertain ?? confidence < 0.4,
    components: null,
    conversationKey: event.conversationKey ?? null,
    senderKey: event.senderKey ?? null,
    canReply: false,
    canOpenOriginal: false,
    canMarkRead: false,
    adaptationReason: event.adaptationReason ?? null,
  };
}

export function isKept(event: NotificationRankedEvent): boolean {
  return (event.adaptation ?? 'KEEP_ORIGINAL') === 'KEEP_ORIGINAL';
}

/**
 * Builds the full list: every inbox entry (the user's copy of what Attune took out of the shade)
 * plus notifications left in place. Live text for kept items is preserved from earlier events.
 */
export function mergeNotifications(
  entries: NativeInboxEntry[],
  records: NotificationRankedEvent[],
  previous: RankedNotification[],
): RankedNotification[] {
  const previousById = new Map(previous.map((item) => [item.id, item]));
  const latestRecords = new Map(records.flatMap((record) => record.latestEntryId ? [[record.latestEntryId, record] as const] : []));
  const fromInbox = entries.map((entry) => {
    const mapped = mapInboxEntry(entry);
    const record = latestRecords.get(entry.id);
    const meaning = record ? notificationMeaning(record.semanticIntent, record.semanticSource, record.semanticConfidence) : undefined;
    return { ...mapped, meaning: meaning ?? previousById.get(entry.id)?.meaning };
  });
  const kept = records.filter(isKept).map((record) => {
    const mapped = mapKeptRecord(record);
    const earlier = previousById.get(mapped.id);
    return mapped.text === null && earlier?.text && mapped.postedAt === earlier.postedAt ? { ...mapped, text: earlier.text } : mapped;
  });
  return [...fromInbox, ...kept].sort((a, b) => b.postedAt - a.postedAt).slice(0, 500);
}

/** Applies a live ranking event without waiting for a full refresh. */
export function applyRankedEvent(list: RankedNotification[], event: NotificationRankedEvent): RankedNotification[] {
  const next = event.entry
    ? { ...mapInboxEntry(event.entry), meaning: notificationMeaning(event.semanticIntent, event.semanticSource, event.semanticConfidence) }
    : isKept(event)
      ? mapKeptRecord(event)
      : null;
  const without = list.filter((item) => item.id !== next?.id && !(item.id === event.id && item.verdict === 'original'));
  return next ? [next, ...without].slice(0, 500) : without;
}

const TIER_CODES: Record<string, RankedNotification['tier']> = {
  sender_family: 'family',
  sender_close: 'close',
  sender_class: 'class',
  sender_work: 'work',
};

function tierFromExplanation(lines: NativeExplanationLine[] | undefined | null): RankedNotification['tier'] {
  const match = (lines ?? []).find((line) => line && TIER_CODES[line.code]);
  return match ? TIER_CODES[match.code] : 'unknown';
}

export function chatRule(value: unknown): ChatRule {
  const normalized = String(value ?? 'auto').toLowerCase();
  return normalized === 'always_priority' || normalized === 'quiet' ? normalized : 'auto';
}

export function mapPerson(person: NativePerson): NotifyPerson {
  return {
    key: person.key,
    kind: person.kind === 'sender' ? 'sender' : 'conversation',
    name: person.name || person.appLabel || 'Unnamed chat',
    app: person.appLabel ?? person.packageName ?? null,
    tier: normalizeSenderTier(person.tier),
    rule: chatRule(person.rule),
    learnedPoints: typeof person.learnedPoints === 'number' ? person.learnedPoints : 0,
    responses: typeof person.responses === 'number' ? person.responses : 0,
    lastSeenAt: person.lastSeenAtMs,
  };
}

export function mapHealth(health: NativeNotificationHealth | null | undefined): NotifyHealth | null {
  if (!health || typeof health !== 'object') return null;
  return {
    accessGranted: !!health.accessGranted,
    listenerConnected: !!health.listenerConnected,
    postPermission: !!health.postPermission,
    appNotificationsEnabled: !!health.appNotificationsEnabled,
    priorityChannelEnabled: !!health.priorityChannelEnabled,
    digestChannelEnabled: !!health.digestChannelEnabled,
    adaptationEnabled: !!health.adaptationEnabled,
    batteryExempt: !!health.batteryExempt,
    lastConnectedAt: health.lastConnectedAtMs ?? null,
    lastEventAt: health.lastEventAtMs ?? null,
    issues: Array.isArray(health.issues) ? health.issues : [],
  };
}

/** What each health issue means and which Android screen fixes it. */
export const HEALTH_ISSUES: Record<string, { text: string; setting: string | null }> = {
  notification_access_missing: { text: 'Notification access is off, so Attune cannot see any messages.', setting: 'notification_access' },
  listener_not_connected: { text: 'Access is on, but Android has not connected Attune yet. Reopening access usually fixes it.', setting: 'notification_access' },
  post_permission_missing: { text: 'Attune may not post notifications, so it cannot alert you or show the digest.', setting: 'post_notifications' },
  app_notifications_blocked: { text: "Attune's notifications are turned off in Android settings.", setting: 'app_notifications' },
  priority_channel_blocked: { text: 'The "Priority messages" channel is blocked, so important messages stay in their own app.', setting: 'priority_channel' },
  digest_channel_blocked: { text: 'The "Held for later" summary is blocked. Held messages are still listed here.', setting: 'digest_channel' },
  adaptation_paused: { text: 'Priority Inbox is paused. Notifications are left exactly where apps put them.', setting: null },
  battery_optimised: { text: 'Battery optimisation may stop Attune in the background on some phones.', setting: 'battery_exemption' },
};

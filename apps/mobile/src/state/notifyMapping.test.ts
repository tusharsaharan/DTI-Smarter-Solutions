import { describe, expect, it } from 'vitest';
import type { NativeInboxEntry, NotificationRankedEvent } from '../../modules/attune-native';
import { applyRankedEvent, chatRule, inboxState, mapHealth, mapInboxEntry, mapPerson, mergeNotifications } from './notifyMapping';

const entry = (overrides: Partial<NativeInboxEntry> = {}): NativeInboxEntry => ({
  id: 'e1',
  notificationId: 'chat-1',
  packageName: 'com.whatsapp',
  appLabel: 'WhatsApp',
  postedAtMs: 1_000,
  messageAtMs: 900,
  chatName: 'CSE-A',
  sender: 'Prof. Mehta',
  isGroup: true,
  text: 'Exam hall changed to B-204',
  verdict: 'PRIORITY',
  state: 'ACTIVE',
  score: 92,
  confidence: 0.8,
  reasonCodes: ['sender_class', 'exam', 'venue_change'],
  explanation: [
    { code: 'sender_class', label: 'Tagged as class', points: 8 },
    { code: 'exam', label: 'Exam, test or viva', points: 14 },
    { code: 'venue_change', label: 'Room or venue changed', points: 20 },
  ],
  components: { sender: 8, message: 34, app: 0, history: 0, rule: 0 },
  canReply: true,
  canOpenOriginal: true,
  ...overrides,
});

const record = (overrides: Partial<NotificationRankedEvent> = {}): NotificationRankedEvent => ({
  id: 'r1',
  packageName: 'org.telegram.messenger',
  appLabel: 'Telegram',
  postedAtMs: 2_000,
  score: 54,
  baseScore: 54,
  senderTier: 'UNKNOWN',
  urgencyScore: 4,
  confidence: 0.3,
  reasonCodes: ['sender_unknown', 'direct_question'],
  adaptation: 'KEEP_ORIGINAL',
  adaptationReason: 'within_priority_band',
  ...overrides,
});

describe('Priority Inbox mapping', () => {
  it('maps a stored inbox entry with its text, explanation and actions', () => {
    const mapped = mapInboxEntry(entry());
    expect(mapped.verdict).toBe('priority');
    expect(mapped.state).toBe('active');
    expect(mapped.text).toBe('Exam hall changed to B-204');
    expect(mapped.score).toBeCloseTo(0.92);
    expect(mapped.tier).toBe('class');
    expect(mapped.explanation).toHaveLength(3);
    expect(mapped.uncertain).toBe(false);
    expect(mapped.canReply).toBe(true);
    expect(mapped.postedAt).toBe(900);
  });

  it('keeps held messages readable after a restart: the inbox, not live events, is the source', () => {
    const afterRestart = mergeNotifications([entry({ id: 'held', verdict: 'HELD', score: 20 })], [record({ adaptation: 'CANCEL_TO_DIGEST' })], []);
    expect(afterRestart).toHaveLength(1);
    expect(afterRestart[0].verdict).toBe('digest');
    expect(afterRestart[0].text).toBe('Exam hall changed to B-204');
  });

  it('shows left-in-place notifications honestly when their text was not kept', () => {
    const merged = mergeNotifications([], [record()], []);
    expect(merged[0].verdict).toBe('original');
    expect(merged[0].text).toBeNull();
    // Text from the earlier live event in this session is preserved.
    const withLive = mergeNotifications([], [record()], [{ ...merged[0], text: 'anyone have notes?' }]);
    expect(withLive[0].text).toBe('anyone have notes?');
  });

  it('applies live events without duplicating a chat', () => {
    let list = applyRankedEvent([], record({ text: 'first' }));
    list = applyRankedEvent(list, record({ text: 'second', postedAtMs: 3_000 }));
    expect(list).toHaveLength(1);
    expect(list[0].text).toBe('second');
    list = applyRankedEvent(list, record({ id: 'r1', adaptation: 'REPOST_ATTUNE', entry: entry() }));
    expect(list.map((item) => item.id)).toEqual(['e1']);
  });

  it('keeps model evidence attached to the item it describes', () => {
    const ranked = record({ latestEntryId: 'e1', semanticIntent: 'TIME_SENSITIVE', semanticSource: 'context_college',
      semanticConfidence: .83, adaptation: 'REPOST_ATTUNE', entry: entry() });
    expect(applyRankedEvent([], ranked)[0].meaning).toMatchObject({ intent: 'time sensitive', confidence: .83 });
    const persisted = mergeNotifications([entry(), entry({ id: 'e2' })], [ranked], []);
    expect(persisted[0].meaning?.intent).toBe('time sensitive');
    expect(persisted[1].meaning).toBeUndefined();
  });

  it('does not associate old live text with a more recent record', () => {
    const old = applyRankedEvent([], record({ text: 'Previous text' }));
    expect(mergeNotifications([], [record({ postedAtMs: 3_000 })], old)[0].text).toBeNull();
  });

  it('ignores an adapted record without an entry (no fake row)', () => {
    expect(applyRankedEvent([], record({ adaptation: 'CANCEL_TO_DIGEST', entry: null }))).toEqual([]);
  });

  it('normalises unknown enum values safely', () => {
    expect(inboxState('READ_ELSEWHERE')).toBe('read_elsewhere');
    expect(inboxState('SOMETHING_NEW')).toBe('active');
    expect(chatRule('ALWAYS_PRIORITY')).toBe('always_priority');
    expect(chatRule('nonsense')).toBe('auto');
    expect(mapInboxEntry(entry({ confidence: 0.2, uncertain: undefined })).uncertain).toBe(true);
  });

  it('maps people and health', () => {
    const person = mapPerson({ key: 'k', kind: 'conversation', name: 'Didi', appLabel: 'WhatsApp', tier: 'FAMILY', rule: 'QUIET', learnedPoints: 12, responses: 4, lastSeenAtMs: 5 });
    expect(person).toMatchObject({ tier: 'family', rule: 'quiet', name: 'Didi', app: 'WhatsApp' });
    const health = mapHealth({
      accessGranted: true,
      listenerConnected: false,
      postPermission: true,
      appNotificationsEnabled: true,
      priorityChannelEnabled: false,
      digestChannelEnabled: true,
      adaptationEnabled: true,
      batteryExempt: false,
      issues: ['listener_not_connected', 'priority_channel_blocked'],
    });
    expect(health?.issues).toEqual(['listener_not_connected', 'priority_channel_blocked']);
    expect(mapHealth(null)).toBeNull();
  });
});

/**
 * DEV-ONLY design preview. Lets us review fully-populated screens before the native
 * services exist. Never loaded in release builds (guarded by __DEV__ at the call site).
 */
import { setState, initialState, type AttuneState } from './store';
import type { RankedNotification, SenderTier } from './types';

const now = Date.now();
const min = 60_000;

function previewItem(
  id: string,
  app: string,
  appPackage: string,
  sender: string,
  conversation: string | null,
  text: string,
  minutesAgo: number,
  verdict: RankedNotification['verdict'],
  tier: SenderTier,
  lines: [string, string, number][],
  confidence: number,
): RankedNotification {
  const explanation = lines.map(([code, label, points]) => ({ code, label, points }));
  const message = explanation.filter((l) => !l.code.startsWith('sender_') && !l.code.startsWith('app_')).reduce((s, l) => s + l.points, 0);
  const score = Math.max(0, Math.min(100, 50 + explanation.reduce((s, l) => s + l.points, 0)));
  return {
    id,
    notificationId: `chat-${id}`,
    app,
    appPackage,
    sender,
    conversation,
    isGroup: conversation !== null,
    text,
    postedAt: now - minutesAgo * min,
    score: score / 100,
    tier,
    urgency: Math.max(0, message) / 40,
    verdict,
    state: 'active',
    reasons: explanation.map((l) => l.code),
    explanation,
    confidence,
    uncertain: confidence < 0.4,
    components: null,
    conversationKey: `conv-${id}`,
    senderKey: null,
    canReply: verdict === 'priority',
    canOpenOriginal: verdict !== 'original',
    canMarkRead: false,
    adaptationReason: verdict === 'original' ? 'uncertain_left_in_place' : null,
  };
}

export function loadDesignPreview() {
  if (!__DEV__) return;
  const preview: Partial<AttuneState> = {
    onboarded: true,
    permissions: Object.fromEntries(
      Object.keys(initialState.permissions).map((k) => [k, k === 'camera' ? 'denied' : 'granted']),
    ) as AttuneState['permissions'],
    features: {
      notify: { key: 'notify', enabled: true, mode: 'full', headline: '1 priority · 23 held for later', missing: [] },
      keyboard: { key: 'keyboard', enabled: true, mode: 'full', headline: '41 corrections avoided today', missing: [] },
      focus: { key: 'focus', enabled: true, mode: 'full', headline: 'On · Viva until 12:00', missing: [] },
      attention: { key: 'attention', enabled: true, mode: 'reduced', headline: '1h 52m real · 3h 10m screen-on', missing: ['camera'] },
      volume: { key: 'volume', enabled: true, mode: 'full', headline: 'Quiet room · ringer 20%', missing: [] },
    },
    dndActive: true,
    context: {
      at: now,
      place: 'college',
      activity: 'still',
      event: 'Viva — Data Structures',
      appCategory: null,
      noiseDb: 34,
      environment: 'quiet',
      interruptibility: 12,
      reasons: ['In a calendar event', 'Phone is still', 'On campus Wi-Fi'],
    },
    notifications: [
      previewItem('n1', 'WhatsApp', 'com.whatsapp', 'Prof. Mehta', 'CSE-A 2026', 'Exam hall changed to B-204, reporting 9:45 sharp.', 4, 'priority', 'class', [
        ['sender_class', 'Tagged as class', 8], ['exam', 'Exam, test or viva', 14], ['venue_change', 'Room or venue changed', 20], ['time_reference', 'Mentions a time or day', 6],
      ], 0.9),
      previewItem('n2', 'WhatsApp', 'com.whatsapp', 'Didi', null, 'call me when free, dadi ka checkup hai', 11, 'priority', 'family', [
        ['sender_family', 'Tagged as family', 18], ['callback_request', 'Asks you to call', 14], ['no_rush', 'Says there is no rush', -8],
      ], 0.85),
      previewItem('n3', 'WhatsApp', 'com.whatsapp', 'Rohit', 'CSE-A 2026', '😂😂 this meme is literally us', 6, 'digest', 'class', [
        ['sender_class', 'Tagged as class', 8], ['casual_chatter', 'Casual chat, memes or stickers', -16],
      ], 0.6),
      previewItem('n4', 'Instagram', 'com.instagram.android', 'Instagram', null, 'karan.03 and 4 others liked your reel', 20, 'digest', 'unknown', [
        ['social_activity', 'Likes, follows or other social activity', -18], ['app_social', 'Social media app', -8],
      ], 0.55),
      previewItem('n5', 'Telegram', 'org.telegram.messenger', 'Anjali', 'DTI Team', 'anyone have notes for unit 3?', 32, 'original', 'close', [
        ['sender_close', 'Tagged as close friend', 12], ['direct_question', 'Asks a question', 4],
      ], 0.3),
      previewItem('n6', 'Myntra', 'com.myntra.android', 'Myntra', null, 'FLAT 60% OFF ends tonight 🔥', 45, 'digest', 'unknown', [
        ['promotion', 'Looks like a promotion or offer', -24], ['app_shopping', 'Shopping or delivery app', -10],
      ], 0.55),
    ],
    notifyPeople: [
      { key: 'p1', kind: 'conversation', name: 'CSE-A 2026', app: 'WhatsApp', tier: 'class', rule: 'quiet', learnedPoints: -4, responses: 9, lastSeenAt: now - 4 * min },
      { key: 'p2', kind: 'conversation', name: 'Didi', app: 'WhatsApp', tier: 'family', rule: 'auto', learnedPoints: 15, responses: 12, lastSeenAt: now - 11 * min },
      { key: 'p3', kind: 'conversation', name: 'DTI Team', app: 'Telegram', tier: 'close', rule: 'auto', learnedPoints: 6, responses: 5, lastSeenAt: now - 32 * min },
    ],
    keyboard: {
      wordsLearned: 312,
      correctionsAvoided: 41,
      keystrokesSaved: 1280,
      languageMix: { english: 0.46, hinglish: 0.51, other: 0.03 },
      federated: { joined: true, rounds: 14, modelVersion: 'hx-0.14', lastSync: now - 9 * 60 * min, epsilon: 2.1 },
    },
    focusLog: [
      { id: 'f1', at: now - 50 * min, action: 'dnd_on', reason: 'Viva started · calendar' },
      { id: 'f2', at: now - 31 * min, action: 'let_through', reason: 'Didi called twice · family' },
      { id: 'f3', at: now - 18 * min, action: 'held', reason: 'Sale alert · Myntra' },
      { id: 'f4', at: now - 3 * 60 * min, action: 'dnd_off', reason: 'Left library · walking' },
    ],
    attention: [
      {
        date: new Date(now).toISOString().slice(0, 10),
        screenOnMin: 190,
        attendedMin: 112,
        glances: 64,
        source: 'sensors',
        apps: [
          { appPackage: 'com.instagram.android', app: 'Instagram', screenOnMin: 52, attendedMin: 44, glanceMin: 6, passiveMin: 2 },
          { appPackage: 'com.google.android.apps.maps', app: 'Maps', screenOnMin: 38, attendedMin: 7, glanceMin: 3, passiveMin: 28 },
          { appPackage: 'com.whatsapp', app: 'WhatsApp', screenOnMin: 34, attendedMin: 27, glanceMin: 7, passiveMin: 0 },
          { appPackage: 'com.google.android.youtube', app: 'YouTube', screenOnMin: 31, attendedMin: 22, glanceMin: 1, passiveMin: 8 },
          { appPackage: 'com.android.deskclock', app: 'Clock', screenOnMin: 12, attendedMin: 0, glanceMin: 12, passiveMin: 0 },
        ],
        hourly: [0, 0, 0, 0, 0, 0, 2, 9, 14, 4, 1, 0, 6, 11, 8, 3, 5, 7, 10, 12, 9, 6, 4, 0],
      },
    ],
    volume: Array.from({ length: 36 }, (_, i) => {
      const db = 34 + Math.round(30 * Math.max(0, Math.sin(i / 5)) + (i % 4));
      return {
        at: now - (36 - i) * 10 * min,
        db,
        environment: db < 40 ? 'quiet' : db < 55 ? 'conversation' : db < 68 ? 'street' : 'transit',
        ringVolume: Math.min(1, Math.max(0.15, (db - 30) / 45)),
      } as const;
    }),
  };
  setState(preview);
}

export function clearDesignPreview() {
  // Keep hydration/onboarding so clearing the preview doesn't bounce the user back to onboarding.
  setState((s) => ({ ...initialState, hydrated: s.hydrated, onboarded: s.onboarded }));
}

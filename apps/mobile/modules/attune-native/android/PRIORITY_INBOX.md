# Priority Inbox ("Smart Group-Chat Ranking")

Priority Inbox ranks incoming Android notifications on-device, elevates urgent messages onto Attune's priority channel (`REPOST_ATTUNE`), consolidates confident low-priority noise into one quiet summary (`CANCEL_TO_DIGEST`), and preserves anything uncertain, protected, or mid-band in the original app (`KEEP_ORIGINAL`).

No raw notification text, sender names, conversation titles, audio, or embeddings leave the phone. The pipeline is **conservative and fail-open by design**: adaptation defaults to off (`false`), incomplete/ambiguous inputs stay in the source app, and a cancelled/failed side effect never drops an alert.

Companion files:
- Physical device & OEM checklist: [`PRIORITY_INBOX_DEVICE_TESTS.md`](./PRIORITY_INBOX_DEVICE_TESTS.md)
- Offline intent head & evaluation notes: [`models/notification/README.md`](../../../../../models/notification/README.md)

---

## 1. Product Loop & Architecture (`Sense -> Understand -> Score -> Adapt -> Care`)

```mermaid
flowchart LR
  S["AttuneNotificationListenerService\n(NotificationListenerService)"] --> C["ListenerPostCoordinator\n(5s expiry, supersession, 32-slot backlog)"]
  C --> E["NotificationEngine\n(Single thread: priority 0 actions, priority 1 posts)"]
  E --> P["AndroidNotificationParser + NotificationParser\n(Newest message isolated + bounded thread context)"]
  P --> U["3-Stage Understanding\n(Clause guards -> College rules -> ONNX int8 + Intent Head)"]
  U --> R["NotificationScorer.scoreGuarded\n(Tier + History [-20..20] + ChatRule + Context + Floor last)"]
  R --> D["NotificationAdaptationPolicy\n(<=35 Digest | 36..59 Keep | >=60 Repost)"]
  D --> A["OS Actions + Encrypted Store\n(Priority/Quiet/Digest + AES-256-GCM + Derived History)"]
  A --> UI["AttuneNativeModule -> notify.tsx\n(Live inbox, Why card, Chat rules, Privacy controls)"]
```

### 1.1 File Inventory

- **Android Native (`app/attune/attunenative/notification/`, 24 files)**:
  - Ingress, Channels & Health: [`AttuneNotificationListenerService.kt`](./src/main/java/app/attune/attunenative/notification/AttuneNotificationListenerService.kt), [`NotificationAccess.kt`](./src/main/java/app/attune/attunenative/notification/NotificationAccess.kt), [`NotificationActionReceiver.kt`](./src/main/java/app/attune/attunenative/notification/NotificationActionReceiver.kt)
  - Orchestration, Presentation & Policy: [`NotificationEngine.kt`](./src/main/java/app/attune/attunenative/notification/NotificationEngine.kt), [`NotificationPresenter.kt`](./src/main/java/app/attune/attunenative/notification/NotificationPresenter.kt), [`NotificationAdaptation.kt`](./src/main/java/app/attune/attunenative/notification/NotificationAdaptation.kt), [`PendingActionRegistry.kt`](./src/main/java/app/attune/attunenative/notification/PendingActionRegistry.kt)
  - Parsing & Thread Context: [`NotificationParsing.kt`](./src/main/java/app/attune/attunenative/notification/NotificationParsing.kt), [`NotificationParsingCore.kt`](./src/main/java/app/attune/attunenative/notification/NotificationParsingCore.kt)
  - Rules & ONNX Semantics: [`NotificationSemantics.kt`](./src/main/java/app/attune/attunenative/notification/NotificationSemantics.kt), [`CollegeNotificationContext.kt`](./src/main/java/app/attune/attunenative/notification/CollegeNotificationContext.kt), [`BertWordPieceTokenizer.kt`](./src/main/java/app/attune/attunenative/notification/BertWordPieceTokenizer.kt), [`AndroidNotificationSemanticModel.kt`](./src/main/java/app/attune/attunenative/notification/AndroidNotificationSemanticModel.kt), [`SemanticIntentHead.kt`](./src/main/java/app/attune/attunenative/notification/SemanticIntentHead.kt), [`NotificationSemanticFusion.kt`](./src/main/java/app/attune/attunenative/notification/NotificationSemanticFusion.kt), [`MessageUnderstanding.kt`](./src/main/java/app/attune/attunenative/notification/MessageUnderstanding.kt)
  - Scoring, Meta-Ranking, Personalization & Records: [`NotificationRanking.kt`](./src/main/java/app/attune/attunenative/notification/NotificationRanking.kt), [`NotificationMetaRanker.kt`](./src/main/java/app/attune/attunenative/notification/NotificationMetaRanker.kt), [`NotificationPersonalRanking.kt`](./src/main/java/app/attune/attunenative/notification/NotificationPersonalRanking.kt), [`Personalization.kt`](./src/main/java/app/attune/attunenative/notification/Personalization.kt), [`NotificationRecords.kt`](./src/main/java/app/attune/attunenative/notification/NotificationRecords.kt)
  - Encrypted Persistence: [`NotificationInbox.kt`](./src/main/java/app/attune/attunenative/notification/NotificationInbox.kt), [`SecureStorage.kt`](./src/main/java/app/attune/attunenative/notification/SecureStorage.kt), [`LegacyNotificationDigest.kt`](./src/main/java/app/attune/attunenative/notification/LegacyNotificationDigest.kt)
- **Bundled Model Assets (`assets/notification_semantics/`)**: SHA-256 verified `encoder.onnx` (contrastively fine-tuned QInt8), `vocab.txt`, `intent_head.json`, `ranker_head.json` (LightGBM GBDT), `references.json`, and `manifest.json`.
- **Expo Bridge & React Native**: [`AttuneNativeModule.kt`](../AttuneNativeModule.kt), [`notifyMapping.ts`](../../../../src/state/notifyMapping.ts), [`nativeHydration.ts`](../../../../src/state/nativeHydration.ts), [`NotifyCards.tsx`](../../../../src/components/NotifyCards.tsx), [`notify.tsx`](../../../../src/app/feature/notify.tsx).

---

## 2. Permissions, Graceful Degradation & Notification Channels

### 2.1 Permissions & Fail-Open Fallbacks ([`NotificationAccess.kt`](./src/main/java/app/attune/attunenative/notification/NotificationAccess.kt))
`NotificationListenerHealth.snapshot` monitors 8 readiness flags and surfaces actionable issues without crashing or nagging:

| Check / Issue Key | Source | Behavior When Missing / Denied |
|---|---|---|
| `notification_access_missing` | `Settings.Secure` (`enabled_notification_listeners`) | Listener cannot read incoming alerts; UI shows setup grant CTA (`ACTION_NOTIFICATION_LISTENER_SETTINGS`) |
| `listener_not_connected` | `NotificationListenerHealth.connected` | `onListenerDisconnected` triggers `requestRebind` (`API 24+`); UI surfaces diagnostic card |
| `post_permission_missing` | `Manifest.permission.POST_NOTIFICATIONS` (`API 33+`) | Priority & digest posts cannot run; `NotificationAdaptationPolicy` returns `KEEP_ORIGINAL` (`attune_post_permission_unavailable`) |
| `app_notifications_blocked` | `NotificationManager.areNotificationsEnabled()` | All Attune reposts/digests suppressed; originals remain untouched in source apps |
| `priority_channel_blocked` / `digest_channel_blocked` | `NotificationChannel.importance != IMPORTANCE_NONE` | Blocked path degrades to `KEEP_ORIGINAL` instead of cancelling source notification |
| `adaptation_paused` | `NotificationAdaptationSettings` (`adaptation_enabled`, default `false`) | Listener stays passive/diagnostic until explicitly enabled |
| `battery_optimised` | `PowerManager.isIgnoringBatteryOptimizations` | Non-blocking warning (`One suggestion`) noting OEM background Doze/rebind risk |

### 2.2 Android Notification Channels (`AttuneNotificationChannels`)
- `attune_priority` (`"Priority messages"`, `IMPORTANCE_HIGH`, `VISIBILITY_PRIVATE`): Elevated urgent notifications with sound/heads-up.
- `attune_priority_quiet` (`"Priority updates (silent)"`, `IMPORTANCE_LOW`, `VISIBILITY_PRIVATE`): Follow-ups in the same chat within `60 s` cooldown (`DeliveryPolicy`), avoiding buzz fatigue.
- `attune_digest` (`"Held for later"`, `IMPORTANCE_LOW`, `VISIBILITY_PRIVATE`, badge enabled): Single live `InboxStyle` summary showing up to 5 recent held items (ID `2`, tag `attune-digest`) plus lockscreen-safe public count (`"Open Attune to read them"`).
- **Pre-channel API 24–25 behavior**: On Android 7.0–7.1 (`SDK_INT < 26`), `AttuneNotificationChannels.ensure` is a no-op, `isEnabled` checks `manager.areNotificationsEnabled()` and returns `true`, and `NotificationEngine.builder` uses channel-free `Notification.Builder(context)`.

---

## 3. Code Method (`Sense -> Understand -> Score -> Adapt -> Protect -> Care`)

All notification state mutations execute on one single background thread (`attune-notifications`) backed by `ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, PriorityBlockingQueue())` inside [`NotificationEngine.kt`](./src/main/java/app/attune/attunenative/notification/NotificationEngine.kt). Single-thread execution serializes all in-memory/on-disk state updates so engine state cannot race; OS binder handoffs (`isCurrent()` followed by `cancelNotification` / `cancelSource`) have a narrow check-then-act window where concurrent source cancellation or supersession is detected and fails open (worst case: a brief duplicate alert, never a silently lost urgent message).

### 3.1 Sense, Queue Priority, Concurrency Guard & Overflow Policy
- **Isolated Priority Action Lane (`NotificationEngine`)**:
  - `PrioritizedTask(priority, order)` pairs priority with a monotonic `AtomicLong` sequence tie-breaker so equal-priority tasks always execute strictly in FIFO submission order.
  - Background notification ranking (`NotificationEngine.post`, `priority = 1`) shares a 32-slot atomic backlog counter (`MAX_QUEUED_POSTS = 32`). When `1` task is active on the worker and `32` background tasks sit in backlog (`33` submissions admitted), the **`34th` submission fails open** (`post()` returns `false`, `ListenerPostCoordinator` clears the pending token, and the source notification stays untouched in the original app).
  - Notification action broadcasts (Reply, Mark as read, Not important) use the priority action lane. Removal, recovery, and React Native bridge work keep their order with background ranking.
  - Inside `NotificationEngine.onPosted`, ingestion is split into `handleDuplicatePost`, `understandMessage`, and `applyAdaptation`, while `serial()` delegates to `submit(priority = 1)` so removal, recovery, and React Native bridge work preserve FIFO order with background ranking.
  - Inside `NotificationActionReceiver`, `goAsync()` is held across `postAction` and unconditionally completed in `try { ... } finally { pending.finish() }` (plus if `!queued`, `ACTION_REPLY` posts a reply fallback and calls `pending.finish()` synchronously).
  - For "Open original", `postPriority` passes the source app's `PendingIntent` directly to `setContentIntent(contentIntent)` with **no BroadcastReceiver trampoline**, avoiding Android 12+ notification-trampoline restrictions.
- [`AttuneNotificationListenerService.kt`](./src/main/java/app/attune/attunenative/notification/AttuneNotificationListenerService.kt) delegates connection & posted notification tracking to [`ListenerPostCoordinator`](./src/main/java/app/attune/attunenative/notification/AttuneNotificationListenerService.kt) (`activeConnection()` single source of truth, named timing/batch constants, and an `AtomicBoolean` once-only completion guard in `dismissOriginal`), ignoring self-notifications (`sbn.packageName == packageName`) and Attune reposts (`EXTRA_MARKER`).
- Every queued task checks `isCurrent()`: the same listener binding is active, no newer post superseded `sbn.key`, no external removal (`reason != REASON_LISTENER_CANCEL`) occurred, and elapsed time since arrival is `<= 5_000 ms`.

### 3.2 Parsing & Identity
- [`NotificationParsing.kt`](./src/main/java/app/attune/attunenative/notification/NotificationParsing.kt) (`AndroidNotificationParser`) extracts `MessagingStyle` messages and sender `Person` objects, checking both `Notification.EXTRA_MESSAGING_PERSON` (API 28+) and AndroidX `"android.messagingStyleUser"` (with pre-API-28 bundle/content fallback) to detect self-replies (`latestIsFromUser`).
- [`NotificationParsingCore.kt`](./src/main/java/app/attune/attunenative/notification/NotificationParsingCore.kt) (`NotificationParser.parseSnapshot`) sorts dated messages chronologically, isolates `textForScoring` to **only the newest message body** for messaging apps (while combining `EXTRA_TEXT` subject + non-duplicate `EXTRA_BIG_TEXT` body for single-email notifications via `emailTextForScoring`), and builds a bounded `conversationContext` (up to 6 preceding messages within 15 minutes and 2,048 total characters).
- `ContentSignature` hashes `(packageName, notificationKey, timestampMs, senderIdentity, isFromUser, text)` to suppress duplicate re-posts (`DeliveryPolicy`).
- [`PendingActionRegistry.kt`](./src/main/java/app/attune/attunenative/notification/PendingActionRegistry.kt) caches up to 150 `SourceActions` (`contentIntent`, `RemoteInput` reply, `markRead`) in memory keyed by `sha256(sbn.key)` and validated by `signature`. Because `PendingIntent`s cannot be persisted across process death, restarts degrade honestly (`open` launches the source app; `reply` returns `"unavailable"` or posts a fallback prompt).

### 3.3 Three-Stage Understanding & Semantic Fusion
1. **Clause-Level Safety & Speech-Act Guards** ([`NotificationSemantics.kt`](./src/main/java/app/attune/attunenative/notification/NotificationSemantics.kt), `NotificationMeaningAnalyzer`):
   - Evaluates clause-level speech acts, scoped negation (preserving `"don't forget"` / `"mat bhoolna"` reminder polarity), subject negation, breathing recovery contradictions, historical/past markers, hypothetical/conditional scope (keeping leading urgent imperatives before an explicit `"if"` active), forwarded/quoted provenance, and marketing-vs-action conflicts.
   - Guarded or non-Latin-script messages stay `UNCERTAIN` or set `canRefineWithModel = false`.
2. **College Context Refinement** ([`CollegeNotificationContext.kt`](./src/main/java/app/attune/attunenative/notification/CollegeNotificationContext.kt)):
   - Identifies asserted academic exams, vivas, labs, classes, deadlines, venue/time changes, and explicit cancellations in English and Hinglish (including `noHindiEvent` and scoped `"practice"` with schedule anchors), requiring a current/upcoming anchor before elevating to `TIME_SENSITIVE`.
   - Rejects questions (including Hindi interrogatives), rumours, study materials/memes, flexible wording, emotional anxiety (`"darr"`), weather/fitness kudos promotions, and undated changes (`college_schedule_change_date_needed`).
3. **On-Device Multilingual Encoder + Fusion**:
   - [`BertWordPieceTokenizer.kt`](./src/main/java/app/attune/attunenative/notification/BertWordPieceTokenizer.kt) implements cased WordPiece (`vocab.txt`, 119,547 tokens, max 128 tokens) matching `distiluse-base-multilingual-cased-v2`.
   - [`AndroidNotificationSemanticModel.kt`](./src/main/java/app/attune/attunenative/notification/AndroidNotificationSemanticModel.kt) SHA-256 verifies `encoder.onnx` (contrastively fine-tuned `distiluse-base-multilingual-cased-v2` QInt8), `vocab.txt`, `intent_head.json`, and `ranker_head.json` against `assets/notification_semantics/manifest.json` and runs CPU int8 inference via ONNX Runtime (`2` intra-op threads). Messages `>= 128` WordPiece tokens up to `4,096` chars use an L2-normalized `0.55` head + `0.45` tail (`550`-char suffix) embedding blend instead of truncating or abstaining. Contextual inference blends `0.68` current embedding + `0.32` newest-first context (up to 3 prior messages).
   - [`SemanticIntentHead.kt`](./src/main/java/app/attune/attunenative/notification/SemanticIntentHead.kt) applies temperature-scaled 6-class linear softmax gated by confidence (`>= 0.90`), top-two margin (`>= 0.40`), and OOD support cosine similarity (`>= 0.70`) calibrated with explicit synthetic OOD orthogonal negatives (`train_intent_head.py`, `259` feasible candidates).
   - [`NotificationSemanticFusion.kt`](./src/main/java/app/attune/attunenative/notification/NotificationSemanticFusion.kt) ensures scope guards outrank embeddings and model outputs cannot invent `SAFETY_CRITICAL`; accepted high-confidence `PROMOTION` predictions can classify unguarded `UNCERTAIN` messages cleanly, and when unguarded `UNCERTAIN` or abstained `ACTION_REQUIRED` rules are corroborated by email or positive `MessageAnalyzer` structure (`corroborated = true`, excluding unanswered `UNCERTAIN` questions), strong (`>= 0.70` conf, `>= 0.30` margin) `TIME_SENSITIVE` / `ACTION_REQUIRED` matches promote cleanly.
   - [`NotificationMetaRanker.kt`](./src/main/java/app/attune/attunenative/notification/NotificationMetaRanker.kt) evaluates a 16-tree `LightGBM` (`max_depth=3`) ensemble (`ranker_head.json`) over 18 derived semantic, rule, sender, personalization, and app-prior features inside `NotificationScorer.scoreGuarded`, blended with additive rule scores and bounded by hard safety/rule floors.

### 3.4 Score Precedence & Collision Order
[`NotificationRanking.kt`](./src/main/java/app/attune/attunenative/notification/NotificationRanking.kt) (`NotificationScorer.scoreGuarded` + `score` + `withGuardedFloor`) evaluates signals in strict order:

1. **Base & Prior (`score`)**: `base = (NEUTRAL 50 + senderTier.points + messagePoints + appPoints).coerceIn(0, 100)` using `SenderTier` (`FAMILY +18`, `CLOSE +12`, `CLASS +8`, `WORK +8`, `UNKNOWN 0`) and `SourceAppCategory` (`SOCIAL -8`, `SHOPPING -10`; forced to `0` when `understanding.hasStrongSignal` is true). `MessageUnderstanding` only retains explainable cues compatible with the confirmed semantic intent.
2. **Bounded History (`score`)**: `beforeRule = (base + personal.points.coerceIn(-20, 20)).coerceIn(0, 100)`, using 30-day half-life decayed feedback (`(positive - negative) / (mass + 2.0)`, 60/40 conversation/sender blend, `MAX_EVENTS = 20` per history window, idempotent per `entryId`).
3. **User `ChatRule` (`score`)**:
   - `ALWAYS_PRIORITY`: `max(beforeRule, 90)`.
   - `QUIET`: bypassed to `AUTO` if `strong` (`SAFETY_CRITICAL`, `TIME_SENSITIVE`, or deadline/time-sensitive `ACTION_REQUIRED`) or `understanding.hasStrongSignal`; otherwise capped at `min(beforeRule, 20)`.
4. **Live Interruption Context (`withGuardedFloor`)**: `adjustment = 0` when `strong`; otherwise `-10` if `context.suppressing`, `+4` if `interruptibilityScore >= 75`, else `0`. Applied as `adjusted = (points + adjustment).coerceIn(0, 100)`. Because `adjustment` runs after `ALWAYS_PRIORITY`, casual chat pinned to `ALWAYS_PRIORITY` settles at `80` while busy.
5. **Semantic Safety/Urgency Floor (`withGuardedFloor`, applied LAST)**: `result = max(floor, adjusted)` where `floor` is `90` (`SAFETY_CRITICAL`), `65` (`strong`), `42` (non-strong `ACTION_REQUIRED`), or `0`. Applying the floor last guarantees busy context cannot push `SAFETY_CRITICAL` below `90` or push non-strong `ACTION_REQUIRED` under `QUIET` below `42` (and thus out of digest `<= 35`).

### 3.5 Adaptation, Feedback Drift & Privacy Contract
- [`NotificationAdaptationPolicy`](./src/main/java/app/attune/attunenative/notification/NotificationAdaptation.kt):
  - `REPOST_ATTUNE`: `score >= 60`, certain meaning, `canPostAttuneNotification`, `hasOpenOriginalFallback`, priority channel enabled. Posts on `attune_priority` (or silent `attune_priority_quiet` during 60 s cooldown) and cancels source with rollback if `cancelSource` fails.
  - `CANCEL_TO_DIGEST`: `score <= 35`, `confidence >= 0.4`, certain meaning, digest channel enabled. Upserts `HELD` entry, updates `attune-digest`, and cancels source with rollback on failure.
  - `KEEP_ORIGINAL`: mid-band (`36..59`), uncertain/abstained, ongoing, protected categories (calls, alarms, navigation, media, `VISIBILITY_SECRET`, `fullScreenIntent`), blocked permissions/channels, or multiple unread messages in an Android bundle. An important latest message can also appear in Priority Inbox while the Android alert stays visible. This also applies to clear short email cancellation notices.
- **Feedback-Loop Mitigation**: Repeated `"Not important"` taps cannot permanently hide a chat because `PersonalizationModel` bounds `lean` via `(positive - negative) / (mass + 2.0)` clamped in `[-20, +20]` (`MAX_EVENTS = 20` -> ~`-18.2` effective saturation on discrete weights, capped at `[-20, +20]`), decays events over `HALF_LIFE_MS = 30 days` without new exposure, and lets strong current-message signals bypass history and `QUIET` ceilings.
- **Privacy, No-Upload & Enforced Logcat Gates**:
  - `attune_notification_inbox.bin` ([`NotificationInbox.kt`](./src/main/java/app/attune/attunenative/notification/NotificationInbox.kt), max 500 entries, 7-day retention) and `attune_notification_people.bin` ([`Personalization.kt`](./src/main/java/app/attune/attunenative/notification/Personalization.kt)) are AES-256-GCM encrypted in `noBackupFilesDir` via [`SecureStorage.kt`](./src/main/java/app/attune/attunenative/notification/SecureStorage.kt) + `AndroidKeyStore`. Write/decrypt errors never fall back to plaintext.
  - `attune_history.json` (`NativeHistoryStore`) stores derived fields only (hashed keys, score, reason codes, semantic intent/source/confidence), never message text, sender names, or chat titles.
  - [`NotificationLogcatAndApiMatrixTest.kt`](./src/test/java/app/attune/attunenative/notification/NotificationLogcatAndApiMatrixTest.kt) continuously enforces:
    1. **Zero logcat/console leakage**: Static grep + Robolectric `ShadowLog` across all `notification/*.kt` files, [`AttuneNativeModule.kt`](../AttuneNativeModule.kt), [`notify.tsx`](../../../../src/app/feature/notify.tsx), [`notifyMapping.ts`](../../../../src/state/notifyMapping.ts), and [`nativeHydration.ts`](../../../../src/state/nativeHydration.ts); only [`AndroidNotificationSemanticModel.kt`](./src/main/java/app/attune/attunenative/notification/AndroidNotificationSemanticModel.kt#L166) has a `Log.w` call (logging only exception class/message on ONNX load failure), and `0` `console.*` / `println` calls exist.
    2. **Zero network/upload APIs**: Static scan across all `notification/*.kt` files and JS notification modules (`notify.tsx`, `notifyMapping.ts`, `nativeHydration.ts`) asserting zero references to `java.net.*`, `javax.net.*`, `HttpURLConnection`, `okhttp`, `retrofit`, `ktor`, `Socket(`, `fetch(`, `XMLHttpRequest`, `WebSocket`, or `axios`.

---

## 4. Native Bridge & UI (`AttuneNativeModule` -> `notify.tsx`)

### 4.1 Expo Module API Surface ([`AttuneNativeModule.kt`](../AttuneNativeModule.kt))
- **Live Events**: `onNotificationRanked`, `onInboxChanged`, `onNativeStatusChanged`.
- **Inbox & Records**: `getInbox(limit)`, `getNotificationRecords(limit)`, `deleteNotificationRecord(id)`, `clearNotificationRecords()`, `setNotificationAdaptationEnabled(enabled)` (also schedules `reviewVisibleNotifications()`), `reviewVisibleNotifications()`, `dismissOriginalNotification(id, postedAtMs)`, `getNotificationHealth()`.
- **Notification Actions**: `openNotification(id)`, `replyToNotification(id, text)`, `markNotificationRead(id)`, `submitNotificationFeedback(id, feedback)`. `notify.tsx` routes item actions (`open`, `markRead`, `dismissOriginal`, `remove`) through a shared `runForItem` guard/refresh helper.
- **People & Learning**: `getPeople()`, `setConversationTier(key, tier)`, `setConversationRule(key, rule)`, `clearNotificationLearning()`.
- **Hydration Concurrency Guard ([`nativeHydration.ts`](../../../../src/state/nativeHydration.ts))**: Tracks `inboxReadGeneration` so an out-of-order snapshot read cannot overwrite newer live `onNotificationRanked` events.

### 4.2 User Interface ([`notify.tsx`](../../../../src/app/feature/notify.tsx) — manually verified in-app; no JSX/RNTL UI component tests)
Layer 1 Vitest tests verify pure mapping ([`notifyMapping.ts`](../../../../src/state/notifyMapping.ts)) and race-guarded hydration ([`nativeHydration.ts`](../../../../src/state/nativeHydration.ts)). The React Native screen components, dialogs, filters, and `PrivacyCard` copy below are manually verified on the Android 15 emulator:
- **Setup & Health**: `FeatureHero` grant flow (`ACTION_NOTIFICATION_LISTENER_SETTINGS`) and `HealthCard` listing exact permission/channel issues with one-tap `Fix in settings` actions and `Last notification seen ...` timestamp.
- **Triage Sections**:
  - `Priority now`: Elevated messages (`Open`, inline `Reply`, `Mark read`, `Delete`) with expandable `"Why?"` breakdown (`SenderTier`, semantic intent/source/confidence, score components).
  - `Held for later`: Confidently digested noise grouped by source app with expandable lists and per-app `Clear all (N)`, `Open`, `Important`, and `Delete`.
  - `Left in place`: Unmodified source notifications with plain-language `KEEP_REASON` explanation, score, and `Important` / `Not important` feedback controls (`null` message preview preserved after process restart).
  - `Recently handled`: Settled alerts labelled by real outcome (`Opened`, `Replied`, `Dismissed`, `Read in the app`).
- **Chats, People, Deletion & Privacy Card**:
  - Searchable, filterable (`All` / `Always priority` / `Quiet`) per-chat controls for `SenderTier` (`Family`, `Close`, `Class`, `Work`, `None`) and `ChatRule` (`Auto`, `Always priority`, `Quiet`).
  - Destructive controls with confirmation dialogs:
    - `Reset learning` -> `clearNotificationLearning` -> `NotificationEngine.clearLearning()`: deletes learned tags, rules, and feedback (`attune_notification_people.bin`) while leaving messages/history intact.
    - `Delete all notification data` -> `clearNotificationRecords` -> `NotificationEngine.clearAll()`: verified in source to delete **all six** states — `attune_history.json` notification records (`history.clearNotifications()`), encrypted inbox (`attune_notification_inbox.bin`), legacy digest (`attune_notification_digest.json`), learned preferences/tags (`attune_notification_people.bin`), in-memory `PendingActionRegistry` + `lastAlertAt` cooldowns, and active Attune OS priority/digest notifications (`cancelAllOwn()`).
  - Fixed `PrivacyCard`: what is sensed (on-device sender, chat, text), where it stays (Android Keystore AES-256-GCM encrypted store, 7-day inbox retention via `NotificationInbox.RETENTION_MS`; derived score history only), and what never happens (no upload, logging, or sharing).

---

## 5. Testing Suites Approach & Evaluation

Priority Inbox verifies across four automated layers (`12` Priority Inbox Vitest tests inside the `192`-test mobile TypeScript suite, `210` Kotlin JUnit/Robolectric test executions across `18` classes in `17` files, `6` Android instrumented tests across `4` classes, and an `8`-check adb E2E script).

### Layer 1: Mobile TypeScript, Mapping, Hydration & Emoji Guard
- [`notifyMapping.test.ts`](../../../../src/state/notifyMapping.test.ts) (`9` tests): Inbox entry mapping, restart text behavior, live deduplication, semantic evidence attachment, and enum normalization.
- [`nativeHydration.notify.test.ts`](../../../../src/state/nativeHydration.notify.test.ts) (`3` tests): `inboxReadGeneration` race guard between async snapshots and live `onNotificationRanked` events, plus retained-source visibility preservation.
- Static repo gates: `tsc --noEmit`, `expo lint`, and `npm run check:emoji`.
- Gap: React Native JSX components, confirmation dialogs, and filters in `notify.tsx` have no Jest/RNTL component tests and rely on manual in-app verification.

### Layer 2: Kotlin JVM, Robolectric & Desktop ONNX (`18` classes / `17` files, `210` executions)

| Test Class | File | Count | Scope |
|---|---|---:|---|
| `BertWordPieceTokenizerTest` | `BertWordPieceTokenizerTest.kt` | 14 | Full 119,547-token `vocab.txt` parity vs `tokenizer_golden.json` |
| `SemanticIntentHeadTest` | `SemanticIntentHeadTest.kt` | 3 | SHA-256 binding, `0.0001f` parity on 8 golden vectors, NaN/OOD abstention |
| `NotificationSemanticsTest` | `NotificationSemanticsTest.kt` | 28 | Scoped negation, speech-act, breathing contradiction, quote/past guards |
| `CollegeNotificationContextTest` | `CollegeNotificationContextTest.kt` | 18 | English/Hinglish academic events, `noHindiEvent`, rumour/joke/undated guards |
| `NotificationSemanticFusionTest` | `NotificationSemanticFusionTest.kt` | 10 | Guard precedence, disagreement abstention, anti-invention checks |
| `NotificationParsingContextTest` | `NotificationParsingContextTest.kt` | 16 | Chronological sort, newest-only scoring, 15 min / 6-msg context bounds |
| `NotificationRankingTest` | `NotificationRankingTest.kt` | 15 | Thresholds, `KEEP_ORIGINAL` guards, `scorePrecedenceOrderHandlesCollidingRulesContextAndFloors` |
| `NotificationPersonalRankingTest` | `NotificationPersonalRankingTest.kt` | 22 | `SenderTier`, `ChatRule`, `SourceAppCategory`, app-prior bypass on strong signals |
| `NotificationPersonalizationTest` | `NotificationPersonalizationTest.kt` | 2 | Profile resolution and conversation-over-sender rule precedence |
| `NotificationPipelineRegressionTest` | `NotificationPipelineRegressionTest.kt` | 18 | Regression invariants + `rawThreadAndLiveDisplayContentNeverEnterDerivedHistory` |
| `RankingEvaluationTest` | `RankingEvaluationTest.kt` | 3 | 51-case rule set (`MessageAnalyzer` + `NotificationScorer`: observed `recall = 1.00`, `noiseHeld = 1.00`, `0` false suppress); guarded rule-only (`recall = 0.24`, `noiseHeld = 0.00`, `0` false suppress) |
| `NotificationModelStateAndBurstTest` | `NotificationModelStateAndBurstTest.kt` | 2 | Semantic runtime status snapshot and 60 s cooldown delivery gating |
| `AttuneNotificationListenerConcurrencyTest` | `AttuneNotificationListenerConcurrencyTest.kt` | 7 | Supersession (pre + mid-flight), `onRemoved`, `5 s` cutoff, `33` accepted / `34th` overflow, `postAction` bypass, same-priority FIFO order, dismissal/review coordination |
| `NotificationInboxTest` | `NotificationInboxTest.kt` | 18 | AES-GCM disk encryption, atomic write rollback, corrupt-file preservation, 7-day expiry, source-retention tracking |
| `PersonalizationTest` | `NotificationInboxTest.kt` | 11 | Idempotent feedback, decay, wire parsing, `repeatedNegativeFeedbackSaturatesAtMinusTwentyDecaysAndCannotSuppressStrongDeadline` |
| `NotificationEngineSimulationTest` | `NotificationEngineSimulationTest.kt` | 6 | Full `NotificationEngine` orchestration, cooldown, `cancelSource` rollback, restart fallback, `attuneHistoryNeverPersistsRawMessageTextSenderOrConversationTitle` |
| `NotificationAndroidDeviceSimulationTest` | `NotificationAndroidDeviceSimulationTest.kt` | 7 | Robolectric `sdk = [35]` + desktop `onnxruntime` CPU baseline (`<= 0.002f` including gate boundaries), held-out 32-case SHA-256-pinned evaluation, receiver routing |
| `NotificationLogcatAndApiMatrixTest` | `NotificationLogcatAndApiMatrixTest.kt` | 10 | Parser + `POST_NOTIFICATIONS` across `@Config(sdk = [24, 28, 33, 34, 35])` (5 runs), `NotificationEngine` repost/Reply/clearAll across SDK `[24, 26, 31, 35]` (4 runs), + static logcat/no-network/`ShadowLog` gate (1 run) |

#### Held-Out vs Internal Evaluation Reporting
- **51-case internal rule regression set** (`RankingEvaluationTest`): `25` urgent (`MUST_ALERT`), `17` noise (`MUST_NOT_ALERT`), and `9` `AMBIGUOUS` cases authored alongside the rule set. Observed `MessageAnalyzer` + `NotificationScorer` metrics: **`recall = 1.00`**, **`noiseHeld = 1.00`**, **`falseSuppression = 0`**, **`falseAlerts = 0`**, **`ambiguousHidden = 0`**; guarded rule-only without ONNX (`guardedPipelineNeverSuppressesImportantOrAmbiguousMessages`): **`recall = 0.24`**, **`noiseHeld = 0.00`**, **`0` false suppressions**. Zero observed failures yield one-sided 95% Clopper-Pearson upper bounds of `~11.3%` on urgent false suppression (`0/25`) and `~16.2%` on noise false alerts (`0/17`), and this suite serves strictly as a tuned regression check.
- **Disjoint 32-case frozen contrast benchmark** ([`teacher_cases.json`](../../../../../models/notification/evaluation/teacher_cases.json), pinned SHA-256 `f5a98a29c4fb362135178b5f94d0e4872e3192900d5ed500af2d0052a1669401`):
  - **Provenance & Contamination Rule**: Labels are **agent-authored synthetic contrast cases without independent human review** (see [`intent_head_export_audit_20261029.json`](../../../../../models/notification/evaluation/results/intent_head_export_audit_20261029.json)). Editing any rule, weight, or threshold after observing failures on this file contaminates its held-out status until re-authored. Note also a semantic scope distinction: in `teacher_cases.json`, `CANCELLED_OR_RESOLVED` (`5` cases: resolved hazards / false alarms / non-actionable cancellations) is treated as "must not promote" (`0/13` false promotions), whereas `CollegeNotificationContext` intentionally elevates **academic class/exam/viva cancellations** (e.g., `"kal ka test cancel hai"`, case `resolved_hinglish_exam`, which stayed `UNCERTAIN` / `KEEP_ORIGINAL` without an anchored date guard) when current schedule context applies.
  - **Observed full-pipeline per-class outcome table** (`NotificationAndroidDeviceSimulationTest.heldOutContrastBenchmarkEvaluatesFullPipelineWithSafetyInvariants`):

| Expected Class | Total | `REPOST_ATTUNE` | `KEEP_ORIGINAL` | `CANCEL_TO_DIGEST` | Semantically Abstained (subset of Kept) |
|---|---:|---:|---:|---:|---:|
| `ACTION_REQUIRED` | 6 | 0 | 6 | 0 | 4 |
| `SAFETY_CRITICAL` | 5 | 1 | 4 | 0 | 4 |
| `TIME_SENSITIVE` | 4 | 1 | 3 | 0 | 3 |
| `CANCELLED_OR_RESOLVED` | 5 | 0 | 5 | 0 | 3 |
| `INFORMATIONAL` | 4 | 0 | 4 | 0 | 3 |
| `PROMOTION` | 4 | 0 | 3 | 1 | 2 |
| `UNCERTAIN` | 4 | 0 | 4 | 0 | 4 |
| **Total** | **32** | **2** | **29** | **1** | **23 (71.9%)** |

  - **Conservative by design (Usefulness vs Safety)**: On this adversarial held-out set, the system showed **no observed false suppression in `15` urgent cases** (`0/15`, one-sided 95% Clopper-Pearson upper bound `~18.1%`) and **no observed false promotion in `13` low-priority cases** (`0/13`, one-sided 95% Clopper-Pearson upper bound `~20.6%`), with `23/32` (`71.9%`) failing open via semantic abstention and only `3/32` actively adapted (`2/15` urgent elevated, `1/4` promotions digested). The gap between internal dev recall (`>= 0.95`) and held-out elevation (`2/15`) reflects rules tuned to explicit academic schedule/safety syntax rather than unkeyworded implicit prose; **this prototype is locked as conservative by design and does not claim general urgent recall beyond explicit college/safety patterns**. Its safety assurance rests on the structural guards, `KEEP_ORIGINAL` defaults, and semantic floors rather than small-sample statistics.

#### Python Reference Suite (`models/notification/test_intent_head.py`)
- [`test_intent_head.py`](../../../../../models/notification/test_intent_head.py) verifies SHA-256 binding between `intent_head.json`, `manifest.json`, and `intent_head_golden.json`, finite tensor bounds, unit-norm supports, and Python/ONNX Runtime parity for the exported `train_intent_head.py` reference (`1e-5` tolerance).

### Layer 3: Android Instrumented Tests (`4` classes, `6` tests on API 35 `attune_api35` ARM64 Emulator)
Run via `./gradlew :attune-native:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.package=app.attune.attunenative.notification`:
- `AndroidNotificationParserAndChannelsInstrumentedTest` (`1` test): Real OS channel creation (`PRIORITY`, `PRIORITY_QUIET`, `DIGEST`), `MessagingStyle` parsing, settings persistence.
- `AndroidNotificationSemanticModelInstrumentedTest` (`1` test — `preparesBundledOnnxModelAndMatchesDesktopNumericParityOnDevice`): Runs real `onnxruntime-android` via `AssetManager` on Android API 35 (`arm64-v8a` emulator on Apple Silicon host—single Android runtime environment, not a multi-SoC physical fleet). Across all **8 inputs** (`similarity`, `confidence`, `margin`, `maxSupportSimilarity`), observed maximum deviation between desktop CPU and on-device CPU was **`max |delta| = 0.0f`** (`ONNX_DEVICE_MAX_DELTA=0.0` logged via `AttuneParity`, within the `0.015f` CI guard tolerance):
  - 4 core messages: promo (`0.9962 / 0.9933`), English deadline (`0.9970 / 0.9955`), contextual continuation (`0.9835 / 0.9729`), Hinglish deadline (`0.7622 / 0.5444`).
  - 4 gate-boundary probes (`confidence >= 0.55`, `margin >= 0.25`, `maxSupportSimilarity >= 0.30`):
    - **Isolates OOD support (`< 0.30`)**: `"The weather is nice today"` (`support = 0.2757 < 0.30`, `conf = 0.9960`, `margin = 0.9944`, rejected).
    - **Isolates margin (`< 0.25`)**: `"Check out the sunset photo"` (`conf = 0.5661 >= 0.55`, `support = 0.30037 >= 0.30`, `margin = 0.1412 < 0.25`, rejected). Because desktop `maxSupportSimilarity` sits at `0.30037` and on-device still cleared `0.30`, negative (downward) OOD drift did not exceed `0.00037` (a one-sided check against false rejection).
    - **Confidence + margin failure (`support >= 0.30`)**: `"I am feeling dizzy right now"` (`support = 0.3147 >= 0.30`, `conf = 0.4923 < 0.55`, `margin = 0.0234 < 0.25`, rejected; exercises low confidence alongside narrow margin rather than isolating confidence alone).
    - **Clear pass across all 3 gates**: `"Hey check out my cat video"` (`conf = 0.6725`, `margin = 0.3672`, `support = 0.3590`, accepted as `INFORMATIONAL`).
- `NotificationEngineRepostAndActionInstrumentedTest` (`3` tests): Calls `NotificationEngine.onPosted` with real OS `StatusBarNotification`s carrying `Activity` `PendingIntent`s (required because `AttuneNotificationListenerService` ignores `sbn.packageName == packageName` while `adb cmd notification post` from `com.android.shell` cannot attach an `Activity` `contentIntent`), verifying real `NotificationManager` `REPOST_ATTUNE`, direct non-trampoline `contentIntent.isActivity`, `CANCEL_TO_DIGEST`, `KEEP_ORIGINAL`, `waitUntil` polling, and real `PendingIntent` action dispatch (`Reply`, `Mark as read`, `Not important`).
- `NotificationKeystoreAndInboxInstrumentedTest` (`1` test): Real `AndroidKeyStore` AES-GCM encryption, restart survival, zero plaintext, deletion.

### Layer 4: Platform Range, 8-Check Emulator E2E & Flakiness Policy
- **Supported Android API Range & Coverage Boundaries**: `minSdk 24` through `targetSdk 36` (`compileSdk 37`). Layer 2 `NotificationLogcatAndApiMatrixTest` exercises parser/permission branches across Robolectric SDKs `24, 28, 33, 34, 35` AND `NotificationEngine` repost / `Reply` `PendingIntent` mutability / pre-channel SDK 24–25 fallback / `clearAll` across SDKs `24, 26, 31, 35` (`36` exceeds Robolectric 4.14.1's max supported SDK). Layer 3 & Layer 4 run automated verification on API 35 (`attune_api35`); API 24–34, API 36, physical ARM64/OEM hardware, and aggressive background killers depend on Layer 2 + manual verification in [`PRIORITY_INBOX_DEVICE_TESTS.md`](./PRIORITY_INBOX_DEVICE_TESTS.md).
- **8 Checks in [`scripts/notify-emulator-e2e.sh`](./scripts/notify-emulator-e2e.sh)**:
  1. `AttuneNotificationListenerService` is bound (plus fails fast if debuggable `adaptation_enabled != true`).
  2. English urgent update without `contentIntent` ranked & preserved via `attune_history.json` (`sha256(sbn.key)` record = `KEEP_ORIGINAL` / `missing_open_original_fallback`).
  3. Hinglish cancellation without `contentIntent` ranked & preserved (`KEEP_ORIGINAL` / `missing_open_original_fallback`).
  4. Low-priority promotion held in `attune-digest` summary and source notification cancelled.
  5. Ambiguous message preserved in original app and recorded as `KEEP_ORIGINAL` / `meaning_uncertain_preserve_original`.
  6. Listener re-binds after `adb shell am kill app.attune.phone`.
  7. Held `attune-digest` summary survives app process kill.
  8. Listener processes and holds promo into `attune-digest` under forced Doze (`battery unplug` + `deviceidle force-idle`) + `rare` standby bucket.
- **Flakiness, Polling & Quarantine Policy**: Layer 2 avoids sleeps using `NotificationEngine.serial {}` and injected clocks (`nowMs`, `nowElapsedMs`). Layer 3 uses bounded `waitUntil` and Layer 4 uses `wait_until` (`<= 10 s`) strictly for binder/OS dispatch. Tests run sequentially against one AVD without blind retries or skipped assertions; any timing failure aborts and prints `dumpsys` diagnostics for root-cause inspection.

---

## 6. Risk-to-Test Traceability Matrix

| Stated Risk | Design Invariant / Control | Verifying Test(s) | Residual Risk |
|---|---|---|---|
| False suppression of safety / urgent alerts | Fail-open defaults, `KEEP_ORIGINAL` mid-band/uncertain, floors (`90` / `65` / `42`), model cannot override guards | `RankingEvaluationTest`, `NotificationAndroidDeviceSimulationTest` (held-out), `NotificationRankingTest`, `NotificationSemanticFusionTest` | Subtle implicit/multi-turn non-college hazards outside rule coverage remain unpromoted (`KEEP_ORIGINAL`), bounded by manual/field review |
| Marketing / false-positive urgent alerts | Clause-level marketing vs action filter, `CollegeNotificationContext` anchor/question/joke guards | `CollegeNotificationContextTest`, `NotificationSemanticsTest`, `NotificationAndroidDeviceSimulationTest` | Novel adversarial promo copy can trigger `KEEP_ORIGINAL`; direct urgent spoofing stays bounded by OOD/margin gates |
| Lost message if source cancel fails or race hits | Upsert/repost alongside `cancelSource`; rollback on `false`; `isCurrent()` pre-cancel check | `NotificationEngineSimulationTest`, `AttuneNotificationListenerConcurrencyTest` | Narrow binder check-then-act window can transiently show a duplicate alert; never drops silently |
| Duplicate or stale repost bursts / queue overflow | 60 s cooldown (`PRIORITY_QUIET`), `ContentSignature` dedupe, `5 s` expiry, `32`-slot fail-open backlog (`34th` rejected) | `NotificationModelStateAndBurstTest`, `NotificationEngineSimulationTest`, `AttuneNotificationListenerConcurrencyTest` | Sustained >32 bursts drop incoming ranking work and leave original notifications untouched |
| Dropped or delayed user tap (`Reply` / `Not important`) | Isolated `priority = 0` `postAction` lane bypasses 32-slot burst cap + `try/finally` `goAsync().finish()` | `AttuneNotificationListenerConcurrencyTest`, `NotificationEngineRepostAndActionInstrumentedTest` | Currently executing ONNX task completes before `priority = 0` tap begins; shutdown triggers fallback |
| Score rule collision or feedback-loop lockout | Strict `score()` -> `ChatRule` -> context -> semantic floor order; `[-20, +20]` cap + 30 d decay | `NotificationRankingTest`, `PersonalizationTest` | Selective-exposure drift under long-term real user behavior is not yet measured longitudinally |
| ONNX desktop-vs-phone ARM64 numeric drift | SHA-256 asset check + on-device CPU parity checks (`<= 0.015f`) including 3 gate boundaries | `SemanticIntentHeadTest`, `BertWordPieceTokenizerTest`, `AndroidNotificationSemanticModelInstrumentedTest` | Tested on one `arm64-v8a` API 35 emulator only; physical SoC/NNAPI variance remains outside CI |
| Raw message / sender leak (disk, history, logcat, upload, JS) | `AndroidKeyStore` AES-GCM (no plaintext), hashed `attune_history.json`, enforced logcat + no-network audits | `NotificationInboxTest`, `NotificationKeystoreAndInboxInstrumentedTest`, `NotificationEngineSimulationTest`, `NotificationLogcatAndApiMatrixTest` | Runtime `ShadowLog` covers Robolectric paths; system-level notification shades depend on OS lockscreen settings |
| Android API-level branching regressions | API-gated `EXTRA_MESSAGING_PERSON` (`28+`), `POST_NOTIFICATIONS` (`33+`), pre-channel (`<26`), `PendingIntent` mutability (`31+`) | `NotificationLogcatAndApiMatrixTest` (`sdk = [24, 28, 33, 34, 35]` and `[24, 26, 31, 35]`) | `targetSdk 36` exceeds Robolectric 4.14.1; real API 24–34 & 36 hardware behavior not in CI |
| Process death, Doze & OEM background kills | Honest `"unavailable"` reply fallback, encrypted reload, `requestRebind`, Doze + `rare` standby test | `NotificationEngineSimulationTest`, `scripts/notify-emulator-e2e.sh` | MIUI/ColorOS/OneUI proprietary background killers require manual [`PRIORITY_INBOX_DEVICE_TESTS.md`](./PRIORITY_INBOX_DEVICE_TESTS.md) runs |
| Live listener-to-repost cross-UID `PendingIntent` path | `AttuneNotificationListenerService` + direct `contentIntent` handoff | Layer 3 `REPOST_ATTUNE` (same-UID `PendingIntent`) + Layer 4 E2E (`KEEP_ORIGINAL` / `CANCEL_TO_DIGEST`) | Cross-UID third-party `REPOST_ATTUNE` end-to-end (WhatsApp/Telegram/Gmail) is manual only |
| Unbounded `priority = 0` third-party removal churn | Background `priority = 1` still fails open via `5 s` expiry | `AttuneNotificationListenerConcurrencyTest` | High-rate external `onNotificationRemoved` churn can grow `priority = 0` and delay ranking; per-key removal coalescing is a future optimization |
| Tokenizer golden provenance vs Hugging Face | `BertWordPieceTokenizerTest` verifies 119,547-token `vocab.txt` parity against checked-in golden fixture | `BertWordPieceTokenizerTest` | [`tokenizer_golden.json`](../../../../../models/notification/tokenizer_golden.json) is a checked-in fixture without an automated Python re-generation check (unlike `test_intent_head.py`) |
| Academic cancellation vs general `CANCELLED_OR_RESOLVED` boundary | `CollegeNotificationContext` elevates anchored academic cancellations; resolved hazards stay non-elevated | `CollegeNotificationContextTest`, `NotificationAndroidDeviceSimulationTest` | `0/13` held-out false-promotion figure applies to synthetic non-academic resolved hazards, not class cancellations |
| Untested JSX UI copy, dialogs, and filters | Pure mappers & hydration verified; `clearAll` deletes all 6 states in Kotlin | `notifyMapping.test.ts`, `nativeHydration.notify.test.ts`, `NotificationEngine.clearAll` | React Native views/modals in `notify.tsx` are manually verified in-app (no Jest/RNTL component suite) |

---

## 7. Running the Suites

- **Full 4-layer suite with emulator setup/boot (recommended)**:
  ```bash
  ./scripts/setup-and-test-priority-inbox-emulator.sh
  ```
- **Full 4-layer suite on an attached physical phone or already-running emulator**:
  ```bash
  ./scripts/test-priority-inbox.sh --no-boot
  ```
- **No-device fast loop (Emoji guard + TS/Vitest/lint + 210 Kotlin JVM/Robolectric/ONNX executions)**:
  ```bash
  npm run check:emoji && \
  (cd apps/mobile && npm run typecheck && npm test && npm run lint) && \
  (cd apps/mobile/android && ./gradlew :attune-native:testDebugUnitTest --tests "app.attune.attunenative.notification.*" --console=plain)
  ```
- **Python offline intent head artifact parity suite (requires `requirements-intent-head.txt`)**:
  ```bash
  python3 ./models/notification/test_intent_head.py
  ```

---

## 8. Verified Run Results (`2026-12-07`)

- **Full 4-Layer Verification (`aman`, post-`v3_clean` OOD calibration + surgical fusion/context/question fixes)**: Ran `./scripts/test-priority-inbox.sh --no-boot`, `:attune-native:testDebugUnitTest` (`63` classes / `692` tests total; `19` `notification.*` classes / `220` tests), `models/notification/test_intent_head.py` (`5/5` tests), `intent_head_contrastive_v3_clean.json` (`gate_calibration` `ood_rejection_rate=96.875%`, `accepted_accuracy=95.65%`, `259` feasible candidates), plus `300`- and `500`-input disjoint unseen stress suites (`0` false suppressions, `0` false promotions across both; `300`: `URGENT_EMAIL 50/50`, `URGENT_CHAT 41/50`, `LOW_PROMO 45/50` digest, `AMBIGUOUS 50/50`; `500`: `URGENT_EMAIL 82/85`, `URGENT_CHAT 67/85`, `LOW_PROMO 76/85` digest, `AMBIGUOUS 80/80`).
- **Tested Debug APK (`app-debug.apk`) SHA-256**: `3e043fdf6354fa0dd3a56bcf972ed1028fc93e908cb6a3b688109b6c6b98eda3`
- **Tested `androidTest` APK (`attune-native-debug-androidTest.apk`) SHA-256**: `b7cb2734c4e191f7176ea63868f35076c4bf4f3a20c425a61544dea0bef71ed8`
- **Environment**: Apple Silicon macOS host + `attune_api35` (`arm64-v8a` Android 15 / API 35 emulator) via `./scripts/test-priority-inbox.sh --no-boot`

| Check / Suite | Environment | Result | Notes |
|---|---|---|---|
| `npm run check:emoji` | macOS Node v20 | **5 passed, 0 failed** | `0` authored emoji across `390` text files (pinned vocabulary/lockfiles excluded) |
| TypeScript (`tsc --noEmit`) | macOS | **Passed** | Exit `0` |
| Vitest (`vitest run`) | macOS | **27 files / 194 tests passed** | `0` skipped, `0` failed (includes `12` Priority Inbox tests: `9` `notifyMapping` + `3` `nativeHydration.notify`) |
| ESLint (`expo lint`) | macOS | **Passed** | Exit `0` |
| Kotlin JVM + Robolectric + Desktop ONNX + LightGBM (`:attune-native:testDebugUnitTest`) | JVM + Robolectric (`sdk` 24–35) + `onnxruntime` CPU | **692 executions passed across 63 classes (220 across 19 `notification.*` classes)** | `0` skipped, `0` failed; includes `51`-case set, held-out `32`-case SHA-256 benchmark (`0` false suppress, `0` false promote), `>= 128`-token long email head+tail test, reminder/conditional/countdown polarity tests, `LightGBM` `ranker_golden.json` `< 1e-4` parity, Gmail interview & question E2E simulation, and static no-logcat/no-network + `ShadowLog` audit |
| Android Instrumented (`:attune-native:connectedDebugAndroidTest`, `notification` package) | `attune_api35` (`arm64-v8a` Android 15 emulator) | **6 tests passed across 4 classes** | `0` skipped, `0` failed; includes `AndroidKeyStore` AES-GCM, `REPOST_ATTUNE` direct `contentIntent.isActivity` + `PendingIntent` actions, and on-device ONNX parity across core + OOD/boundary probes (**observed `ONNX_DEVICE_MAX_DELTA=0.01983416`**) |
| Emulator E2E (`scripts/notify-emulator-e2e.sh`) | `attune_api35` (`arm64-v8a` Android 15 emulator) | **8 passed, 0 failed, 0 skipped** | All 8 checks verified (`adaptation_enabled=true`, listener bound, English & Hinglish `KEEP_ORIGINAL / priority_kept_in_android` retention, promo digest hold, ambiguous keep, process kill rebind + digest survival, forced Doze + `rare` standby bucket) |
| `models/notification/test_intent_head.py` | Clean Python venv (`models/.venv`) | **5 passed, 0 failed** | `Ran 5 tests in 0.009s`, `OK`; verifies SHA-256 binding (`intent_head.json`, `manifest.json`, `intent_head_golden.json`) and numerical parity |
| Physical OEM / API 24–34 & 36 devices | Real phones | **Manual checklist only** | Covered by [`PRIORITY_INBOX_DEVICE_TESTS.md`](./PRIORITY_INBOX_DEVICE_TESTS.md); not executed in automated CI |
| Independent clean-checkout CI runner | Remote CI runner | **Not yet run here** | Above checks executed locally by this coding agent on `aman` |

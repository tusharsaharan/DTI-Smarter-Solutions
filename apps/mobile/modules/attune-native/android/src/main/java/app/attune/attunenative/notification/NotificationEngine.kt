package app.attune.attunenative.notification

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import app.attune.attunenative.context.AndroidContextSnapshotProvider
import app.attune.attunenative.context.InterruptibilityClassifier
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.attune.attunenative.AttuneEventHub
import app.attune.attunenative.R
import app.attune.attunenative.history.NativeHistoryStore
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Lets the engine remove a source notification through the bound listener. */
fun interface SourceController {
  fun cancelSource(key: String): Boolean
}

/**
 * Sense -> understand -> adapt for notifications, plus every action taken on Attune's own
 * notifications and from the app. All work runs on ONE background thread so bursts, removals,
 * reconnect reconciliation and UI actions are applied strictly in order.
 */
class NotificationEngine internal constructor(
  private val context: Context,
  private val cipher: PayloadCipher = NotificationKeystore.cipher(),
  storageDir: File = context.noBackupFilesDir,
  historyFile: File = context.filesDir.resolve("attune_history.json"),
  private val nowMs: () -> Long = { System.currentTimeMillis() },
  private val contextSignalProvider: () -> NotificationContextSignal = {
    val snapshot = AndroidContextSnapshotProvider(context).snapshot()
    val decision = InterruptibilityClassifier().classify(snapshot)
    NotificationContextSignal(decision.score, snapshot.calendarBusy, decision.reasonCodes)
  }
) {
  private val history = NativeHistoryStore(historyFile, nowMs = nowMs)
  private val inbox = NotificationInboxStore(EncryptedJsonFile(File(storageDir, INBOX_FILE), cipher), nowMs = nowMs)
  private val people = PersonalizationStore(EncryptedJsonFile(File(storageDir, PEOPLE_FILE), cipher))
  private val scorer = NotificationScorer()
  private val semanticModel = AndroidNotificationSemanticModel(context)
  /** Last audible alert per chat; only touched on the worker thread. */
  private val lastAlertAt = object : LinkedHashMap<String, Long>(64, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 256
  }
  private val manager: NotificationManager?
    get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

  private val legacyDigestFile = context.filesDir.resolve(LEGACY_DIGEST_FILE)

  /**
   * Loads the on-device meaning model ahead of the first notification. Without this the model
   * only loaded lazily, so the status stayed "Reduced" until a message happened to need it.
   * Must run on the worker thread (the model is worker-confined).
   */
  fun prepareSemanticModel(): Boolean = semanticModel.prepare().also {
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationSemantics" to NotificationSemanticRuntime.toMap()))
  }

  // ── Sense ────────────────────────────────────────────────────────────────────

  fun onPosted(
    sbn: StatusBarNotification, source: SourceController, allowAlert: Boolean = true,
    canRoute: () -> Boolean = { true },
    recovery: Boolean = false, isCurrent: () -> Boolean = { true }
  ) {
    if (sbn.packageName == context.packageName) return
    val notification = sbn.notification ?: return
    if (notification.extras?.getBoolean(EXTRA_MARKER, false) == true) return
    NotificationListenerHealth.markEvent(context)
    if (!isCurrent() || !NotificationAccessChecker.isEnabled(context) || !NotificationAdaptationSettings.isEnabled(context)) return

    val now = nowMs()
    val packageName = sbn.packageName
    val appCategory = SourceAppCategory.of(packageName)
    val isEmail = appCategory == SourceAppCategory.EMAIL
    val parsed = AndroidNotificationParser.parse(notification, packageName, sbn.postTime)
    if (recovery && (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 ||
        (!parsed.isMessage && !isEmail) || parsed.latestTextForScoring.isBlank() || parsed.latestIsFromUser)) return
    val id = stableNotificationId(sbn.key)
    val previous = history.findNotification(id)
    // Invalidate prior action handles immediately if this source key is reused.
    PendingActionRegistry.remove(id)
    val appLabel = AppLabels.label(context, packageName, appInfoOf(notification))

    // The phone owner wrote the newest message: they already answered in the chat.
    if (parsed.latestIsFromUser) {
      onUserAnswered(id, sbn.key, parsed, previous, appLabel, packageName, sbn.postTime, now)
      return
    }

    val latestMessage = parsed.messages.lastOrNull()
    val signature = ContentSignature.of(packageName, sbn.key, latestMessage, parsed.displayText)
    PendingActionRegistry.put(id, SourceActions.from(notification, packageName, signature))
    val alertKey = parsed.conversationKey ?: id
    val delivery = DeliveryPolicy.decide(previous?.signature, signature, now, lastAlertAt[alertKey])
    val previousReason = previous?.adaptationReason
    val needsPriorityReview = recovery &&
      (previousReason == "unhandled_bundled_messages" || previousReason == "recovered_left_in_place" ||
        (isEmail && previous?.adaptation == NotificationAdaptationAction.KEEP_ORIGINAL &&
          previousReason != "priority_kept_in_android" && CollegeNotificationContext.isShortEmailCancellation(parsed.latestTextForScoring)) ||
        (previous?.adaptation == NotificationAdaptationAction.KEEP_ORIGINAL &&
          previousReason != "priority_kept_in_android" && previous.semanticSource != "context_college" &&
          CollegeNotificationContext.hasTomorrowTypo(parsed.latestTextForScoring)))
    if (delivery.isDuplicate && previous != null && !previous.sourceRemoved && !needsPriorityReview) {
      // An identical repost can carry new platform permissions or unread content. Leave it visible.
      if (isCurrent() && previous.adaptation == NotificationAdaptationAction.KEEP_ORIGINAL) {
        val current = previous.copy(postedAtMs = sbn.postTime)
        if (current.postedAtMs != previous.postedAtMs) history.upsertNotification(current)
        // Kept previews are deliberately absent from disk. Rehydrate only from a live source.
        val preview = current.copy(sender = latestMessage?.senderName, conversation = parsed.chatName, text = parsed.displayText)
        AttuneEventHub.publish("onNotificationRanked", preview.toMap())
      }
      return
    }

    val body = parsed.latestTextForScoring
    val prior = parsed.conversationContext.map { it.text }
    val rules = CollegeNotificationContext.refine(body, NotificationMeaningAnalyzer.analyze(body, prior), isEmail)
    val meaning = NotificationSemanticFusion.combine(rules, if (!rules.canRefineWithModel) null
      else if (prior.isEmpty()) semanticModel.infer(body) else semanticModel.inferContextual(body, prior))
    if (!isCurrent()) return

    val sender = latestMessage?.senderName
    val chatName = parsed.chatName
    val isGroup = parsed.isGroupConversation == true
    val state = touchProfiles(parsed, packageName, appLabel, chatName, sender, now)
    val tier = PersonalizationModel.tierFor(state, parsed.senderKey, parsed.conversationKey).takeUnless { it == SenderTier.UNKNOWN }
      ?: LocalSenderTierResolver.resolve(history.notificationRecords(), parsed.senderKey, parsed.conversationKey)
    val rule = PersonalizationModel.ruleFor(state, parsed.senderKey, parsed.conversationKey)
    val score = scorer.scoreGuarded(
      meaning, body, tier,
      PersonalizationModel.signalFor(state, parsed.senderKey, parsed.conversationKey, now),
      rule, appCategory,
      contextSignalProvider()
    )
    val canPost = AttuneNotificationChannels.canPost(context)
    val adaptationInput = NotificationAdaptationInput(
      score = score.points,
      isSelfNotification = false,
      isOngoing = notification.isOngoingLike(),
      hasContent = parsed.hasDisplayContent,
      hasOpenOriginalFallback = notification.contentIntent != null,
      canPostAttuneNotification = canPost,
      confidence = score.confidence,
      isProtectedCategory = notification.isProtectedCategory() ||
        notification.visibility == Notification.VISIBILITY_SECRET,
      interpretationCertain = !meaning.abstain && body.isNotBlank()
    )
    var decision = NotificationAdaptationPolicy.decide(adaptationInput)
    if (decision.action == NotificationAdaptationAction.REPOST_ATTUNE &&
      !AttuneNotificationChannels.isEnabled(context, AttuneNotificationChannels.PRIORITY)
    ) {
      decision = NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "priority_channel_blocked")
    }

    val bundled = parsed.messages.count { !it.isFromUser } > 1
    val text = parsed.displayText
    val messageAt = latestMessage?.timestampMs
    fun entry(verdict: InboxVerdict) = InboxEntry(
      id = InboxEntry.idFor(id, signature),
      notificationId = id,
      packageName = packageName,
      appLabel = appLabel,
      postedAtMs = sbn.postTime,
      messageAtMs = messageAt,
      chatName = chatName,
      sender = sender,
      isGroup = isGroup,
      text = text,
      verdict = verdict,
      state = InboxState.ACTIVE,
      score = score.points,
      confidence = score.confidence,
      reasonCodes = score.reasonCodes,
      explanation = score.explanation,
      components = score.components,
      senderKey = parsed.senderKey,
      conversationKey = parsed.conversationKey,
      signature = signature,
      updatedAtMs = now
    )

    if (!isCurrent() || !NotificationAdaptationSettings.isEnabled(context) || !NotificationAccessChecker.isEnabled(context)) return
    val reviewOnly = recovery || !canRoute()
    var stored: InboxEntry? = null
    val messaging = parsed.isMessage || appCategory == SourceAppCategory.MESSAGING || isEmail
    val shortEmailNotice = CollegeNotificationContext.EMAIL_CANCELLATION in meaning.reasonCodes
    val copyPriority = messaging && (shortEmailNotice || bundled || reviewOnly || decision.action != NotificationAdaptationAction.REPOST_ATTUNE) &&
      NotificationAdaptationPolicy.canSurfaceInInbox(adaptationInput)
    val outcome = if (copyPriority) {
      // Surface the latest message inside Attune without replacing a bundle or sending a second alert.
      val candidate = entry(InboxVerdict.PRIORITY).copy(sourceRetained = true)
      val existing = inbox.find(candidate.id)
      stored = existing?.takeIf { it.isActive } ?: candidate.takeIf { existing == null && inbox.upsert(it) }
      if (stored == null && existing == null) keep("inbox_storage_unavailable") else keep("priority_kept_in_android")
    } else if (bundled) {
      cancelPriority(id)
      keep("bundled_original")
    } else if (reviewOnly) {
      if (decision.action == NotificationAdaptationAction.KEEP_ORIGINAL) decision
      else keep("reviewed_original")
    } else when (decision.action) {
      NotificationAdaptationAction.REPOST_ATTUNE -> {
        val candidate = entry(InboxVerdict.PRIORITY)
        val alert = allowAlert && delivery.alert
        when {
          !inbox.upsert(candidate) -> keep("inbox_storage_unavailable")
          !isCurrent() || !runCatching {
            postPriority(candidate, notification.contentIntent, alert, notification.visibility)
          }.getOrDefault(false) -> {
            inbox.remove(candidate.id)
            keep("attune_repost_unavailable")
          }
          !source.cancelSource(sbn.key) -> {
            cancelPriority(candidate.notificationId)
            inbox.remove(candidate.id)
            keep("source_changed")
          }
          else -> {
            if (alert) lastAlertAt[alertKey] = now
            stored = candidate
            decision
          }
        }
      }
      NotificationAdaptationAction.CANCEL_TO_DIGEST -> {
        val candidate = entry(InboxVerdict.HELD)
        when {
          !AttuneNotificationChannels.isEnabled(context, AttuneNotificationChannels.DIGEST) -> keep("digest_channel_blocked")
          !inbox.upsert(candidate) -> keep("inbox_storage_unavailable")
          !isCurrent() || !runCatching { refreshDigestSummary(candidate.id) }.getOrDefault(false) || !source.cancelSource(sbn.key) -> {
            inbox.remove(candidate.id)
            refreshDigestSummary()
            keep("digest_delivery_unavailable")
          }
          else -> {
            stored = candidate
            decision
          }
        }
      }
      NotificationAdaptationAction.KEEP_ORIGINAL -> {
        // The source notification is visible again and lists the chat's unread messages, so an
        // older Attune alert for the same chat would now be a duplicate.
        cancelPriority(id)
        decision
      }
      NotificationAdaptationAction.IGNORE_SELF -> return
    }

    val record = NotificationRecord(
      id = id,
      packageName = packageName,
      postedAtMs = sbn.postTime,
      senderTier = tier,
      urgencyScore = score.urgencyScore,
      baseScore = score.basePoints,
      score = score.points,
      reasonCodes = score.reasonCodes,
      feedback = previous?.feedback ?: NotificationFeedback.NONE,
      feedbackAtMs = previous?.feedbackAtMs,
      senderKey = parsed.senderKey,
      conversationKey = parsed.conversationKey,
      isMessage = parsed.isMessage,
      adaptation = outcome.action,
      adaptationReason = outcome.reasonCode,
      hasOpenOriginalFallback = notification.contentIntent != null,
      confidence = score.confidence,
      signature = signature,
      lastMessageAtMs = listOfNotNull(previous?.lastMessageAtMs, messageAt).maxOrNull(),
      latestEntryId = stored?.id,
      appLabel = appLabel,
      sourceRemoved = false,
      explanation = score.explanation,
      sender = sender,
      conversation = chatName,
      text = text,
      semanticIntent = meaning.intent.name,
      semanticConfidence = meaning.confidence,
      semanticSource = meaning.source
    )
    history.upsertNotification(record)
    AttuneEventHub.publish("onNotificationRanked", record.toMap() + mapOf("entry" to stored?.let(::entryMap)))
  }

  fun onRemoved(sbn: StatusBarNotification, reason: Int) {
    if (sbn.packageName == context.packageName) {
      onOwnNotificationRemoved(sbn, reason)
      return
    }
    if (reason == NotificationListenerService.REASON_LISTENER_CANCEL) return // Attune removed it.
    val id = stableNotificationId(sbn.key)
    val record = history.findNotification(id)
    if (record != null && record.postedAtMs > sbn.postTime) return
    PendingActionRegistry.remove(id)
    val inboxChanged = inbox.reconcileRetainedSources(sbn.postTime) { it != id }
    if (record == null) {
      if (inboxChanged) publishInboxChanged()
      return
    }
    val now = nowMs()
    val learned = when (reason) {
      NotificationListenerService.REASON_CLICK -> FeedbackKind.OPENED
      NotificationListenerService.REASON_CANCEL, NotificationListenerService.REASON_CANCEL_ALL -> FeedbackKind.DISMISSED
      else -> null
    }
    if (learned != null) {
      people.update {
        PersonalizationModel.recordFeedback(it, recordEventId(record), record.senderKey, record.conversationKey, learned, now)
      }
    }
    if (reason == NotificationListenerService.REASON_APP_CANCEL || reason == NotificationListenerService.REASON_APP_CANCEL_ALL ||
      reason == NotificationListenerService.REASON_CLICK
    ) {
      // The source app withdrew it (usually: read in the app or on another device).
      val stale = inbox.setStateForNotification(id, setOf(InboxState.ACTIVE), InboxState.READ_ELSEWHERE)
      if (stale.isNotEmpty()) {
        cancelPriority(id)
        refreshDigestSummary()
      }
    }
    history.upsertNotification(record.copy(sourceRemoved = true, feedback = learned?.asRecordFeedback() ?: record.feedback))
    publishInboxChanged()
  }

  fun reconcileOriginals(active: List<StatusBarNotification>, sampledAt: Long) {
    val activeIds = active.mapTo(mutableSetOf()) { stableNotificationId(it.key) }
    val historyChanged = history.reconcileOriginalNotifications(activeIds, sampledAt)
    val inboxChanged = inbox.reconcileRetainedSources(sampledAt) { it in activeIds }
    if (historyChanged || inboxChanged) publishInboxChanged()
  }

  /** After (re)binding, drop stale Attune alerts. External messages are reviewed separately. */
  fun reconcile(active: List<StatusBarNotification>, isCurrent: () -> Boolean) {
    AttuneNotificationChannels.ensure(context)
    // Binding does not establish freshness of the already visible source notifications.
    if (!isCurrent()) return
    migrateLegacyDigest()
    active.filter { it.packageName == context.packageName }.forEach { own ->
      val tag = own.tag ?: return@forEach
      if (tag.startsWith(TAG_PRIORITY_PREFIX) && inbox.activePriorityFor(tag.removePrefix(TAG_PRIORITY_PREFIX)) == null) {
        runCatching { manager?.cancel(tag, NOTIFY_ID) }
      }
    }
    refreshDigestSummary()
    publishInboxChanged()
  }

  // ── Actions from Attune's notifications and the app ────────────────────────────

  private fun currentActions(
    id: String, entry: InboxEntry?, record: NotificationRecord? = null
  ): SourceActions? {
    val signature = entry?.signature ?: (record ?: history.findNotification(id))?.signature ?: return null
    return PendingActionRegistry.get(id)?.takeIf { it.signature == signature }
  }

  /** Opens the original chat (or, after a restart, the source app). */
  fun open(id: String, launcher: Context?): String {
    val entry = inbox.find(id)
    val notificationId = entry?.notificationId ?: id
    val record = history.findNotification(notificationId)
    val packageName = entry?.packageName ?: record?.packageName ?: return "unavailable"
    val target = launcher ?: context
    val contentIntent = currentActions(notificationId, entry, record)?.contentIntent
    val result = when {
      contentIntent != null && sendActivityIntent(contentIntent, target) -> "opened_original"
      launchApp(packageName, target) -> "opened_app"
      else -> return "unavailable"
    }
    val now = nowMs()
    // Opening the chat itself reads every unread message of it.
    val affected = if (result == "opened_original") {
      inbox.forNotification(notificationId).filter { it.isActive }
    } else {
      listOfNotNull(entry?.takeIf { it.isActive })
    }
    affected.forEach { learn(it, FeedbackKind.OPENED, now); inbox.setState(it.id, InboxState.OPENED) }
    if (entry == null && record != null) learnRecord(record, FeedbackKind.OPENED, now)
    if (inbox.activePriorityFor(notificationId) == null) cancelPriority(notificationId)
    refreshDigestSummary()
    publishInboxChanged()
    return result
  }

  /** Sends a reply through the source app's own RemoteInput. */
  fun reply(id: String, text: String): String {
    val trimmed = text.trim().take(4_000)
    if (trimmed.isEmpty()) return "empty"
    val entry = inbox.find(id)
    val notificationId = entry?.notificationId ?: id
    val action = currentActions(notificationId, entry)?.reply ?: return "unavailable"
    val inputs = action.remoteInputs?.filter { it.allowFreeFormInput }?.takeIf { it.isNotEmpty() }?.toTypedArray() ?: return "unavailable"
    val fillIn = Intent()
    val results = Bundle().apply { inputs.forEach { putCharSequence(it.resultKey, trimmed) } }
    RemoteInput.addResultsToIntent(inputs, fillIn, results)
    val sent = runCatching { action.actionIntent.send(context, 0, fillIn); true }.getOrDefault(false)
    if (!sent) return "failed"
    val now = nowMs()
    inbox.forNotification(notificationId).filter { it.isActive }.forEach {
      learn(it, FeedbackKind.REPLIED, now)
      inbox.setState(it.id, InboxState.REPLIED)
    }
    history.findNotification(notificationId)?.let { history.upsertNotification(it.copy(feedback = NotificationFeedback.REPLIED)) }
    cancelPriority(notificationId)
    refreshDigestSummary()
    publishInboxChanged()
    return "sent"
  }

  /** "Mark as read": forwards the source app's own action when it exists, then clears Attune's copy. */
  fun markRead(id: String): Boolean {
    val entry = inbox.find(id)
    val notificationId = entry?.notificationId ?: id
    val forwarded = currentActions(notificationId, entry)?.markRead?.actionIntent
      ?.let { runCatching { it.send(); true }.getOrDefault(false) } ?: false
    if (!forwarded) return false
    val now = nowMs()
    inbox.forNotification(notificationId).filter { it.isActive }.forEach {
      learn(it, FeedbackKind.OPENED, now)
      inbox.setState(it.id, InboxState.OPENED)
    }
    cancelPriority(notificationId)
    refreshDigestSummary()
    publishInboxChanged()
    return forwarded
  }

  /** Explicit or implicit feedback on one message; returns the re-scored message for the screen. */
  fun feedback(id: String, kind: FeedbackKind): Map<String, Any?>? {
    val now = nowMs()
    val entry = inbox.find(id)
    if (entry != null) {
      val state = people.update {
        PersonalizationModel.recordFeedback(it, entry.id, entry.senderKey, entry.conversationKey, kind, now)
      }
      val rescored = rescore(entry.explanation, entry.packageName, entry.senderKey, entry.conversationKey, state, now)
      val verdict = when (kind) {
        FeedbackKind.MARKED_IMPORTANT -> InboxVerdict.PRIORITY
        FeedbackKind.MARKED_NOT_IMPORTANT -> InboxVerdict.HELD
        else -> entry.verdict
      }
      val updated = inbox.update(entry.id) {
        it.copy(
          verdict = verdict,
          state = if (kind.isExplicit) InboxState.ACTIVE else it.state,
          score = rescored.points,
          confidence = rescored.confidence,
          reasonCodes = rescored.reasonCodes,
          explanation = rescored.explanation,
          components = rescored.components,
          updatedAtMs = now
        )
      } ?: return null
      history.findNotification(entry.notificationId)?.let { history.upsertNotification(it.withFeedback(kind.asRecordFeedback(), now)) }
      if (kind == FeedbackKind.MARKED_NOT_IMPORTANT && inbox.activePriorityFor(entry.notificationId) == null) {
        cancelPriority(entry.notificationId)
      }
      refreshDigestSummary()
      publishInboxChanged()
      return entryMap(updated)
    }

    val record = history.findNotification(id) ?: return null
    val state = people.update {
      PersonalizationModel.recordFeedback(it, recordEventId(record), record.senderKey, record.conversationKey, kind, now)
    }
    val rescored = rescore(record.explanation, record.packageName, record.senderKey, record.conversationKey, state, now)
    val updated = record.copy(
      feedback = kind.asRecordFeedback(),
      feedbackAtMs = now,
      score = rescored.points,
      baseScore = rescored.basePoints,
      confidence = rescored.confidence,
      reasonCodes = rescored.reasonCodes,
      explanation = rescored.explanation
    )
    history.upsertNotification(updated)
    publishInboxChanged()
    return updated.toMap()
  }

  fun setTier(key: String, tier: SenderTier?): Map<String, Any?>? {
    val state = people.update { PersonalizationModel.setTier(it, key, tier) }
    rescoreActive(key, state)
    return state.profiles[key]?.let { profileMap(it, state) }
  }

  fun setRule(key: String, rule: ChatRule?): Map<String, Any?>? {
    val state = people.update { PersonalizationModel.setRule(it, key, rule) }
    rescoreActive(key, state)
    return state.profiles[key]?.let { profileMap(it, state) }
  }

  fun peopleList(): List<Map<String, Any?>> {
    val state = people.read()
    return state.profiles.values
      .filter { it.kind == "conversation" || it.tier != null || it.rule != null || PersonalizationModel.eventCount(state, it.key) > 0 }
      .sortedByDescending { it.lastSeenAtMs }
      .take(200)
      .map { profileMap(it, state) }
  }

  fun inboxList(limit: Int): List<Map<String, Any?>> {
    migrateLegacyDigest()
    return inbox.all(limit).map(::entryMap)
  }

  fun delete(id: String): Boolean {
    val entry = inbox.find(id)
    if (entry != null) {
      if (!inbox.remove(entry.id)) return false
      people.update { PersonalizationModel.removeEntry(it, entry.id) }
      if (inbox.activePriorityFor(entry.notificationId) == null) cancelPriority(entry.notificationId)
      refreshDigestSummary()
      publishInboxChanged()
      return true
    }
    val record = history.findNotification(id) ?: return false
    inbox.forNotification(id).forEach { removed ->
      if (!inbox.remove(removed.id)) return false
      people.update { PersonalizationModel.removeEntry(it, removed.id) }
    }
    people.update { PersonalizationModel.removeEntry(it, recordEventId(record)) }
    if (!history.deleteNotification(id)) return false
    PendingActionRegistry.remove(id)
    cancelPriority(id)
    refreshDigestSummary()
    publishInboxChanged()
    return true
  }

  /** Deletes every notification record, held/priority message and learned preference. */
  fun clearAll(): Boolean {
    val records = history.clearNotifications()
    val messages = inbox.clear()
    val legacy = clearLegacyDigest()
    val learning = people.clear()
    PendingActionRegistry.clear()
    lastAlertAt.clear()
    cancelAllOwn()
    publishInboxChanged()
    return records && messages && legacy && learning
  }

  fun clearLearning(): Boolean {
    val cleared = people.clear()
    publishInboxChanged()
    return cleared
  }

  /** Called when an in-notification reply could not be forwarded (e.g. after a process restart). */
  fun showReplyFallback(notificationId: String) {
    val entry = inbox.activePriorityFor(notificationId) ?: return
    if (!AttuneNotificationChannels.canPost(context)) return
    val launch = context.packageManager.getLaunchIntentForPackage(entry.packageName)
      ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return
    val app = entry.appLabel ?: entry.packageName
    val notification = builder(AttuneNotificationChannels.PRIORITY_QUIET)
      .setContentTitle(entry.chatName ?: app)
      .setContentText("Couldn't send from here. Tap to reply in $app.")
      .setContentIntent(PendingIntent.getActivity(context, requestCode("fallback", notificationId), launch, immutable()))
      .setAutoCancel(true)
      .setOnlyAlertOnce(true)
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .addExtras(Bundle().apply { putBoolean(EXTRA_MARKER, true) })
      .build()
    runCatching { manager?.notify(TAG_PRIORITY_PREFIX + notificationId, NOTIFY_ID, notification) }
  }

  // ── Internals ────────────────────────────────────────────────────────────────

  private fun onUserAnswered(
    id: String,
    sourceKey: String,
    parsed: ParsedNotification,
    previous: NotificationRecord?,
    appLabel: String?,
    packageName: String,
    postedAtMs: Long,
    now: Long
  ) {
    inbox.forNotification(id).filter { it.isActive }.forEach {
      learn(it, FeedbackKind.REPLIED, now)
      inbox.setState(it.id, InboxState.REPLIED)
    }
    cancelPriority(id)
    refreshDigestSummary()
    val latest = parsed.messages.lastOrNull()
    val signature = ContentSignature.of(packageName, sourceKey, latest, parsed.displayText)
    val base = previous ?: NotificationRecord(
      id = id,
      packageName = packageName,
      postedAtMs = postedAtMs,
      senderTier = SenderTier.UNKNOWN,
      urgencyScore = 0,
      baseScore = NotificationScorer.NEUTRAL,
      score = NotificationScorer.NEUTRAL,
      reasonCodes = emptyList(),
      senderKey = parsed.senderKey,
      conversationKey = parsed.conversationKey,
      isMessage = true
    )
    history.upsertNotification(
      base.copy(
        postedAtMs = postedAtMs,
        feedback = if (previous != null) NotificationFeedback.REPLIED else NotificationFeedback.NONE,
        adaptation = NotificationAdaptationAction.KEEP_ORIGINAL,
        adaptationReason = "you_replied",
        signature = signature,
        lastMessageAtMs = listOfNotNull(previous?.lastMessageAtMs, latest?.timestampMs).maxOrNull(),
        appLabel = appLabel,
        latestEntryId = null
      )
    )
    publishInboxChanged()
  }

  private fun touchProfiles(
    parsed: ParsedNotification,
    packageName: String,
    appLabel: String?,
    chatName: String?,
    sender: String?,
    now: Long
  ): PersonalizationState {
    val current = people.read()
    fun stale(key: String?, name: String?): Boolean {
      if (key == null) return false
      val profile = current.profiles[key] ?: return true
      return now - profile.lastSeenAtMs > PROFILE_TOUCH_INTERVAL_MS || (name != null && profile.displayName != name)
    }
    val conversationStale = stale(parsed.conversationKey, chatName)
    val senderKey = parsed.senderKey?.takeIf { it != parsed.conversationKey }
    val senderStale = stale(senderKey, sender)
    if (!conversationStale && !senderStale) return current
    return people.update { state ->
      var next = state
      if (conversationStale) {
        next = PersonalizationModel.touchProfile(next, parsed.conversationKey, "conversation", packageName, appLabel, chatName, now)
      }
      if (senderStale) {
        next = PersonalizationModel.touchProfile(next, senderKey, "sender", packageName, appLabel, sender, now)
      }
      next
    }
  }

  private fun rescore(
    explanation: List<ExplanationLine>,
    packageName: String,
    senderKey: String?,
    conversationKey: String?,
    state: PersonalizationState,
    now: Long
  ): NotificationScore {
    val codes = explanation.map { it.code }
    val floor = listOf(90, 65, 42).firstOrNull { "semantic_floor_$it" in codes } ?: 0
    val rule = PersonalizationModel.ruleFor(state, senderKey, conversationKey)
    return with(scorer) {
      score(RankingInput(
        understanding = MessageUnderstanding.fromCodes(codes),
        senderTier = PersonalizationModel.tierFor(state, senderKey, conversationKey),
        personal = PersonalizationModel.signalFor(state, senderKey, conversationKey, now),
        rule = if (floor >= 65 && rule == ChatRule.QUIET) ChatRule.AUTO else rule,
        appCategory = SourceAppCategory.of(packageName)
      )).withGuardedFloor(floor, 0, emptyList())
    }
  }

  /** A tag or rule change re-explains the waiting messages of that chat (it does not re-route them). */
  private fun rescoreActive(key: String, state: PersonalizationState) {
    val now = nowMs()
    inbox.all().filter { it.isActive && (it.conversationKey == key || it.senderKey == key) }.forEach { entry ->
      val rescored = rescore(entry.explanation, entry.packageName, entry.senderKey, entry.conversationKey, state, now)
      inbox.update(entry.id) {
        it.copy(
          score = rescored.points,
          confidence = rescored.confidence,
          reasonCodes = rescored.reasonCodes,
          explanation = rescored.explanation,
          components = rescored.components,
          updatedAtMs = now
        )
      }
    }
    publishInboxChanged()
  }

  private fun learn(entry: InboxEntry, kind: FeedbackKind, now: Long) {
    people.update { PersonalizationModel.recordFeedback(it, entry.id, entry.senderKey, entry.conversationKey, kind, now) }
  }

  private fun learnRecord(record: NotificationRecord, kind: FeedbackKind, now: Long) {
    people.update { PersonalizationModel.recordFeedback(it, recordEventId(record), record.senderKey, record.conversationKey, kind, now) }
  }

  private fun FeedbackKind.asRecordFeedback(): NotificationFeedback =
    NotificationFeedback.fromWire(name) ?: NotificationFeedback.NONE

  private fun recordEventId(record: NotificationRecord): String = InboxEntry.idFor(record.id, record.signature.orEmpty())

  private fun onOwnNotificationRemoved(sbn: StatusBarNotification, reason: Int) {
    val tag = sbn.tag ?: return
    if (!tag.startsWith(TAG_PRIORITY_PREFIX)) return
    val kind = when (reason) {
      NotificationListenerService.REASON_CLICK -> FeedbackKind.OPENED
      NotificationListenerService.REASON_CANCEL, NotificationListenerService.REASON_CANCEL_ALL -> FeedbackKind.DISMISSED
      else -> return // Attune itself, a timeout, or a channel change removed it.
    }
    val notificationId = tag.removePrefix(TAG_PRIORITY_PREFIX)
    val now = nowMs()
    val newState = if (kind == FeedbackKind.OPENED) InboxState.OPENED else InboxState.DISMISSED
    // Tapping opens the chat, which reads all of it; swiping dismisses what the alert showed.
    val affected = inbox.forNotification(notificationId).filter {
      it.isActive && (kind == FeedbackKind.OPENED || it.verdict == InboxVerdict.PRIORITY)
    }
    affected.forEach {
      learn(it, kind, now)
      inbox.setState(it.id, newState)
    }
    history.updateNotificationFeedback(notificationId, kind.asRecordFeedback())
    refreshDigestSummary()
    publishInboxChanged()
  }

  private fun postPriority(
    entry: InboxEntry,
    contentIntent: PendingIntent?,
    alert: Boolean,
    sourceVisibility: Int
  ): Boolean {
    if (contentIntent == null || !AttuneNotificationChannels.canPost(context)) return false
    AttuneNotificationChannels.ensure(context)
    val channel = if (alert) AttuneNotificationChannels.PRIORITY else AttuneNotificationChannels.PRIORITY_QUIET
    if (!AttuneNotificationChannels.isEnabled(context, channel)) return false
    val app = entry.appLabel ?: entry.packageName
    val title = entry.chatName ?: entry.sender ?: app
    val body = if (entry.isGroup && !entry.sender.isNullOrBlank()) "${entry.sender}: ${entry.text}" else entry.text
    val builder = builder(channel)
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(Notification.BigTextStyle().bigText(body))
      .setSubText(app)
      .setContentIntent(contentIntent)
      .setAutoCancel(true)
      .setOnlyAlertOnce(!alert)
      .setWhen(entry.messageAtMs ?: entry.postedAtMs)
      .setShowWhen(true)
      .setCategory(Notification.CATEGORY_MESSAGE)
      .setVisibility(if (sourceVisibility == Notification.VISIBILITY_SECRET) Notification.VISIBILITY_SECRET else Notification.VISIBILITY_PRIVATE)
      .setPublicVersion(publicVersion(channel, "Priority message", "From $app"))
      .addExtras(Bundle().apply {
        putBoolean(EXTRA_MARKER, true)
        putString(EXTRA_ENTRY_ID, entry.id)
      })

    val actions = currentActions(entry.notificationId, entry)
    if (actions?.reply != null) {
      val remoteInput = RemoteInput.Builder(KEY_REPLY).setLabel("Reply to ${entry.chatName ?: app}").build()
      val replyAction = Notification.Action.Builder(
        Icon.createWithResource(context, android.R.drawable.ic_menu_send),
        "Reply",
        actionIntent(NotificationActionReceiver.ACTION_REPLY, entry, mutable = true)
      ).addRemoteInput(remoteInput).setAllowGeneratedReplies(false)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) replyAction.setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
      builder.addAction(replyAction.build())
    }
    if (actions?.markRead != null) {
      val markRead = Notification.Action.Builder(
        Icon.createWithResource(context, android.R.drawable.ic_menu_view),
        "Mark as read",
        actionIntent(NotificationActionReceiver.ACTION_MARK_READ, entry, mutable = false)
      )
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) markRead.setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
      builder.addAction(markRead.build())
    }
    builder.addAction(
      Notification.Action.Builder(
        Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
        "Not important",
        actionIntent(NotificationActionReceiver.ACTION_NOT_IMPORTANT, entry, mutable = false)
      ).build()
    )
    return runCatching {
      manager?.notify(TAG_PRIORITY_PREFIX + entry.notificationId, NOTIFY_ID, builder.build()) ?: return false
      true
    }.getOrDefault(false)
  }

  /** One quiet, always-current summary of everything held - instead of one notification each. */
  fun refreshDigestSummary(requiredEntryId: String? = null): Boolean {
    val manager = manager ?: return false
    val held = inbox.activeHeld().sortedByDescending { it.postedAtMs }
    if (requiredEntryId != null && held.none { it.id == requiredEntryId }) return false
    if (held.isEmpty()) {
      runCatching { manager.cancel(TAG_DIGEST, DIGEST_ID) }
      return true
    }
    if (!AttuneNotificationChannels.canPost(context) ||
      !AttuneNotificationChannels.isEnabled(context, AttuneNotificationChannels.DIGEST)
    ) {
      return false
    }
    val style = Notification.InboxStyle()
    held.take(5).forEach { entry ->
      val from = entry.chatName ?: entry.appLabel ?: entry.packageName
      style.addLine("$from: ${entry.text.lineSequence().firstOrNull().orEmpty()}")
    }
    if (held.size > 5) style.setSummaryText("+${held.size - 5} more in Attune")
    val apps = held.mapNotNull { it.appLabel ?: it.packageName }.distinct().take(3).joinToString(", ")
    val title = if (held.size == 1) "1 notification held for later" else "${held.size} notifications held for later"
    val notification = builder(AttuneNotificationChannels.DIGEST)
      .setContentTitle(title)
      .setContentText(apps)
      .setStyle(style)
      .setNumber(held.size)
      .setContentIntent(openInboxIntent())
      .setOnlyAlertOnce(true)
      .setShowWhen(true)
      .setWhen(held.first().postedAtMs)
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .setPublicVersion(publicVersion(AttuneNotificationChannels.DIGEST, title, "Open Attune to read them"))
      .addExtras(Bundle().apply { putBoolean(EXTRA_MARKER, true) })
      .build()
    return runCatching { manager.notify(TAG_DIGEST, DIGEST_ID, notification); true }.getOrDefault(false)
  }

  private fun cancelPriority(notificationId: String) {
    runCatching { manager?.cancel(TAG_PRIORITY_PREFIX + notificationId, NOTIFY_ID) }
  }

  private fun cancelAllOwn() {
    val manager = manager ?: return
    runCatching {
      manager.activeNotifications.filter { it.tag == TAG_DIGEST || it.tag?.startsWith(TAG_PRIORITY_PREFIX) == true }
        .forEach { manager.cancel(it.tag, it.id) }
    }
  }

  private fun builder(channel: String): Notification.Builder {
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Notification.Builder(context, channel)
    } else {
      @Suppress("DEPRECATION")
      Notification.Builder(context)
    }
    return builder.setSmallIcon(R.drawable.ic_attune_notification)
  }

  private fun publicVersion(channel: String, title: String, text: String): Notification =
    builder(channel).setContentTitle(title).setContentText(text).build()

  private fun actionIntent(action: String, entry: InboxEntry, mutable: Boolean): PendingIntent {
    val intent = Intent(context, NotificationActionReceiver::class.java)
      .setAction(action)
      .setPackage(context.packageName)
      .putExtra(EXTRA_NOTIFICATION_ID, entry.notificationId)
      .putExtra(EXTRA_ENTRY_ID, entry.id)
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or when {
      !mutable -> PendingIntent.FLAG_IMMUTABLE
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> PendingIntent.FLAG_MUTABLE
      else -> 0 // RemoteInput needs the platform's mutable default before Android 12.
    }
    return PendingIntent.getBroadcast(context, requestCode(action, entry.notificationId), intent, flags)
  }

  private fun openInboxIntent(): PendingIntent {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("attune://feature/notify"))
      .setPackage(context.packageName)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    return PendingIntent.getActivity(context, requestCode("open-inbox", ""), intent, immutable())
  }

  private fun immutable(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

  private fun requestCode(action: String, notificationId: String): Int = "$action|$notificationId".hashCode()

  private fun sendActivityIntent(intent: PendingIntent, target: Context): Boolean = runCatching {
    val options = if (Build.VERSION.SDK_INT >= 34) {
      @Suppress("DEPRECATION")
      ActivityOptions.makeBasic()
        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        .toBundle()
    } else {
      null
    }
    intent.send(target, 0, null, null, null, null, options)
    true
  }.getOrDefault(false)

  private fun launchApp(packageName: String, target: Context): Boolean = runCatching {
    val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    target.startActivity(launch)
    true
  }.getOrDefault(false)

  private fun entryMap(entry: InboxEntry): Map<String, Any?> {
    val actions = currentActions(entry.notificationId, entry)
    return entry.toMap() + mapOf(
      "canReply" to (actions?.reply != null),
      "canOpenOriginal" to (actions?.contentIntent != null),
      "canMarkRead" to (actions?.markRead != null)
    )
  }

  private fun profileMap(profile: ChatProfile, state: PersonalizationState): Map<String, Any?> {
    val signal = if (profile.kind == "conversation") {
      PersonalizationModel.signalFor(state, null, profile.key, System.currentTimeMillis())
    } else {
      PersonalizationModel.signalFor(state, profile.key, null, System.currentTimeMillis())
    }
    return mapOf(
      "key" to profile.key,
      "kind" to profile.kind,
      "name" to profile.displayName,
      "packageName" to profile.packageName,
      "appLabel" to profile.appLabel,
      "tier" to (profile.tier ?: SenderTier.UNKNOWN).name,
      "rule" to (profile.rule ?: ChatRule.AUTO).name,
      "learnedPoints" to signal.points,
      "responses" to PersonalizationModel.eventCount(state, profile.key),
      "lastSeenAtMs" to profile.lastSeenAtMs
    )
  }

  private fun publishInboxChanged() {
    AttuneEventHub.publish("onInboxChanged", mapOf("atMs" to System.currentTimeMillis()))
  }

  private fun keep(reason: String) = NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, reason)

  private fun appInfoOf(notification: Notification): ApplicationInfo? = runCatching {
    @Suppress("DEPRECATION")
    notification.extras?.getParcelable<ApplicationInfo>("android.appInfo")
  }.getOrNull()

  private fun Notification.isOngoingLike(): Boolean {
    val protectedFlags = Notification.FLAG_ONGOING_EVENT or
      Notification.FLAG_FOREGROUND_SERVICE or
      Notification.FLAG_GROUP_SUMMARY or
      Notification.FLAG_NO_CLEAR
    return flags and protectedFlags != 0
  }

  /** Calls, alarms, navigation, media and similar are never hidden or reposted. */
  private fun Notification.isProtectedCategory(): Boolean {
    if (fullScreenIntent != null) return true
    val template = extras?.getString(Notification.EXTRA_TEMPLATE).orEmpty()
    if (template.contains("MediaStyle") || template.contains("CallStyle")) return true
    return category in PROTECTED_CATEGORIES
  }

  private fun migrateLegacyDigest() {
    if (!legacyDigestFile.exists()) return
    runCatching {
      if (legacyDigestFile.length() > 16L * 1024 * 1024) return
      val entries = LegacyNotificationDigest.parse(legacyDigestFile.readText(), System.currentTimeMillis())
      if (inbox.importLegacy(entries)) clearLegacyDigest()
    }
  }

  private fun clearLegacyDigest(): Boolean = runCatching {
    val directory = legacyDigestFile.parentFile ?: return@runCatching false
    val files = directory.listFiles { file ->
      file.name == LEGACY_DIGEST_FILE || file.name == "$LEGACY_DIGEST_FILE.tmp" ||
        file.name.startsWith("$LEGACY_DIGEST_FILE.corrupt.")
    } ?: return@runCatching false
    files.map { !it.exists() || it.delete() }.all { it }
  }.getOrDefault(false)

  companion object {
    const val EXTRA_MARKER = "app.attune.attunenative.notification.ATTUNE_REPOST"
    const val EXTRA_ENTRY_ID = "app.attune.attunenative.notification.ENTRY_ID"
    const val EXTRA_NOTIFICATION_ID = "app.attune.attunenative.notification.NOTIFICATION_ID"
    const val KEY_REPLY = "attune_reply"
    const val TAG_PRIORITY_PREFIX = "attune:"
    const val TAG_DIGEST = "attune-digest"
    const val NOTIFY_ID = 1
    const val DIGEST_ID = 2
    private const val LEGACY_DIGEST_FILE = "attune_notification_digest.json"
    private const val INBOX_FILE = "attune_notification_inbox.bin"
    private const val PEOPLE_FILE = "attune_notification_people.bin"
    private const val PROFILE_TOUCH_INTERVAL_MS = 60L * 60 * 1000

    private val PROTECTED_CATEGORIES = setOf(
      Notification.CATEGORY_CALL,
      Notification.CATEGORY_ALARM,
      Notification.CATEGORY_NAVIGATION,
      Notification.CATEGORY_TRANSPORT,
      Notification.CATEGORY_PROGRESS,
      Notification.CATEGORY_SERVICE,
      Notification.CATEGORY_SYSTEM,
      Notification.CATEGORY_STATUS,
      Notification.CATEGORY_ERROR,
      Notification.CATEGORY_EVENT,
      Notification.CATEGORY_REMINDER,
      "missed_call",
      "stopwatch",
      "location_sharing",
      "workout"
    )

    private const val MAX_QUEUED_POSTS = 32
    private val sequence = AtomicLong(0L)
    private val queuedPosts = AtomicInteger(0)

    private class PrioritizedTask(
      val priority: Int,
      val order: Long,
      private val target: Runnable
    ) : Runnable, Comparable<PrioritizedTask> {
      override fun run() = target.run()
      override fun compareTo(other: PrioritizedTask): Int {
        val byPriority = priority.compareTo(other.priority)
        return if (byPriority != 0) byPriority else order.compareTo(other.order)
      }
    }

    private val worker: ExecutorService = ThreadPoolExecutor(
      1, 1, 0L, TimeUnit.MILLISECONDS,
      PriorityBlockingQueue<Runnable>(),
      { runnable -> Thread(runnable, "attune-notifications").apply { isDaemon = true } }
    )

    @Volatile private var instance: NotificationEngine? = null

    fun get(context: Context): NotificationEngine = instance ?: synchronized(this) {
      instance ?: NotificationEngine(context.applicationContext).also { instance = it }
    }

    internal fun setInstanceForTest(testInstance: NotificationEngine?) {
      synchronized(this) { instance = testInstance }
    }

    /** Queue background notification work (priority 1); fails open when 32 backlog slots are full. */
    fun post(block: () -> Unit): Boolean {
      if (queuedPosts.incrementAndGet() > MAX_QUEUED_POSTS) {
        queuedPosts.decrementAndGet()
        return false
      }
      val task = PrioritizedTask(priority = 1, order = sequence.getAndIncrement()) {
        queuedPosts.decrementAndGet()
        runCatching(block)
      }
      return try {
        worker.execute(task)
        true
      } catch (_: Throwable) {
        queuedPosts.decrementAndGet()
        false
      }
    }

    /** Queue user actions or removals (priority 0); bypasses the 32-slot background burst cap. */
    fun postAction(block: () -> Unit): Boolean {
      val task = PrioritizedTask(priority = 0, order = sequence.getAndIncrement()) {
        runCatching(block)
      }
      return try {
        worker.execute(task)
        true
      } catch (_: Throwable) {
        false
      }
    }

    /** Run in order with pending rankings and wait (used by app calls). */
    fun <T> serial(block: () -> T): T {
      val future = CompletableFuture<T>()
      worker.execute(PrioritizedTask(priority = 1, order = sequence.getAndIncrement()) {
        try {
          future.complete(block())
        } catch (t: Throwable) {
          future.completeExceptionally(t)
        }
      })
      return try {
        future.get(20, TimeUnit.SECONDS)
      } catch (e: ExecutionException) {
        throw (e.cause ?: e)
      }
    }
  }
}

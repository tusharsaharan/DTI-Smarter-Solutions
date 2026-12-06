package app.attune.attunenative.focus

import android.app.NotificationManager
import android.content.Context
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import app.attune.attunenative.AttuneEventHub
import app.attune.attunenative.context.AndroidContextSnapshotProvider
import app.attune.attunenative.context.ContextSnapshot
import app.attune.attunenative.context.FocusActivitySignal
import app.attune.attunenative.context.FocusPlaceAnchor
import app.attune.attunenative.context.FocusPlaceSource
import app.attune.attunenative.dnd.AndroidDndPolicyController
import app.attune.attunenative.dnd.DndPlatform
import app.attune.attunenative.dnd.DndPolicySnapshot
import app.attune.attunenative.dnd.DndRequest
import app.attune.attunenative.dnd.DndResult
import app.attune.attunenative.dnd.DndNotificationPolicy
import app.attune.attunenative.dnd.FocusPolicyMapper
import app.attune.attunenative.history.NativeHistoryStore
import java.time.ZoneId
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

/**
 * Single-process transaction owner for reviewed timetable, local training, warning and DND.
 * All public/receiver/timer paths use the same lock. Pending warnings are NEVER persisted;
 * a durable occurrence suppression is written before posting, preventing crash/reboot replay.
 *
 * Android docs: developer.android.com/develop/background-work/services/alarms/schedule
 * and developer.android.com/reference/android/app/NotificationManager#setInterruptionFilter(int).
 * Android 15+ activation/restoration is the app's implicit zen rule, not the global filter.
 */
class FocusRuntime private constructor(private val context: Context) {
  private val store = FocusStore(context)
  private var state = store.load()
  private val platform = FocusPlatform(context)
  private val controller = AndroidDndPolicyController(context)
  private val provider = AndroidContextSnapshotProvider(context, includeCalendarBoundaries = true,
    includeFocusSignals = true, focusPlace = { state.place })
  private val history by lazy { NativeHistoryStore(context.filesDir.resolve("attune_history.json")) }
  private val handler = Handler(Looper.getMainLooper())
  private var deadlineTask: Runnable? = null
  private var warningCheckTask: Runnable? = null
  private var endTask: Runnable? = null
  private val restorationAlarm = FocusRestorationAlarm()
  private var endAlarmRetryAtMs = 0L
  private var restoreRetryAtMs = 0L
  private var pending: FocusPending? = null
  private var posting: FocusPending? = null
  private var latestPrediction: FocusPrediction? = null
  private var latestContext: ContextSnapshot? = null
  private var placeChange = 0L
  private var capturedAtMs = 0L
  private var runtimeStatus = "not_evaluated"
  private var reason = if (store.readFailed) "encrypted_store_unavailable" else "not_evaluated"
  private var storageFailed = store.readFailed
  private var lastWallMs = System.currentTimeMillis()
  private var lastElapsedMs = SystemClock.elapsedRealtime()
  private var observationGapOwner: String? = null
  private var calendarWakeAtMs: Long? = null
  private val calendarRefresh = Runnable { FocusReceiverExecutor.executor.execute { evaluate() } }
  private val calendarObserver = object : ContentObserver(handler) {
    override fun onChange(selfChange: Boolean) {
      handler.removeCallbacks(calendarRefresh)
      handler.postDelayed(calendarRefresh, 250L)
    }
  }
  private var observingCalendar = false

  init {
    // Old notifications/alarms are not evidence that this process showed a fresh warning.
    platform.cancelWarning()
    platform.cancel(FocusPlatform.DEADLINE)
    // API 29+ also delivers these protected broadcasts to the manifest receiver with DND access.
    // Older devices need an application-scoped observer, independent of the UI lifecycle.
    if (Build.VERSION.SDK_INT < 29) runCatching {
      context.registerReceiver(FocusDndChangeReceiver(), IntentFilter().apply {
        addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
        addAction(NotificationManager.ACTION_NOTIFICATION_POLICY_CHANGED)
      })
    }
    // A dead process may have missed an external Off->On sequence on the global API. Never
    // restore across that observation gap solely because the final filter looks unchanged.
    state.owned?.takeIf { FocusOwnershipSafety.relinquishAfterObservationGap(implicitZenMode(), it) }?.let { own ->
      // Even failed cleanup cannot authorize a system write through an unobserved ownership gap.
      observationGapOwner = own.id
      if (clearMatchedSnapshot(own)) persist(state.copy(owned = null,
        cooldownUntilMs = System.currentTimeMillis() + SKIP_COOLDOWN_MS))
      reason = "dnd_observation_gap_preserved"
    }
  }

  internal fun ambientScheduleAndPlace() = synchronized(LOCK) {
    Triple(state.schedule, state.place, placeChange)
  }

  fun status(readContextWhenDisabled: Boolean = false): Map<String, Any?> = synchronized(LOCK) {
    evaluateLocked()
    statusMap(if (readContextWhenDisabled && !state.enabled) freshContext() else latestContext)
  }

  fun configure(enabled: Boolean, allowPrioritySenders: Boolean = true,
    allowRepeatCallers: Boolean = true): Boolean = synchronized(LOCK) {
    if (state.enabled == enabled && state.allowPrioritySenders == allowPrioritySenders &&
      state.allowRepeatCallers == allowRepeatCallers && state.owned?.policyUpdatePending != true) {
      evaluateLocked()
      return@synchronized !storageFailed
    }
    val exceptionsChanged = state.allowPrioritySenders != allowPrioritySenders || state.allowRepeatCallers != allowRepeatCallers
    invalidatePending("focus_rules_changed")
    val saved = persist(state.copy(enabled = enabled, allowPrioritySenders = allowPrioritySenders,
      allowRepeatCallers = allowRepeatCallers, ruleRevision = newId()))
    // Disabling/updating automation does not turn off an explicit manual DND session.
    if (state.owned?.origin == "automatic") restoreOwned("focus_rules_changed")
    if (!saved) { cancelFutureEvaluation(); publish(); return@synchronized false }
    val manualRulesApplied = if (state.owned?.origin == "manual" && (exceptionsChanged || state.owned?.policyUpdatePending == true))
      applyManualExceptionRules() else true
    val manualFailureReason = reason
    evaluateLocked()
    if (!manualRulesApplied) { runtimeStatus = "blocked"; reason = manualFailureReason }
    publish()
    manualRulesApplied
  }

  fun saveTimetable(entries: List<TimetableEntry>, validFrom: String,
    validUntil: String): Map<String, Any?> = synchronized(LOCK) {
    val schedule = runCatching { FocusSchedule.create(entries, validFrom, validUntil,
      ZoneId.systemDefault().id, newId()) }.getOrElse {
      return@synchronized statusMap() + mapOf("saved" to false, "error" to (it.message ?: "invalid_timetable"))
    }
    invalidatePending("timetable_changed")
    val now = System.currentTimeMillis()
    val rows = FocusLearning.usable(state.samples.filter { it.source != FocusLabelSource.TIMETABLE_PRIOR } +
      FocusLearning.priors(schedule, now), schedule, now)
    val saved = persist(state.copy(schedule = schedule, timeZone = schedule.timeZone, ruleRevision = newId(), samples = rows,
      model = FocusModel.train(rows, now)))
    if (state.owned?.origin == "automatic") restoreOwned("timetable_changed")
    if (saved) evaluateLocked() else cancelFutureEvaluation()
    publish()
    statusMap() + mapOf("saved" to saved)
  }

  /** Deletes timetable + all learning, disables automation, and preserves explicit manual DND. */
  fun clearLearning(): Boolean = synchronized(LOCK) {
    placeChange++
    invalidatePending("focus_data_cleared")
    cancelFutureEvaluation()
    latestPrediction = null
    latestContext = null
    capturedAtMs = System.currentTimeMillis()
    val saved = persist(FocusDeletionSafety.reset(state, newId(), ZoneId.systemDefault().id))
    if (!saved) state = state.copy(enabled = false) // Fail closed in this process even if deletion could not be committed.
    syncCalendarObserver()
    FocusActivitySignal.setEnabled(context, false)
    if (FocusDeletionSafety.restoreAutomaticOnly(state.owned)) restoreOwned("focus_data_cleared", force = true)
    val complete = FocusDeletionSafety.succeeded(saved, state.owned)
    runtimeStatus = if (!complete) "blocked" else if (state.owned != null) "active" else "disabled"
    reason = if (complete) "focus_data_cleared" else if (!saved) "focus_data_delete_failed" else "dnd_restore_pending"
    // No evaluation/retraining here: a delete must never regenerate priors or arm a warning.
    scheduleOwnedEnd(capturedAtMs)
    publish()
    complete
  }

  fun saveCurrentPlace(): Map<String, Any?> {
    val revision = synchronized(LOCK) { ++placeChange }
    val capture = FocusPlaceSource.capture(context)
    return synchronized(LOCK) {
      if (revision != placeChange) return@synchronized mapOf("saved" to false, "reason" to "focus_place_changed")
      val anchor = capture.anchor ?: return@synchronized mapOf("saved" to false, "reason" to capture.reason)
      changePlace(anchor)
    }
  }

  fun clearPlace(): Map<String, Any?> = synchronized(LOCK) {
    placeChange++
    changePlace(null)
  }

  private fun changePlace(place: FocusPlaceAnchor?): Map<String, Any?> {
    invalidatePending("focus_place_changed")
    val saved = persist(state.copy(place = place, ruleRevision = newId()))
    if (saved) {
      if (state.owned?.origin == "automatic") restoreOwned("focus_place_changed")
      evaluateLocked()
    }
    publish()
    return mapOf("saved" to saved, "reason" to if (!saved) "focus_state_persist_failed" else
      if (place == null) "focus_place_removed" else "focus_place_saved")
  }

  fun skipPending(id: String): Boolean = synchronized(LOCK) {
    val warning = pending ?: posting
    val now = System.currentTimeMillis()
    val elapsed = SystemClock.elapsedRealtime()
    if (!FocusCountdownSafety.canSkip(warning, id, now, elapsed)) return@synchronized false
    warning ?: return@synchronized false
    // Skip confirms the warned context, not whatever happens to be on screen one minute later.
    val sample = FocusSample(newId(), now, warning.prediction.features, false, FocusLabelSource.USER_SKIP,
      decisionKey = warning.prediction.occurrenceKey)
    invalidatePending("prediction_skipped")
    val rows = FocusLearning.usable(state.samples + sample, state.schedule, now)
    val saved = persist(state.copy(samples = rows, model = FocusModel.train(rows, now),
      cooldownUntilMs = max(state.cooldownUntilMs, now + SKIP_COOLDOWN_MS),
      suppressions = suppress(warning.prediction.occurrenceKey, warning.prediction.endAtMs, now)))
    reason = if (saved) "prediction_skipped" else "skip_cancelled_but_feedback_save_failed"
    runtimeStatus = if (saved) "skipped" else "blocked"
    scheduleNext(now)
    publish()
    // The pending action is cancelled even if storage fails; false means feedback was not saved.
    saved
  }

  fun manualDnd(enabled: Boolean, allowPrioritySenders: Boolean? = null,
    allowRepeatCallers: Boolean? = null): Map<String, Any?> = synchronized(LOCK) {
    invalidatePending("manual_dnd_choice")
    val snapshot = freshContext()
    val now = System.currentTimeMillis()
    val zone = state.schedule?.timeZone ?: state.timeZone
    val occurrence = FocusTimetable.current(state.schedule, now)
    val before = state.owned
    val rulesChanged = (allowPrioritySenders != null && allowPrioritySenders != state.allowPrioritySenders) ||
      (allowRepeatCallers != null && allowRepeatCallers != state.allowRepeatCallers)
    val settings = state.copy(
      allowPrioritySenders = allowPrioritySenders ?: state.allowPrioritySenders,
      allowRepeatCallers = allowRepeatCallers ?: state.allowRepeatCallers,
      ruleRevision = if (rulesChanged) newId() else state.ruleRevision,
      cooldownUntilMs = if (!enabled) max(state.cooldownUntilMs, now + SKIP_COOLDOWN_MS) else state.cooldownUntilMs)
    val saved = if (settings != state) persist(settings) else !storageFailed
    if (!saved && !enabled) state = state.copy(cooldownUntilMs = settings.cooldownUntilMs)
    val result = if (FocusManualSafety.action(enabled, saved) == FocusManualAction.END_OWNED) {
      restoreOwned("manual_dnd_off", force = true) ?: rejected("not_owned_preserving_user_dnd")
    } else if (!saved) rejected("focus_state_persist_failed") else {
      val own = state.owned
      if (own != null && own.phase == "active" && ownedSnapshotMatches(own) && !userOverrode(own)) {
        if (persist(state.copy(owned = own.copy(origin = "manual", untilMs = 0, phase = "active", restoreAuthorization = null,
            snapshotAtMs = own.snapshotAtMs.takeIf { it > 0 } ?: sharedSnapshotAt() ?: 0,
            reason = "manual_dnd_on")))) {
          if (applyManualExceptionRules()) DndResult(true, controller.hasPolicyAccess(), controller.currentFilter(), "manual_dnd_on",
            snapshotPresent = true) else rejected(reason)
        } else rejected("focus_state_persist_failed")
      } else acquire("manual", 0, "manual_dnd_on")
    }
    // A repeated On, a permission failure, and a failed policy write are not new learning evidence.
    val feedbackSaved = if (result.applied && (if (enabled) before?.origin != "manual" else result.restored)) {
      val sample = FocusSample(newId(), now, FocusFeatures.at(now, zone, occurrence != null, snapshot), enabled,
        if (enabled) FocusLabelSource.USER_ON else FocusLabelSource.USER_OFF,
        decisionKey = occurrence?.key ?: FocusPredictor.calendarOccurrence(snapshot, now)?.key ?: FocusLearning.timeEpisode(now))
      val rows = FocusLearning.usable(state.samples + sample, state.schedule, now)
      persist(state.copy(samples = rows, model = FocusModel.train(rows, now)))
    } else null
    reason = result.reason
    runtimeStatus = if (state.owned != null) "active" else if (state.enabled) "ready" else "disabled"
    scheduleNext(now)
    publish()
    result.toMap() + mapOf("focus" to statusMap(), "feedbackSaved" to feedbackSaved)
  }

  fun evaluate() { synchronized(LOCK) { evaluateLocked(); publish() } }

  internal fun onAlarm(slot: String, token: String) { synchronized(LOCK) {
    when (slot) {
      FocusPlatform.DEADLINE -> {
        // Never reconstruct an old countdown from the alarm's extras after process death.
        if (pending?.id == token) deadlineLocked(token)
        else { evaluateLocked(); publish() }
      }
      FocusPlatform.END -> if (state.owned?.id == token) {
        restorationAlarm.clear()
        evaluateLocked(); publish()
      }
      FocusPlatform.EVALUATE -> if (state.enabled && state.ruleRevision == token) { evaluateLocked(); publish() }
    }
  } }

  internal fun onClockOrBootChanged(action: String) { synchronized(LOCK) {
    invalidatePending("clock_or_boot_changed")
    lastWallMs = System.currentTimeMillis()
    lastElapsedMs = SystemClock.elapsedRealtime()
    if (state.owned?.origin == "automatic") restoreOwned("clock_or_boot_changed")
    // The reviewed timezone stays fixed; a timezone broadcast never reinterprets a timetable.
    // Restoration/recovery is independent of automation being enabled, including manual Off.
    evaluateLocked()
    reason = if (storageFailed) reason else if (pending == null && state.owned == null) "rescheduled_after_${action.substringAfterLast('.').lowercase()}" else reason
    publish()
  } }

  private fun evaluateLocked() {
    var now = System.currentTimeMillis()
    var elapsed = SystemClock.elapsedRealtime()
    capturedAtMs = now
    latestPrediction = null
    syncCalendarObserver()
    FocusActivitySignal.setEnabled(context, state.enabled && !storageFailed)
    if (abs((now - lastWallMs) - (elapsed - lastElapsedMs)) > 2_000L) {
      invalidatePending("clock_changed")
      if (state.owned?.origin == "automatic") restoreOwned("clock_changed")
    }
    lastWallMs = now; lastElapsedMs = elapsed
    val ownershipReadable = reconcileOwned(now)
    if (storageFailed) {
      invalidatePending("focus_storage_unavailable")
      runtimeStatus = "blocked"
      cancelFutureEvaluation()
      scheduleOwnedEnd(now)
      return
    }
    if (!ownershipReadable) {
      invalidatePending("policy_snapshot_unavailable")
      runtimeStatus = "blocked"
      scheduleOwnedEnd(now)
      return
    }
    refreshLearning(now)
    if (storageFailed) { runtimeStatus = "blocked"; cancelFutureEvaluation(); return }
    if (!state.enabled) {
      latestContext = null
      invalidatePending("focus_disabled")
      runtimeStatus = if (state.owned?.policyUpdatePending == true) "blocked" else if (state.owned != null) "active" else "disabled"
      reason = if (state.owned?.policyUpdatePending == true) state.owned?.policyUpdateReason ?: "manual_dnd_policy_update_pending" else
        if (state.owned?.origin == "manual") "manual_dnd_owned" else "focus_disabled"
      cancelFutureEvaluation(); scheduleOwnedEnd(now)
      return
    }
    val snapshot = freshContext()
    latestContext = snapshot
    now = System.currentTimeMillis()
    elapsed = SystemClock.elapsedRealtime()
    capturedAtMs = now
    calendarWakeAtMs = if (snapshot.calendarAccessGranted) {
      val boundary = snapshot.calendarAvailability?.nextBoundaryAtMs?.takeIf { it > now }
      // A process-local observer cannot wake a killed process on a newly edited calendar.
      minOf(boundary ?: Long.MAX_VALUE, now + CALENDAR_RECHECK_MS)
    } else null
    state.owned?.takeIf { it.origin == "automatic" && it.phase == "active" && it.reason == "learned_busy_calendar_prediction" }
      ?.let { own ->
        val occurrence = FocusPredictor.calendarOccurrence(snapshot, now)
        if (occurrence?.endAtMs != own.untilMs || (own.occurrenceKey != null && occurrence?.key != own.occurrenceKey)) {
          restoreOwned("focus_calendar_changed", force = true)
        }
      }
    if (state.owned != null) {
      invalidatePending("owned_dnd_active")
      runtimeStatus = if (state.owned?.policyUpdatePending == true) "blocked" else "active"
      reason = if (state.owned?.phase == "restoring") "dnd_restore_pending" else
        if (state.owned?.policyUpdatePending == true) state.owned?.policyUpdateReason ?: "manual_dnd_policy_update_pending" else
          state.owned?.reason ?: "owned_dnd_active"
      scheduleNext(now)
      return
    }
    val zone = state.schedule?.timeZone ?: state.timeZone
    val prediction = FocusPredictor.predict(state.schedule, state.model, now, zone, snapshot)
    latestPrediction = prediction
    if (posting != null) {
      runtimeStatus = "warning_posting"; reason = "confirming_visible_warning"
      scheduleNext(now)
      return
    }
    val warning = pending
    if (warning != null) {
      // notify() queues work in system_server. Do not cancel a fresh warning on an immediate
      // UI refresh before the one-shot presence check; no grace applies at the action deadline.
      val visible = platform.warningVisible(warning.id) ||
        (elapsed - warning.createdElapsedMs in 0L..999L && platform.warningAvailable())
      when (FocusCountdownSafety.check(warning, warning.id, now, elapsed, state.enabled,
          visible, controller.hasPolicyAccess(), state.ruleRevision, prediction)) {
        FocusDeadline.APPLY -> { deadlineLocked(warning.id); return }
        FocusDeadline.DROP -> invalidatePending("prediction_or_warning_changed")
        FocusDeadline.WAIT -> {
          runtimeStatus = "pending"; reason = warning.prediction.reason
          scheduleNext(now)
          return // Repeated status/evaluation never reposts, retrains a prediction, or resets the timer.
        }
      }
    }
    val blocked = when {
      !controller.hasPolicyAccess() -> "policy_access_required"
      !platform.warningAvailable() -> "visible_focus_warning_required"
      controller.currentFilter() != NotificationManager.INTERRUPTION_FILTER_ALL -> "preexisting_dnd_preserved"
      sharedSnapshotAt() != null -> "unrelated_dnd_snapshot_preserved"
      else -> null
    }
    if (blocked != null) {
      runtimeStatus = "blocked"; reason = blocked
    } else if (now < state.cooldownUntilMs || (prediction != null && state.suppressions.any {
        it.key == prediction.occurrenceKey && now < it.untilMs })) {
      runtimeStatus = "skipped"; reason = "occurrence_or_choice_cooldown"
    } else if (prediction != null) {
      arm(prediction, now)
    } else {
      val schedule = state.schedule
      runtimeStatus = if (schedule != null && now >= schedule.expiresAtMs()) "schedule_expired" else
        if (state.model.trainedAtMs == 0L) "learning" else "ready"
      reason = if (runtimeStatus == "schedule_expired") "review_new_timetable_dates" else "no_supported_focus_prediction"
    }
    scheduleNext(now)
  }

  private fun freshContext(): ContextSnapshot = runCatching { provider.snapshot() }
    .getOrElse { ContextSnapshot(System.currentTimeMillis(), captureWarnings = listOf("context_capture_failed")) }

  private fun syncCalendarObserver() {
    val shouldObserve = state.enabled && !storageFailed && provider.hasCalendarAccess()
    if (shouldObserve == observingCalendar) return
    if (shouldObserve) {
      observingCalendar = runCatching {
        context.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, calendarObserver)
      }.isSuccess
    } else {
      handler.removeCallbacks(calendarRefresh)
      observingCalendar = !runCatching { context.contentResolver.unregisterContentObserver(calendarObserver) }.isSuccess
    }
  }

  private fun refreshLearning(now: Long) {
    val rows = FocusLearning.usable(state.samples.filter { it.source != FocusLabelSource.TIMETABLE_PRIOR } +
      FocusLearning.priors(state.schedule, now), state.schedule, now)
    val suppressions = state.suppressions.filter { it.untilMs > now && it.untilMs - now <= 2 * DAY_MS }.take(32)
    if (rows != state.samples || suppressions != state.suppressions) {
      persist(state.copy(samples = rows, model = if (rows != state.samples) FocusModel.train(rows, now) else state.model,
        suppressions = suppressions))
    }
  }

  private fun arm(prediction: FocusPrediction, now: Long) {
    if (!FocusCountdownSafety.canArm(prediction, now)) {
      runtimeStatus = "ready"; reason = "focus_occurrence_too_short_for_warning"; return
    }
    // Fail closed BEFORE notification or system action, including durable replay protection.
    if (!persist(state.copy(suppressions = suppress(prediction.occurrenceKey, prediction.endAtMs, now)))) return
    // Encryption/storage latency must not eat into the user's sixty-second visible countdown.
    val warning = FocusPending(newId(), System.currentTimeMillis(), SystemClock.elapsedRealtime(), prediction, state.ruleRevision, confirmed = false)
    posting = warning
    if (!platform.postWarning(warning)) {
      invalidatePending("visible_warning_or_deadline_unavailable")
      runtimeStatus = "blocked"
      return
    }
    val verify = Runnable { FocusReceiverExecutor.executor.execute { synchronized(LOCK) {
      warningCheckTask = null
      if (posting?.id != warning.id) return@synchronized
      val snapshot = freshContext()
      val confirmedNow = System.currentTimeMillis()
      val confirmedElapsed = SystemClock.elapsedRealtime()
      val current = FocusPredictor.predict(state.schedule, state.model, confirmedNow,
        state.schedule?.timeZone ?: state.timeZone, snapshot)
      if (!platform.warningVisible(warning.id) || !state.enabled || storageFailed ||
        warning.ruleRevision != state.ruleRevision || current == null || current.signature() != prediction.signature() ||
        current.endAtMs != prediction.endAtMs || !FocusCountdownSafety.canArm(current, confirmedNow) ||
        abs((confirmedNow - warning.createdAtMs) - (confirmedElapsed - warning.createdElapsedMs)) > 2_000L) {
        invalidatePending("focus_warning_not_posted")
        runtimeStatus = "blocked"; scheduleNext(System.currentTimeMillis()); publish()
        return@synchronized
      }
      // Start the full sixty seconds only AFTER actual system notification presence is confirmed.
      val confirmed = warning.copy(createdAtMs = System.currentTimeMillis(), createdElapsedMs = SystemClock.elapsedRealtime(), confirmed = true)
      posting = null; pending = confirmed
      if (!platform.postWarning(confirmed) || !platform.schedule(FocusPlatform.DEADLINE, confirmed.deadlineAtMs, confirmed.id)) {
        invalidatePending("visible_warning_or_deadline_unavailable"); runtimeStatus = "blocked"; publish()
        return@synchronized
      }
      val task = Runnable { FocusReceiverExecutor.executor.execute { synchronized(LOCK) { deadlineLocked(confirmed.id) } } }
      deadlineTask = task
      handler.postDelayed(task, (confirmed.deadlineElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
      runtimeStatus = "pending"; reason = prediction.reason; publish()
    } } }
    warningCheckTask = verify
    handler.postDelayed(verify, 1_000L)
    runtimeStatus = "warning_posting"; reason = "confirming_visible_warning"
    publish()
  }

  private fun deadlineLocked(token: String) {
    val warning = pending ?: return
    if (warning.id != token) return
    val snapshot = freshContext()
    val now = System.currentTimeMillis()
    val elapsed = SystemClock.elapsedRealtime()
    val prediction = FocusPredictor.predict(state.schedule, state.model, now,
      state.schedule?.timeZone ?: state.timeZone, snapshot)
    val check = FocusCountdownSafety.check(warning, token, now, elapsed,
      state.enabled && !storageFailed, platform.warningVisible(token), controller.hasPolicyAccess(), state.ruleRevision, prediction)
    if (check == FocusDeadline.WAIT) {
      // Handler is uptime-based and can fire around sleep boundaries; elapsed is authoritative.
      deadlineTask?.let { handler.removeCallbacks(it); handler.postDelayed(it, warning.deadlineElapsedMs - elapsed) }
      return
    }
    if (check == FocusDeadline.DROP) {
      invalidatePending("stale_or_changed_focus_deadline")
      runtimeStatus = "ready"; scheduleNext(now); publish(); return
    }
    // Visibility/access/clock/source checks above happen before removing the warning and writing.
    val result = acquire("automatic", warning.prediction.endAtMs, warning.prediction.reason, warning.prediction.occurrenceKey) {
      val currentSnapshot = freshContext()
      val decisionNow = System.currentTimeMillis()
      val current = FocusPredictor.predict(state.schedule, state.model, decisionNow,
        state.schedule?.timeZone ?: state.timeZone, currentSnapshot)
      pending?.id == token && FocusCountdownSafety.check(warning, token, decisionNow, SystemClock.elapsedRealtime(),
        state.enabled && !storageFailed, platform.warningVisible(token), controller.hasPolicyAccess(), state.ruleRevision, current) == FocusDeadline.APPLY
    }
    invalidatePending(if (result.applied) warning.prediction.reason else result.reason)
    runtimeStatus = if (result.applied) "active" else "blocked"
    latestPrediction = prediction
    scheduleNext(now); publish()
  }

  private fun acquire(origin: String, untilMs: Long, predictionReason: String, occurrenceKey: String? = null,
    canWrite: () -> Boolean = { true }): DndResult {
    if (storageFailed) return rejected("focus_state_persist_failed")
    if (!controller.hasPolicyAccess()) return rejected("policy_access_required")
    // ALL is a necessary precondition, not proof of ownership. Acquisition also requires no
    // pre-existing Attune snapshot and a persisted intent followed by its exact snapshot identity.
    if (controller.currentFilter() != NotificationManager.INTERRUPTION_FILTER_ALL) return rejected("preexisting_dnd_preserved")
    val existingSnapshot = runCatching { controller.readPolicySnapshot() }
      .getOrElse { return rejected("policy_snapshot_unavailable") }
    if (existingSnapshot != null || state.owned != null) return rejected("unrelated_dnd_snapshot_preserved")
    val targetPolicy = desiredPolicyKey() ?: return rejected("policy_snapshot_unavailable")
    val own = writeExpectation(FocusOwnedSession(newId(), origin, untilMs, System.currentTimeMillis(),
      reason = predictionReason, occurrenceKey = occurrenceKey),
      "prepared", NotificationManager.INTERRUPTION_FILTER_PRIORITY, targetPolicy)
    if (!persist(state.copy(owned = own))) return rejected("focus_ownership_persist_failed")
    // The native expiry must survive the process before any automatic policy/filter write.
    if (origin == "automatic" && !armEndAlarm(own.untilMs, own.id)) {
      persist(state.copy(owned = null))
      return rejected("dnd_restoration_alarm_unavailable")
    }
    val beforePolicy = currentPolicyKey()
    val result = controller.apply(request(true, own.id, NotificationManager.INTERRUPTION_FILTER_ALL)) {
      FocusChangeSafety.writeWindowOpen(own, System.currentTimeMillis()) && canWrite()
    }
    val settled = settleExpectation(own, result, beforePolicy)
    val snapshot = runCatching { matchedSnapshot(own) }.getOrNull()
    if (snapshot != null) {
      // On partial failure retain ownership of the rollback snapshot, so restoration can retry.
      val next = settled.copy(snapshotAtMs = snapshot.capturedAtMs, appliedPolicyKey = if (result.applied) currentPolicyKey() ?: targetPolicy else null,
        phase = if (result.applied) "active" else "restoring")
      persist(state.copy(owned = next))
    } else if (!result.snapshotPresent) {
      persist(state.copy(owned = null))
    } else {
      reason = "dnd_snapshot_identity_uncertain"; runtimeStatus = "blocked"
    }
    log(true, result, predictionReason)
    return result
  }

  private fun reconcileOwned(now: Long): Boolean {
    val own = state.owned ?: return true
    val match = runCatching { matchedSnapshot(own) }.getOrElse {
      return false
    }
    if (match == null) {
      // Someone else's snapshot, or a crash before a system write: never call disable on it.
      persist(state.copy(owned = null))
      reason = "owned_snapshot_no_longer_present"
      return true
    }
    if (own.phase == "updating" && own.origin == "manual") {
      // Completing a requested exception edit must not restore ALL and end a manual session.
      if (now >= restoreRetryAtMs) {
        if (applyManualExceptionRules()) restoreRetryAtMs = 0 else restoreRetryAtMs = now + RESTORE_RETRY_MS
      }
    } else if (own.phase == "prepared" || own.phase == "restoring" ||
      (own.origin == "automatic" && (own.untilMs <= now || !state.enabled || state.schedule?.let {
        own.reason == "reviewed_timetable_prediction" && !it.validAt(now)
      } == true))) {
      restoreOwned("focus_session_ended")
    } else if (userOverrode(own)) {
      // Global API: a user's NONE/ALARMS/ALL override must not be overwritten at event end.
      // Remove only the shared snapshot whose exact identity belongs to this ledger.
      if (clearMatchedSnapshot(own)) persist(state.copy(owned = null))
      reason = "user_dnd_override_preserved"
    }
    return true
  }

  private fun restoreOwned(restoreReason: String, force: Boolean = false): DndResult? {
    val own = state.owned ?: return null
    val match = runCatching { matchedSnapshot(own) }.getOrElse {
      restoreRetryAtMs = System.currentTimeMillis() + RESTORE_RETRY_MS
      return rejected("policy_snapshot_unavailable")
    }
    if (match == null) {
      persist(state.copy(owned = null))
      return rejected("not_owned_preserving_user_dnd")
    }
    if (userOverrode(own)) {
      if (clearMatchedSnapshot(own)) persist(state.copy(owned = null))
      return rejected("user_dnd_override_preserved")
    }
    if (!force && System.currentTimeMillis() < restoreRetryAtMs) return rejected("dnd_restore_pending")
    // A failed ledger write must not discard the old owned snapshot. Restoration is allowed
    // even when storage failed: reducing our own DND effect is not a new automatic action.
    val beforeFilter = controller.currentFilter()
    val beforePolicy = currentPolicyKey()
    val restorePolicy = policyKey(match.policy)
    // The earlier observation can race a user change. Validate these exact write baselines
    // against the original phase, before "restoring" broadens the accepted recovery states.
    if (userOverrode(own, beforeFilter, beforePolicy, restorePolicy)) {
      if (clearMatchedSnapshot(own)) persist(state.copy(owned = null))
      return rejected("user_dnd_override_preserved")
    }
    val writing = writeExpectation(FocusRestorationSafety.prepare(own.copy(
      snapshotAtMs = own.snapshotAtMs.takeIf { it > 0 } ?: match.capturedAtMs)),
      "restoring", NotificationManager.INTERRUPTION_FILTER_ALL, restorePolicy)
    // Restoring reduces our owned effect. Retain its intent in memory even when storage fails;
    // new acquisition/update writes still require durable preparation.
    if (!persist(state.copy(owned = writing))) state = state.copy(owned = writing)
    if (beforeFilter == null || beforePolicy == null) {
      reason = "dnd_restore_pending"
      restoreRetryAtMs = System.currentTimeMillis() + RESTORE_RETRY_MS
      return rejected("dnd_restore_pending")
    }
    val result = controller.apply(request(false, own.id, beforeFilter)) {
      FocusChangeSafety.writeWindowOpen(writing, System.currentTimeMillis()) &&
        ownedSnapshotMatches(own) && controller.currentFilter() == beforeFilter &&
        currentPolicyKey().let { it == beforePolicy || it == restorePolicy }
    }
    val settled = FocusRestorationSafety.afterAttempt(settleExpectation(writing, result, beforePolicy),
      result.policyWriteAttempted, beforePolicy)
    if (result.restored && !result.snapshotPresent) {
      restoreRetryAtMs = 0
      persist(state.copy(owned = null))
    } else {
      if (!persist(state.copy(owned = settled))) state = state.copy(owned = settled)
      restoreRetryAtMs = System.currentTimeMillis() + RESTORE_RETRY_MS
    }
    log(false, result, restoreReason)
    if (!result.restored || result.snapshotPresent) reason = "dnd_restore_pending"
    return result
  }

  private fun request(enabled: Boolean, ownerId: String? = state.owned?.id, expectedFilter: Int? = null) =
    DndRequest(enabled, state.allowPrioritySenders, state.allowRepeatCallers, ownerId, expectedFilter)
  private fun rejected(code: String) = DndResult(false, controller.hasPolicyAccess(), controller.currentFilter(), code)

  /** An explicit exception edit updates the owned manual policy without adding training labels. */
  private fun applyManualExceptionRules(): Boolean {
    val own = state.owned ?: return true
    if (own.origin != "manual" || own.phase !in setOf("active", "updating") || !ownedSnapshotMatches(own)) {
      return markManualUpdatePending(own, "owned_manual_dnd_policy_unavailable")
    }
    if (userOverrode(own)) {
      if (clearMatchedSnapshot(own)) persist(state.copy(owned = null))
      reason = "user_dnd_override_preserved"
      return false
    }
    val beforeFilter = controller.currentFilter()
    val beforePolicy = currentPolicyKey()
    val targetPolicy = desiredPolicyKey()
    if (beforeFilter == null || beforePolicy == null || targetPolicy == null)
      return markManualUpdatePending(own, "owned_manual_dnd_policy_unavailable")
    if (userOverrode(own, beforeFilter, beforePolicy)) {
      if (clearMatchedSnapshot(own)) persist(state.copy(owned = null))
      reason = "user_dnd_override_preserved"; return false
    }
    if (!persist(state.copy(owned = writeExpectation(own.copy(policyUpdatePending = true, policyUpdateReason = null),
        "updating", NotificationManager.INTERRUPTION_FILTER_PRIORITY, targetPolicy)))) return false
    val writing = state.owned ?: return false
    val result = controller.apply(request(true, own.id, beforeFilter)) {
      FocusChangeSafety.writeWindowOpen(writing, System.currentTimeMillis()) &&
        ownedSnapshotMatches(own) && controller.currentFilter() == beforeFilter &&
        currentPolicyKey().let { it == beforePolicy || it == targetPolicy }
    }
    log(true, result, "manual_dnd_exceptions_updated")
    val next = FocusManualSafety.afterUpdate(settleExpectation(writing, result, beforePolicy),
      result.applied, result.recoveryRequired, result.reason, beforePolicy)
    val saved = persist(state.copy(owned = next))
    if (!result.applied) reason = result.reason
    return result.applied && saved
  }

  private fun markManualUpdatePending(own: FocusOwnedSession, code: String): Boolean {
    val next = own.copy(policyUpdatePending = true, policyUpdateReason = code)
    if (!persist(state.copy(owned = next))) state = state.copy(owned = next)
    reason = code
    return false
  }

  private fun sharedSnapshotAt(): Long? = runCatching { controller.readPolicySnapshot()?.capturedAtMs }.getOrNull()

  private fun matchedSnapshot(own: FocusOwnedSession): DndPolicySnapshot? = controller.readPolicySnapshot()?.takeIf {
    FocusOwnershipSafety.matches(own.attemptedAtMs, own.snapshotAtMs, own.phase, it.capturedAtMs,
      it.interruptionFilter, own.id, it.ownerId)
  }

  private fun ownedSnapshotMatches(own: FocusOwnedSession): Boolean =
    runCatching { matchedSnapshot(own) != null }.getOrDefault(false)

  private fun clearMatchedSnapshot(own: FocusOwnedSession): Boolean =
    runCatching { matchedSnapshot(own)?.let(controller::clearPolicySnapshot) == true }.getOrDefault(false)

  private fun implicitZenMode(): Boolean = DndPlatform.modeFor(Build.VERSION.SDK_INT,
    context.applicationInfo.targetSdkVersion) == DndPlatform.PLATFORM_MANAGED_AUTOMATIC_ZEN_RULE

  private fun currentPolicyKey(): String? = runCatching {
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return null
    val policy = manager.notificationPolicy
    listOf(policy.priorityCategories, policy.priorityCallSenders, policy.priorityMessageSenders,
      if (Build.VERSION.SDK_INT >= 24) policy.suppressedVisualEffects else 0,
      if (Build.VERSION.SDK_INT >= 30) policy.priorityConversationSenders else 0).joinToString(",")
  }.getOrNull()

  private fun userOverrode(own: FocusOwnedSession, filter: Int? = controller.currentFilter(),
    policy: String? = currentPolicyKey(), priorPolicy: String? = sharedPolicy()?.let(::policyKey)): Boolean {
    if (observationGapOwner == own.id) return true
    if (implicitZenMode()) {
      if (own.phase != "active") return false
      val observed = controller.currentOwnedFilter() ?: return false
      return observed != NotificationManager.INTERRUPTION_FILTER_PRIORITY ||
        (own.appliedPolicyKey != null && policy != null && own.appliedPolicyKey != policy)
    }
    return FocusOwnershipSafety.baselineOverride(own, false, filter, policy, priorPolicy)
  }

  private fun sharedPolicy(): DndNotificationPolicy? = runCatching { controller.readPolicySnapshot()?.policy }.getOrNull()

  private fun policyKey(policy: DndNotificationPolicy): String = listOf(policy.priorityCategories, policy.priorityCallSenders,
    policy.priorityMessageSenders, policy.suppressedVisualEffects, policy.priorityConversationSenders).joinToString(",")

  private fun desiredPolicyKey(): String? = runCatching {
    val policy = sharedPolicy() ?: (context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)?.notificationPolicy?.let {
      DndNotificationPolicy(it.priorityCategories, it.priorityCallSenders, it.priorityMessageSenders,
        if (Build.VERSION.SDK_INT >= 24) it.suppressedVisualEffects else 0, if (Build.VERSION.SDK_INT >= 30) it.priorityConversationSenders else 0)
    } ?: return null
    policyKey(FocusPolicyMapper.forRequest(policy, request(true)))
  }.getOrNull()

  private fun writeExpectation(own: FocusOwnedSession, phase: String, filter: Int, policy: String?): FocusOwnedSession =
    FocusChangeSafety.begin(own, phase, filter, policy, controller.currentFilter(), currentPolicyKey(), System.currentTimeMillis(), newId(), implicitZenMode())

  private fun settleExpectation(own: FocusOwnedSession, result: DndResult, beforePolicy: String?): FocusOwnedSession =
    FocusChangeSafety.settle(own, result.policyWriteAttempted, result.filterWriteAttempted,
      result.rollbackAttempted, beforePolicy, implicitZenMode(), System.currentTimeMillis())

  /** Receipts capture state before queuing, so Off followed by identical On cannot disappear. */
  internal fun onDndChanged(policyChanged: Boolean, observed: String?, receivedAtMs: Long) = synchronized(LOCK) {
    if (implicitZenMode()) return@synchronized // Other rules' global changes are not ours.
    val own = state.owned ?: return@synchronized
    if (receivedAtMs < own.attemptedAtMs) return@synchronized
    if (!FocusChangeSafety.observationAvailable(policyChanged, observed)) {
      reason = "dnd_observation_unavailable"; publish(); return@synchronized
    }
    val index = FocusChangeSafety.receiptIndex(own, policyChanged, observed, receivedAtMs)
    if (index >= 0) {
      persist(state.copy(owned = own.copy(receipts = own.receipts.orEmpty().filterIndexed { i, _ -> i != index })))
    } else if (clearMatchedSnapshot(own)) {
      persist(state.copy(owned = null, cooldownUntilMs = System.currentTimeMillis() + SKIP_COOLDOWN_MS))
      invalidatePending("user_dnd_override_preserved")
    }
    scheduleOwnedEnd(System.currentTimeMillis()); publish()
  }

  private fun persist(next: FocusState): Boolean {
    if (!store.save(next)) {
      storageFailed = true; reason = "focus_state_persist_failed"; runtimeStatus = "blocked"
      return false
    }
    state = next
    storageFailed = false
    return true
  }

  private fun suppress(key: String, until: Long, now: Long): List<FocusSuppression> =
    (listOf(FocusSuppression(key, until.coerceAtMost(now + 2 * DAY_MS))) +
      state.suppressions.filter { it.key != key && it.untilMs > now }).take(32)

  private fun invalidatePending(code: String) {
    val token = pending?.id ?: posting?.id
    pending = null; posting = null
    deadlineTask?.let(handler::removeCallbacks); deadlineTask = null
    warningCheckTask?.let(handler::removeCallbacks); warningCheckTask = null
    platform.cancel(FocusPlatform.DEADLINE); platform.cancelWarning(token)
    reason = code
  }

  private fun scheduleNext(now: Long) {
    if (state.enabled && !storageFailed) {
      val next = listOfNotNull(calendarWakeAtMs?.takeIf { it > now },
        FocusTimetable.nextBoundary(state.schedule, now, state.model.positiveFeedbackCount >= 3,
          state.schedule?.timeZone ?: state.timeZone)).minOrNull()
      if (next != null) {
        if (!platform.schedule(FocusPlatform.EVALUATE, next, state.ruleRevision)) {
          invalidatePending("native_wakeup_unavailable"); runtimeStatus = "blocked"
        }
      } else platform.cancel(FocusPlatform.EVALUATE)
    } else platform.cancel(FocusPlatform.EVALUATE)
    scheduleOwnedEnd(now)
  }

  private fun scheduleOwnedEnd(now: Long) {
    val own = state.owned
    if (own == null || (own.origin == "manual" && own.phase == "active")) {
      endTask?.let(handler::removeCallbacks); endTask = null
      restorationAlarm.clear(); endAlarmRetryAtMs = 0
      platform.cancel(FocusPlatform.END); return
    }
    val at = if (own.phase == "restoring" || own.untilMs <= now)
      max(now + 1_000L, restoreRetryAtMs.takeIf { it > 0 } ?: (now + RESTORE_RETRY_MS)) else own.untilMs
    val armed = restorationAlarm.armed(at, own.id)
    if (armed && endTask != null) return
    if (!armed && now < endAlarmRetryAtMs && endTask != null) {
      runtimeStatus = "blocked"; reason = "dnd_restoration_alarm_unavailable"
      return
    }
    val alarmAvailable = armed || armEndAlarm(at, own.id)
    endAlarmRetryAtMs = if (alarmAvailable) 0 else now + END_ALARM_RETRY_MS
    if (!alarmAvailable) {
      runtimeStatus = "blocked"; reason = "dnd_restoration_alarm_unavailable"
    }
    endTask?.let(handler::removeCallbacks); endTask = null
    val task = Runnable { FocusReceiverExecutor.executor.execute { synchronized(LOCK) {
      endTask = null
      if (state.owned?.id == own.id) { evaluateLocked(); publish() }
    } } }
    endTask = task
    val wakeAt = if (alarmAvailable) at else minOf(at, endAlarmRetryAtMs)
    handler.postDelayed(task, (wakeAt - now).coerceAtLeast(1_000L))
  }

  private fun armEndAlarm(at: Long, token: String): Boolean =
    restorationAlarm.arm(at, token) { end, session -> platform.schedule(FocusPlatform.END, end, session) }

  private fun cancelFutureEvaluation() { platform.cancel(FocusPlatform.EVALUATE) }

  private fun log(enabled: Boolean, result: DndResult, code: String) {
    runCatching { history.recordDnd(enabled, result.copy(reason = if (result.applied) code else result.reason), System.currentTimeMillis()) }
  }

  private fun statusMap(observedContext: ContextSnapshot? = latestContext): Map<String, Any?> = mapOf(
    "enabled" to state.enabled, "status" to runtimeStatus, "reason" to reason,
    "dndFilter" to controller.currentFilter(),
    "warningNeedsRepair" to (state.enabled && !platform.warningAvailable()),
    "placeConfigured" to (state.place != null),
    "contextEvidence" to observedContext?.evidence?.toMap(),
    "source" to (pending?.prediction?.source ?: latestPrediction?.source ?: if (state.model.feedbackCount > 0)
      "personalized_local_gbdt" else if (state.model.priorCount > 0) "timetable_prior_local_gbdt" else "untrained"),
    "capturedAtMs" to capturedAtMs, "pending" to (pending ?: posting)?.toMap(),
    "activeUntilMs" to state.owned?.untilMs?.takeIf { it > 0 },
    "entries" to state.schedule?.entries.orEmpty().map(TimetableEntry::toMap),
    "validFrom" to state.schedule?.validFrom, "validUntil" to state.schedule?.validUntil,
    "timeZone" to (state.schedule?.timeZone ?: state.timeZone),
    "trainingSamples" to state.samples.size, "feedbackSamples" to state.model.feedbackCount,
    "trainedAtMs" to state.model.trainedAtMs, "allowPrioritySenders" to state.allowPrioritySenders,
    "allowRepeatCallers" to state.allowRepeatCallers,
    "sourceCounts" to FocusLabelSource.values().associate { source -> source.name.lowercase() to state.samples.count { it.source == source } },
    "ownsDnd" to (state.owned != null), "dndOrigin" to state.owned?.origin,
    "dndPhase" to state.owned?.phase, "policyUpdatePending" to (state.owned?.policyUpdatePending == true),
    "policyUpdateReason" to state.owned?.policyUpdateReason,
    "confidenceKind" to "estimated_not_calibrated",
    "limitations" to (listOf(
      "Confidence is an evidence-strength estimate, not calibrated probability or measured attendance.",
      "Timetable labels are reviewed expectations; only explicit On, Off and Skip choices are feedback.",
      "Outside the timetable, automatic predictions require repeated choices in the same weekly time bin or repeated busy-calendar confirmations.",
      "Inexact Android wakeups and Doze may delay warnings/restoration; deadlines over 15 seconds late are dropped.",
      "Process death, reboot and clock changes discard pending countdowns; force-stop prevents alarms until the app is reopened.",
      "On older global-DND Android APIs, an observation gap after process death relinquishes ownership without changing Android DND; manage that state in Android settings.",
      "Manual DND is never ended by timetable automation. Pre-existing DND and unrelated snapshots are preserved.",
      "Calendar, activity, campus and foreground signals are permission-dependent. Missing or stale signals are treated as unknown.",
      "Timetable, derived samples and model stay encrypted in private no-backup storage on this phone."
    ) + DndPlatform.limitationsForMode(DndPlatform.modeFor(Build.VERSION.SDK_INT, context.applicationInfo.targetSdkVersion)) +
      (if (implicitZenMode()) listOf("Ownership is recorded by this runtime and snapshot identity, not Android's global filter. User changes to other zen rules remain untouched.") else emptyList()) +
      (if ((state.schedule?.timeZone ?: state.timeZone) != ZoneId.systemDefault().id)
        listOf("Focus still uses its saved timezone; review and save a timetable again to change it.") else emptyList()) +
      (if (storageFailed) listOf("Local storage is unavailable. New automatic DND actions are blocked; owned restoration can retry.") else emptyList()) +
      (if (store.readFailed) listOf("Unreadable ownership cannot be safely restored. Manage existing Do Not Disturb in Android settings.") else emptyList()))
  ) + FocusStatusMetrics.from(pending?.prediction ?: latestPrediction)

  private fun publish() { runCatching {
    val status = statusMap()
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("focusChanged" to true, "focus" to status, "focusStatus" to status))
  } }

  companion object {
    private val LOCK = Any()
    @Volatile private var instance: FocusRuntime? = null
    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val SKIP_COOLDOWN_MS = 60 * 60_000L
    private const val RESTORE_RETRY_MS = 15 * 60_000L
    private const val END_ALARM_RETRY_MS = 60_000L
    private const val CALENDAR_RECHECK_MS = 30 * 60_000L
    fun get(context: Context): FocusRuntime = instance ?: synchronized(LOCK) {
      instance ?: FocusRuntime(context.applicationContext).also { instance = it }
    }
    private fun newId(): String = UUID.randomUUID().toString()
  }
}

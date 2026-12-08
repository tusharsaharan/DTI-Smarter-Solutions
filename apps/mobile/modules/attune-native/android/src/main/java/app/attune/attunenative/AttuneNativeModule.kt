package app.attune.attunenative

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import app.attune.attunenative.attention.CameraAttentionRuntime
import app.attune.attunenative.attention.GazeCalibrationRuntime
import app.attune.attunenative.attention.UsageStatsAttentionClassifier
import app.attune.attunenative.attention.AttentionMeasurementRecorder
import app.attune.attunenative.attention.AttentionSensorRuntime
import app.attune.attunenative.ambient.AmbientProfileRuntime
import app.attune.attunenative.ambient.AmbientRuntime
import app.attune.attunenative.ambient.AmbientRingerCountdown
import app.attune.attunenative.ambient.AmbientUserSettings
import app.attune.attunenative.ambient.AmbientUserSettingsStore
import app.attune.attunenative.ambient.VolumeProfileStore
import app.attune.attunenative.ambient.syncVolumeProfiles
import app.attune.attunenative.context.AndroidContextSnapshotProvider
import app.attune.attunenative.context.InterruptibilityClassifier
import app.attune.attunenative.dnd.AndroidDndPolicyController
import app.attune.attunenative.focus.FocusRuntime
import app.attune.attunenative.focus.FocusPlatform
import app.attune.attunenative.focus.AndroidTimetableImporter
import app.attune.attunenative.focus.TimetableEntry
import app.attune.attunenative.history.NativeHistoryStore
import app.attune.attunenative.keyboard.AttuneInputMethodService
import app.attune.attunenative.keyboard.EncryptedTokenLearnerStore
import app.attune.attunenative.keyboard.HinglishTokenLearner
import app.attune.attunenative.keyboard.KeyboardMetricsStore
import app.attune.attunenative.keyboard.FederatedKeyboardRuntime
import app.attune.attunenative.keyboard.KeyboardRuntime
import app.attune.attunenative.notification.AttuneNotificationChannels
import app.attune.attunenative.notification.AttuneNotificationListenerService
import app.attune.attunenative.notification.ChatRule
import app.attune.attunenative.notification.FeedbackKind
import app.attune.attunenative.notification.NotificationAccessChecker
import app.attune.attunenative.notification.NotificationAdaptationSettings
import app.attune.attunenative.notification.NotificationEngine
import app.attune.attunenative.notification.NotificationListenerHealth
import app.attune.attunenative.notification.SenderTier
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import expo.modules.kotlin.Promise
import expo.modules.kotlin.functions.Queues
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

private const val TIMETABLE_REQUEST = 4871

class AttuneNativeModule : Module() {
  private var observerCount = 0
  private val eventHandler = Handler(Looper.getMainLooper())
  private val usageSource by lazy { AttentionMeasurementRecorder.usageSource(requireContext()) }
  private val timetablePromise = AtomicReference<Promise?>(null)
  private val timetableWorker = Executors.newSingleThreadExecutor()
  private val eventListener: (String, Map<String, Any?>) -> Unit = { eventName, payload ->
    eventHandler.post { sendEvent(eventName, payload) }
  }

  override fun definition() = ModuleDefinition {
    Name("AttuneNative")

    Events(
      "onNotificationRanked",
      "onInboxChanged",
      "onAmbientSample",
      "onAmbientRingerCountdown",
      "onAttentionFrame",
      "onNativeStatusChanged"
    )

    AsyncFunction("getStatusSnapshot") {
      statusSnapshot()
    }

    AsyncFunction("gazeCalibration") { action: String ->
      GazeCalibrationRuntime.command(requireContext(), action, appContext.currentActivity?.hasWindowFocus() == true)
    }.runOnQueue(Queues.MAIN)

    OnActivityEntersBackground {
      GazeCalibrationRuntime.interrupt()
      AmbientRingerCountdown.live.setAvailable(false)
    }

    AsyncFunction("checkPermission") { permission: String ->
      checkPermission(permission)
    }

    AsyncFunction("openSettings") { setting: String ->
      openSettings(setting)
    }

    AsyncFunction("showKeyboardPicker") {
      val activity = appContext.currentActivity ?: return@AsyncFunction false
      val manager = activity.getSystemService(InputMethodManager::class.java) ?: return@AsyncFunction false
      manager.showInputMethodPicker()
      true
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("getNotificationRecords") { limit: Int? ->
      historyStore().notificationRecords(limit ?: 100).map { it.toMap() }
    }

    AsyncFunction("clearNotificationRecords") {
      val engine = notificationEngine()
      NotificationEngine.serial { engine.clearAll() }
    }

    AsyncFunction("setNotificationAdaptationEnabled") { enabled: Boolean ->
      NotificationAdaptationSettings.setEnabled(requireContext(), enabled).also { saved ->
        if (saved && enabled) AttuneNotificationListenerService.reviewCurrentNotifications()
      }
    }

    AsyncFunction("reviewVisibleNotifications") {
      AttuneNotificationListenerService.reviewCurrentNotifications()
    }

    AsyncFunction("dismissOriginalNotification") { id: String, postedAtMs: Long, promise: Promise ->
      AttuneNotificationListenerService.dismissCurrentOriginal(id, postedAtMs) { dismissed ->
        promise.resolve(dismissed)
      }
    }

    AsyncFunction("deleteNotificationRecord") { id: String ->
      val engine = notificationEngine()
      NotificationEngine.serial { engine.delete(id) }
    }

    // ── Priority Inbox ──────────────────────────────────────────────────────────
    AsyncFunction("getInbox") { limit: Int? ->
      val engine = notificationEngine()
      NotificationEngine.serial { engine.inboxList((limit ?: 200).coerceIn(0, 300)) }
    }

    AsyncFunction("openNotification") { id: String ->
      val engine = notificationEngine()
      val launcher = appContext.currentActivity
      NotificationEngine.serial { engine.open(id, launcher) }
    }

    AsyncFunction("replyToNotification") { id: String, text: String ->
      val engine = notificationEngine()
      NotificationEngine.serial { engine.reply(id, text) }
    }

    AsyncFunction("markNotificationRead") { id: String ->
      val engine = notificationEngine()
      NotificationEngine.serial { engine.markRead(id) }
    }

    AsyncFunction("getPeople") {
      val engine = notificationEngine()
      NotificationEngine.serial { engine.peopleList() }
    }

    AsyncFunction("setConversationTier") { key: String, tier: String ->
      val engine = notificationEngine()
      NotificationEngine.serial { engine.setTier(key, SenderTier.fromWire(tier)) }
    }

    AsyncFunction("setConversationRule") { key: String, rule: String ->
      val engine = notificationEngine()
      NotificationEngine.serial { engine.setRule(key, ChatRule.fromWire(rule)) }
    }

    AsyncFunction("clearNotificationLearning") {
      val engine = notificationEngine()
      NotificationEngine.serial { engine.clearLearning() }
    }

    AsyncFunction("getNotificationHealth") {
      NotificationListenerHealth.snapshot(requireContext())
    }

    AsyncFunction("clearKeyboardLearning") {
      KeyboardRuntime.clearRequested = true
      KeyboardRuntime.learnedTokenCount = 0
      EncryptedTokenLearnerStore(requireContext()).clear()
      KeyboardMetricsStore(requireContext()).clear()
      FederatedKeyboardRuntime(requireContext()).clearConsentAndState()
    }

    AsyncFunction("setFederatedKeyboardEnabled") { enabled: Boolean ->
      FederatedKeyboardRuntime(requireContext()).setJoined(enabled)
      if (!enabled) FederatedKeyboardRuntime(requireContext()).clearConsentAndState()
    }

    AsyncFunction("setFederatedKeyboardEndpoint") { endpoint: String, apiKey: String? ->
      val runtime = FederatedKeyboardRuntime(requireContext())
      runtime.setEndpoint(endpoint)
      runtime.setApiKey(apiKey)
    }

    AsyncFunction("syncFederatedKeyboard") {
      val runtime = FederatedKeyboardRuntime(requireContext())
      val learner = HinglishTokenLearner()
      EncryptedTokenLearnerStore(requireContext()).load(learner)
      runtime.sync(learner)
    }

    AsyncFunction("getAmbientHistory") { limit: Int? ->
      historyStore().ambientSamples(limit ?: 240).map { it.toMap() }
    }

    AsyncFunction("getAmbientConfig") {
      val store = AmbientUserSettingsStore(requireContext())
      store.read().toMap() + ("allowTimetableOnly" to store.allowTimetableOnly())
    }

    AsyncFunction("setAmbientTimetableOnly") { allowed: Boolean ->
      val context = requireContext()
      AmbientUserSettingsStore(context).setAllowTimetableOnly(allowed).also { saved ->
        if (saved) AmbientProfileRuntime.get(context).reconcile()
      }
    }

    AsyncFunction("setAmbientConfig") { minVolumeFraction: Double, maxVolumeFraction: Double, leaveHeadphonesAlone: Boolean ->
      AmbientUserSettingsStore(requireContext()).write(
        AmbientUserSettings(
          minVolumeFraction = minVolumeFraction.toFloat(),
          maxVolumeFraction = maxVolumeFraction.toFloat(),
          leaveHeadphonesAlone = leaveHeadphonesAlone
        )
      )
    }

    AsyncFunction("clearAmbientConfig") {
      val context = requireContext()
      AmbientUserSettingsStore(context).clear().also { cleared ->
        if (cleared) AmbientProfileRuntime.get(context).reconcile()
      }
    }

    // Persists the profile list, then reconciles the native scheduler. Malformed payloads leave
    // the stored list untouched and do not reschedule.
    AsyncFunction("getVolumeProfiles") {
      VolumeProfileStore(requireContext()).read().map { it.toMap() }
    }

    AsyncFunction("syncVolumeProfiles") { raw: String ->
      val result = syncVolumeProfiles(raw, VolumeProfileStore(requireContext()))
      if (result.ok) AmbientProfileRuntime.get(requireContext()).reconcile()
      result.toMap()
    }

    // Read-only scheduling status: next boundary, last result and honest limitations.
    AsyncFunction("getAmbientVolumeStatus") {
      AmbientProfileRuntime.get(requireContext()).status()
    }

    // Explicit reconcile for app foreground/manual refresh; never writes when the window is unchanged.
    AsyncFunction("reconcileVolumeProfiles") {
      AmbientProfileRuntime.get(requireContext()).reconcile()
    }

    AsyncFunction("getHistory") { kind: String?, limit: Int? ->
      historySnapshot(kind, limit ?: 100)
    }

    AsyncFunction("clearAmbientHistory") {
      historyStore().clearAmbient()
    }

    AsyncFunction("clearHistory") { kind: String? ->
      clearHistory(kind)
    }

    // Returns the re-scored message (score, verdict, explanation) so the screen shows the real result.
    AsyncFunction("submitNotificationFeedback") { id: String, feedback: String ->
      val kind = FeedbackKind.fromWire(feedback) ?: return@AsyncFunction null
      val engine = notificationEngine()
      NotificationEngine.serial { engine.feedback(id, kind) }
    }

    AsyncFunction("getKeyboardSuggestions") { prefix: String, limit: Int? ->
      val learner = HinglishTokenLearner()
      EncryptedTokenLearnerStore(requireContext()).load(learner)
      learner.suggestions(prefix, limit ?: 5).map { suggestion ->
        mapOf("token" to suggestion.token, "count" to suggestion.count)
      }
    }

    AsyncFunction("getInterruptibility") {
      val context = requireContext()
      val snapshot = AndroidContextSnapshotProvider(context).snapshot()
      val decision = InterruptibilityClassifier().classify(snapshot)
      historyStore().recordContextIfChanged(decision, snapshot.capturedAtMs)
      decision.toMap() + mapOf(
        "capturedAtMs" to snapshot.capturedAtMs,
        "foregroundPackage" to snapshot.foregroundPackage,
        "usageAccessGranted" to snapshot.usageAccessGranted,
        "evidence" to snapshot.evidence?.toMap()
      )
    }

    AsyncFunction("applyDnd") { enabled: Boolean, priority: Boolean?, repeat: Boolean? ->
      FocusRuntime.get(requireContext()).manualDnd(enabled, priority, repeat)
    }

    AsyncFunction("getFocusStatus") {
      FocusRuntime.get(requireContext()).status(readContextWhenDisabled = true)
    }

    AsyncFunction("configureFocus") { enabled: Boolean, priority: Boolean, repeat: Boolean ->
      FocusRuntime.get(requireContext()).configure(enabled, priority, repeat)
    }

    AsyncFunction("skipFocusPrediction") { id: String ->
      FocusRuntime.get(requireContext()).skipPending(id)
    }

    AsyncFunction("clearFocusLearning") {
      val context = requireContext()
      FocusRuntime.get(context).clearLearning().also { refreshAmbientContext(context) }
    }

    AsyncFunction("saveFocusPlace") { promise: Promise ->
      val context = requireContext()
      timetableWorker.execute {
        runCatching { FocusRuntime.get(context).saveCurrentPlace().also { refreshAmbientContext(context) } }.fold(
          promise::resolve,
          { promise.reject("ERR_FOCUS_PLACE", "Could not save the current place", null) }
        )
      }
    }

    AsyncFunction("clearFocusPlace") {
      val context = requireContext()
      FocusRuntime.get(context).clearPlace().also { refreshAmbientContext(context) }
    }

    AsyncFunction("saveFocusTimetable") { rows: List<Map<String, Any?>>, validFrom: String, validUntil: String ->
      require(rows.size in 1..200) { "Review between 1 and 200 timetable entries" }
      fun minute(row: Map<String, Any?>, key: String): Int {
        val number = (row[key] as? Number)?.toDouble()
          ?: throw IllegalArgumentException("Missing $key")
        require(number.isFinite() && number == number.toInt().toDouble()) { "Invalid $key" }
        return number.toInt()
      }
      val entries = rows.mapIndexed { index, row ->
        val day = minute(row, "dayOfWeek")
        val start = minute(row, "startMinute")
        val end = minute(row, "endMinute")
        val title = (row["title"] as? String)?.trim().orEmpty()
        require(day in 1..7 && start in 0..1439 && end in 1..1440 &&
          end > start && end - start <= 720 && title.isNotEmpty() && title.length <= 160) { "Invalid class time or title" }
        TimetableEntry(
          id = "reviewed-$index", dayOfWeek = day, startMinute = start, endMinute = end, title = title,
          startDate = row["startDate"] as? String, endDate = row["endDate"] as? String
        )
      }
      val context = requireContext()
      FocusRuntime.get(context).saveTimetable(entries, validFrom, validUntil).also { refreshAmbientContext(context) }
    }

    AsyncFunction("pickFocusTimetable") { promise: Promise ->
      if (!timetablePromise.compareAndSet(null, promise)) {
        promise.reject("ERR_IMPORT_BUSY", "A timetable import is already open", null)
      } else {
        val activity = appContext.activityProvider?.currentActivity
        if (activity == null) {
          timetablePromise.getAndSet(null)?.reject("ERR_NO_ACTIVITY", "Open Attune to choose a timetable", null)
        } else {
          try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
              addCategory(Intent.CATEGORY_OPENABLE)
              type = "*/*"
              putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/pdf", "text/csv", "text/calendar", "text/plain", "application/octet-stream"))
              addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent, TIMETABLE_REQUEST)
          } catch (_: Exception) {
            timetablePromise.getAndSet(null)?.reject("ERR_PICKER_UNAVAILABLE", "No file picker is available on this phone", null)
          }
        }
      }
    }.runOnQueue(Queues.MAIN)

    OnActivityResult { _, payload ->
      if (payload.requestCode == TIMETABLE_REQUEST) {
        val uri = payload.data?.data
        if (payload.resultCode != Activity.RESULT_OK || uri == null) {
          timetablePromise.getAndSet(null)?.resolve(mapOf("cancelled" to true))
        } else {
          val context = requireContext().applicationContext
          timetableWorker.execute {
            try {
              val result = AndroidTimetableImporter(context).importUri(uri)
              timetablePromise.getAndSet(null)?.resolve(result)
            } catch (_: Exception) {
              timetablePromise.getAndSet(null)?.reject("ERR_TIMETABLE_READ", "Could not read this timetable. Try a clearer image or a CSV file.", null)
            }
          }
        }
      }
    }

    OnActivityEntersForeground {
      val context = appContext.reactContext?.applicationContext
      if (context != null && !timetableWorker.isShutdown) {
        timetableWorker.execute { runCatching { FocusRuntime.get(context).evaluate() } }
      }
    }

    AsyncFunction("startService") { service: String ->
      startService(service)
    }

    AsyncFunction("stopService") { service: String ->
      stopService(service)
    }

    AsyncFunction("setAmbientCountdownAvailable") { available: Boolean ->
      AmbientRingerCountdown.live.setAvailable(available)
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("showAmbientCountdown") { id: Int ->
      AmbientRingerCountdown.live.shown(id)
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("cancelAmbientCountdown") { id: Int ->
      AmbientRingerCountdown.live.cancel(id)
    }.runOnQueue(Queues.MAIN)

    OnStartObserving("onNotificationRanked") { beginObserving() }
    OnStartObserving("onInboxChanged") { beginObserving() }
    OnStartObserving("onAmbientSample") { beginObserving() }
    OnStartObserving("onAmbientRingerCountdown") { beginObserving() }
    OnStartObserving("onAttentionFrame") { beginObserving() }
    OnStartObserving("onNativeStatusChanged") { beginObserving() }
    OnStopObserving("onNotificationRanked") { endObserving() }
    OnStopObserving("onInboxChanged") { endObserving() }
    OnStopObserving("onAmbientSample") { endObserving() }
    OnStopObserving("onAmbientRingerCountdown") { endObserving() }
    OnStopObserving("onAttentionFrame") { endObserving() }
    OnStopObserving("onNativeStatusChanged") { endObserving() }

    OnDestroy {
      AmbientRingerCountdown.live.setAvailable(false)
      GazeCalibrationRuntime.interrupt()
      timetablePromise.getAndSet(null)?.resolve(mapOf("cancelled" to true))
      // Let in-flight OCR finish before its bitmap is recycled; cancellation must not interrupt
      // Tasks.await while ML Kit may still be using the image. Import never saves or enables DND.
      timetableWorker.shutdown()
      synchronized(this@AttuneNativeModule) {
        observerCount = 0
        AttuneEventHub.remove(eventListener)
      }
      eventHandler.removeCallbacksAndMessages(null)
    }
  }

  private fun requireContext(): Context = appContext.reactContext
    ?: throw IllegalStateException("Attune native context is not available")

  private fun historyStore(): NativeHistoryStore =
    NativeHistoryStore(requireContext().filesDir.resolve("attune_history.json"))

  private fun notificationEngine(): NotificationEngine = NotificationEngine.get(requireContext())

  private fun historySnapshot(kind: String?, limit: Int): Map<String, Any?> {
    val store = historyStore()
    val boundedLimit = limit.coerceIn(0, 500)
    return when (kind?.trim()?.lowercase()) {
      "ambient", "volume" -> mapOf("kind" to "ambient", "records" to store.ambientSamples(boundedLimit).map { it.toMap() })
      "context", "interruptibility" -> mapOf("kind" to "context", "records" to store.contextHistory(boundedLimit).map { it.toMap() })
      "dnd", "focus" -> mapOf("kind" to "dnd", "records" to store.dndHistory(boundedLimit).map { it.toMap() })
      "attention", "screen_time" -> mapOf("kind" to "attention", "records" to store.attentionHistory(boundedLimit).map { it.toMap() })
      "notification", "notifications" -> mapOf("kind" to "notifications", "records" to store.notificationRecords(boundedLimit).map { it.toMap() })
      else -> mapOf(
        "kind" to "all",
        "ambient" to store.ambientSamples(boundedLimit).map { it.toMap() },
        "context" to store.contextHistory(boundedLimit).map { it.toMap() },
        "dnd" to store.dndHistory(boundedLimit).map { it.toMap() },
        "attention" to store.attentionHistory(boundedLimit).map { it.toMap() },
        "notifications" to store.notificationRecords(boundedLimit).map { it.toMap() }
      )
    }
  }

  private fun clearHistory(kind: String?): Boolean {
    val store = historyStore()
    return when (kind?.trim()?.lowercase()) {
      "ambient", "volume" -> store.clearAmbient()
      "context", "interruptibility" -> store.clearContext()
      "dnd", "focus" -> store.clearDnd()
      "attention", "screen_time" -> {
        GazeCalibrationRuntime.command(requireContext(), "delete", false)
        store.clearAttention()
      }
      "notification", "notifications" -> {
        val engine = notificationEngine()
        NotificationEngine.serial { engine.clearAll() }
      }
      null, "", "all" -> {
        GazeCalibrationRuntime.command(requireContext(), "delete", false)
        val engine = notificationEngine()
        val notifications = NotificationEngine.serial { engine.clearAll() }
        store.clearAll() && notifications
      }
      else -> false
    }
  }

  private fun beginObserving() {
    synchronized(this) {
      observerCount += 1
      if (observerCount == 1) AttuneEventHub.add(eventListener)
    }
  }

  private fun endObserving() {
    synchronized(this) {
      observerCount = (observerCount - 1).coerceAtLeast(0)
      if (observerCount == 0) AttuneEventHub.remove(eventListener)
    }
  }

  private fun statusSnapshot(): Map<String, Any?> {
    val context = requireContext()
    val dnd = AndroidDndPolicyController(context)
    val contextSnapshot = AndroidContextSnapshotProvider(context).snapshot()
    val usageWindow = usageSource.refreshAttentionEvidence().window
    val attention = AttentionMeasurementRecorder.currentEvent(context)
    val nowMs = System.currentTimeMillis()
    val dayStartMs = AttentionMeasurementRecorder.localDayStart(nowMs)
    val dailyUsage = usageSource.dailyWindow(dayStartMs, nowMs)
    if (dailyUsage.usageAccessGranted && dailyUsage.status != "usage_stats_unavailable") {
      historyStore().upsertAttentionSnapshot(dayStartMs, dailyUsage.foregroundMs, UsageStatsAttentionClassifier().classify(dailyUsage))
    }
    val permissions = mapOf(
      "notificationAccess" to NotificationAccessChecker.isEnabled(context),
      "postNotifications" to if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        hasRuntimePermission(context, Manifest.permission.POST_NOTIFICATIONS)
      } else true,
      "dndPolicy" to dnd.hasPolicyAccess(),
      "usageAccess" to usageWindow.usageAccessGranted,
      "activityRecognition" to contextSnapshot.activityRecognitionAccessGranted,
      "calendar" to contextSnapshot.calendarAccessGranted,
      "location" to (contextSnapshot.fineLocationAccessGranted || contextSnapshot.coarseLocationAccessGranted),
      "camera" to hasRuntimePermission(context, Manifest.permission.CAMERA),
      "microphone" to hasRuntimePermission(context, Manifest.permission.RECORD_AUDIO),
      "batteryExemption" to isIgnoringBatteryOptimizations(context),
      "keyboardEnabled" to isKeyboardSelected(context)
    )
    val focus = FocusRuntime.get(context).status()
    return mapOf(
      "permissions" to permissions,
      "notificationAccess" to NotificationAccessChecker.isEnabled(context),
      "notificationListenerConnected" to NotificationListenerHealth.connected,
      "notificationHealth" to NotificationListenerHealth.snapshot(context),
      "notificationSemantics" to app.attune.attunenative.notification.NotificationSemanticRuntime.toMap(),
      "dndPolicyAccess" to dnd.hasPolicyAccess(),
      "dndFilter" to focus["dndFilter"],
      "focus" to focus,
      "usageStatsAccess" to usageWindow.usageAccessGranted,
      "calendarAccess" to contextSnapshot.calendarAccessGranted,
      "calendarBusy" to contextSnapshot.calendarBusy,
      "foregroundPackage" to contextSnapshot.foregroundPackage,
      "context" to contextSnapshot.statusMap(),
      "wifiSsid" to contextSnapshot.wifiSsid,
      "wifiSsidSource" to contextSnapshot.wifiSsidSource,
      "cameraPermission" to hasRuntimePermission(context, Manifest.permission.CAMERA),
      "microphonePermission" to hasRuntimePermission(context, Manifest.permission.RECORD_AUDIO),
      "camera" to CameraAttentionRuntime.status.toMap(),
      "attentionSensors" to AttentionSensorRuntime.status.toMap(),
      "ambient" to mapOf(
        "running" to AmbientRuntime.running,
        "lastSample" to AmbientRuntime.lastSample,
        "lastDb" to AmbientRuntime.lastDb,
        "environment" to AmbientRuntime.environment,
        "source" to AmbientRuntime.source,
        "confidence" to AmbientRuntime.confidence,
        "lastReason" to AmbientRuntime.lastReason,
        "speechDetected" to AmbientRuntime.speechDetected,
        "protectedContext" to AmbientRuntime.protectedContext,
        "lastDecision" to AmbientRuntime.lastDecision?.toMap(),
        "error" to AmbientRuntime.error
      ),
      "ambientProfiles" to AmbientProfileRuntime.get(context).status(),
      "keyboardSelected" to isKeyboardSelected(context),
      "keyboardLearningAllowed" to KeyboardRuntime.learningAllowed,
      "keyboardLearnedTokenCount" to KeyboardRuntime.learnedTokenCount,
      "keyboard" to mapOf(
        "wordsLearned" to KeyboardRuntime.learnedTokenCount,
        "wordsTyped" to KeyboardRuntime.wordsTyped,
        "suggestionsDisplayed" to KeyboardRuntime.suggestionsDisplayed,
        "suggestionsAccepted" to KeyboardRuntime.suggestionsAccepted,
        "suggestionAcceptanceRate" to KeyboardRuntime.acceptanceRate,
        "correctionsAvoided" to KeyboardRuntime.suggestionsAccepted,
        "keystrokesSaved" to KeyboardRuntime.keystrokesSaved,
        "languageMix" to mapOf(
          "english" to KeyboardRuntime.languageEnglish,
          "hinglish" to KeyboardRuntime.languageHinglish,
          "other" to KeyboardRuntime.languageOther
        ),
        "federated" to mapOf(
          "joined" to FederatedKeyboardRuntime(requireContext()).status().joined,
          "rounds" to FederatedKeyboardRuntime(requireContext()).status().rounds,
          "modelVersion" to FederatedKeyboardRuntime(requireContext()).status().modelVersion,
          "lastSync" to FederatedKeyboardRuntime(requireContext()).status().lastSync,
          "epsilon" to FederatedKeyboardRuntime(requireContext()).status().epsilon
        )
      ),
      "attention" to attention,
      "usageWindow" to mapOf(
        "foregroundMs" to dailyUsage.foregroundMs,
        "topPackage" to usageWindow.topPackage,
        "source" to "usage_stats"
      )
    )
  }

  private fun checkPermission(permission: String): Boolean {
    val context = requireContext()
    return when (permission.trim().lowercase()) {
      "notification_access", "notifications" -> NotificationAccessChecker.isEnabled(context)
      "post_notifications", "post-notifications" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        hasRuntimePermission(context, Manifest.permission.POST_NOTIFICATIONS)
      } else true
      "dnd_policy", "notification_policy" -> AndroidDndPolicyController(context).hasPolicyAccess()
      "usage_stats", "usage" -> AndroidContextSnapshotProvider(context).hasUsageStatsAccess()
      "calendar" -> contextSnapshotHasCalendarAccess(context)
      "activity_recognition", "activity" -> AndroidContextSnapshotProvider(context).hasActivityRecognitionAccess()
      "location" -> AndroidContextSnapshotProvider(context).hasLocationAccess()
      "camera" -> hasRuntimePermission(context, Manifest.permission.CAMERA)
      "microphone", "audio" -> hasRuntimePermission(context, Manifest.permission.RECORD_AUDIO)
      "battery_exemption", "battery" -> isIgnoringBatteryOptimizations(context)
      "keyboard", "keyboard_selected" -> isKeyboardSelected(context)
      else -> false
    }
  }

  private fun openSettings(setting: String): Boolean {
    val context = requireContext()
    val intent = when (setting.trim().lowercase()) {
      "notification_access", "notifications" -> Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
      "dnd_policy", "notification_policy" -> AndroidDndPolicyController(context).settingsIntent()
      "focus_warning" -> FocusPlatform(context).warningSettingsIntent()
      "usage_stats", "usage" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
      "battery_exemption", "battery" -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
      "calendar" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = android.net.Uri.parse("package:${context.packageName}")
      }
      "keyboard", "keyboard_selected" -> Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
      "camera", "microphone", "audio" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = android.net.Uri.parse("package:${context.packageName}")
      }
      "app", "application" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = android.net.Uri.parse("package:${context.packageName}")
      }
      "app_notifications", "post_notifications" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
      } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = android.net.Uri.parse("package:${context.packageName}") }
      }
      "priority_channel", "digest_channel" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        AttuneNotificationChannels.ensure(context)
        Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
          .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
          .putExtra(
            Settings.EXTRA_CHANNEL_ID,
            if (setting.trim().lowercase() == "priority_channel") AttuneNotificationChannels.PRIORITY else AttuneNotificationChannels.DIGEST
          )
      } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = android.net.Uri.parse("package:${context.packageName}") }
      }
      else -> return false
    }
    return runCatching {
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
      true
    }.getOrDefault(false)
  }

  private fun startService(service: String): Boolean {
    val context = requireContext()
    val requested = service.trim().lowercase()
    if (requested == "attention" || requested == "camera") {
      val cameraGranted = hasRuntimePermission(context, Manifest.permission.CAMERA)
      if (requested == "camera" && !cameraGranted) return false
      // The motion service owns accounting even when camera permission is denied or revoked.
      val sensors = launchForeground(context, Intent(context, app.attune.attunenative.attention.AttuneAttentionSensorService::class.java))
      if (!sensors) return false
      val camera = cameraGranted && launchForeground(context, Intent(context, app.attune.attunenative.attention.AttuneAttentionCameraService::class.java))
      return if (requested == "camera") camera else sensors
    }
    if (requested in setOf("ambient", "audio", "volume", "ambient_context")) {
      if (requested != "ambient_context" && hasRuntimePermission(context, Manifest.permission.RECORD_AUDIO)) {
        launchForeground(context, Intent(context, app.attune.attunenative.ambient.AttuneAmbientAudioService::class.java))
      }
      return AmbientProfileRuntime.get(context).setContextEnabled(true)
    }
    if (requested !in setOf("notification", "notifications") || !NotificationAccessChecker.isEnabled(context)) {
      return false
    }
    AttuneNotificationChannels.ensure(context)
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
    android.service.notification.NotificationListenerService.requestRebind(
      ComponentName(context, AttuneNotificationListenerService::class.java)
    )
    return true
  }

  private fun launchForeground(context: Context, intent: Intent): Boolean = runCatching {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        context.startForegroundService(intent)
      } else {
        context.startService(intent)
      }
      true
    }.getOrDefault(false)

  private fun stopService(service: String): Boolean {
    val context = requireContext()
    if (service.trim().lowercase() == "attention") {
      context.stopService(Intent(context, app.attune.attunenative.attention.AttuneAttentionCameraService::class.java))
      context.stopService(Intent(context, app.attune.attunenative.attention.AttuneAttentionSensorService::class.java))
      return true
    }
    if (service.trim().lowercase() in setOf("ambient", "audio", "volume", "ambient_context")) {
      val stopped = AmbientProfileRuntime.get(context).setContextEnabled(false)
      context.stopService(Intent(context, app.attune.attunenative.ambient.AttuneAmbientAudioService::class.java))
      return stopped
    }
    val intent = when (service.trim().lowercase()) {
      "camera" -> Intent(context, app.attune.attunenative.attention.AttuneAttentionCameraService::class.java)
      else -> return false
    }
    val stopped = context.stopService(intent)
    // Stopping ambient sensing succeeds even when Android has already stopped the service.
    return stopped || service.trim().lowercase() in setOf("ambient", "audio", "volume")
  }

  private fun refreshAmbientContext(context: Context) {
    if (AmbientUserSettingsStore(context).contextEnabled()) {
      runCatching { AmbientProfileRuntime.get(context).reconcile() }
    }
  }

  private fun hasRuntimePermission(context: Context, permission: String): Boolean =
    runCatching { context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

  private fun isIgnoringBatteryOptimizations(context: Context): Boolean = runCatching {
    val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
    power.isIgnoringBatteryOptimizations(context.packageName)
  }.getOrDefault(false)

  private fun contextSnapshotHasCalendarAccess(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

  private fun isKeyboardSelected(context: Context): Boolean {
    val selected = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
      ?: return false
    val expected = ComponentName(context, AttuneInputMethodService::class.java)
    return selected == expected.flattenToString()
  }
}

package app.attune.attunenative.ambient

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import app.attune.attunenative.AttuneEventHub
import app.attune.attunenative.focus.FocusRuntime
import app.attune.attunenative.focus.FocusTimetable
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Pure mapping from a profile target fraction to a concrete ring-stream step, plus write gating. */
data class VolumeApplyDecision(
  val targetVolume: Int,
  val changed: Boolean,
  val reason: String
)

object VolumeApplication {
  /**
   * Maps a 0..1 target fraction onto the device's real ring range. The profile target is explicit,
   * so it is not clamped to the ambient min/max curve settings.
   */
  fun targetVolume(fraction: Double, minVolume: Int, maxVolume: Int): Int {
    val lo = minVolume.coerceAtMost(maxVolume)
    val hi = maxVolume.coerceAtLeast(minVolume)
    val range = (hi - lo).coerceAtLeast(0)
    val clamped = if (fraction.isFinite()) fraction.coerceIn(0.0, 1.0) else 0.0
    return (lo + Math.round(clamped * range).toInt()).coerceIn(lo, hi)
  }

  /**
   * Decides whether a scheduled write may happen. Silent/vibrate modes are never overridden, and
   * headphone volume is left alone when the user asked for that. An unchanged target is a no-op.
   */
  fun decide(
    targetVolume: Int,
    currentVolume: Int,
    ringerMode: AmbientRingerMode,
    headphonesConnected: Boolean,
    leaveHeadphonesAlone: Boolean
  ): VolumeApplyDecision = when {
    ringerMode == AmbientRingerMode.SILENT -> VolumeApplyDecision(currentVolume, false, "ringer_mode_silent")
    ringerMode == AmbientRingerMode.VIBRATE -> VolumeApplyDecision(currentVolume, false, "ringer_mode_vibrate")
    ringerMode == AmbientRingerMode.UNKNOWN -> VolumeApplyDecision(currentVolume, false, "ringer_mode_unknown")
    headphonesConnected && leaveHeadphonesAlone -> VolumeApplyDecision(currentVolume, false, "headphones_connected")
    targetVolume == currentVolume -> VolumeApplyDecision(targetVolume, false, "already_at_target")
    else -> VolumeApplyDecision(targetVolume, true, "scheduled_profile")
  }

  /**
   * Identifies an applied window by profile, window start and target. A manual ringer change leaves
   * this key untouched, but editing the saved target produces a new key so the window re-applies.
   */
  fun appliedWindowKey(profile: VolumeProfile, startAt: Long): String =
    "${profile.id}@$startAt@${profile.targetVolumeFraction}"
}

/** Plan for the next scheduler alarm, optionally a bounded retry for a deferred write. */
data class AmbientProfileAlarmPlan(
  val alarmAtMs: Long?,
  val retry: Boolean
)

object AmbientProfileScheduling {
  const val RETRY_INTERVAL_MS = 60_000L

  /**
   * Picks the earliest of the next real profile boundary and, when a write was deferred, a retry
   * strictly before the active window end. A retry is never placed at or beyond the end, and no
   * retry is produced without an active window.
   */
  fun plan(
    now: Long,
    nextBoundaryAtMs: Long?,
    activeEndAtMs: Long?,
    retryDeferred: Boolean,
    retryIntervalMs: Long = RETRY_INTERVAL_MS
  ): AmbientProfileAlarmPlan {
    val retryAt = if (retryDeferred && activeEndAtMs != null && retryIntervalMs > 0) {
      val candidate = now + retryIntervalMs
      if (candidate < activeEndAtMs) candidate else null
    } else {
      null
    }
    val alarmAtMs = listOfNotNull(nextBoundaryAtMs, retryAt).minOrNull()
    return AmbientProfileAlarmPlan(alarmAtMs, retryAt != null && alarmAtMs == retryAt)
  }
}

/** Ring-volume ownership Attune established for a scheduled profile change. */
data class VolumeOwnership(
  val originalVolume: Int?,
  val lastAppliedVolume: Int?,
  val ownsVolume: Boolean
)

sealed class VolumeRestoreDecision {
  object None : VolumeRestoreDecision()
  object Defer : VolumeRestoreDecision()
  object Relinquish : VolumeRestoreDecision()
  data class Restore(val originalVolume: Int) : VolumeRestoreDecision()
}

/** Pure ownership transitions so persistence-free decisions can be unit tested. */
object VolumeOwnershipPolicy {
  /** Keeps the first baseline across consecutive profiles and updates only after a real write. */
  fun afterWriteAttempt(
    ownership: VolumeOwnership,
    currentBeforeWrite: Int,
    appliedVolume: Int,
    applied: Boolean
  ): VolumeOwnership {
    if (!applied) return ownership
    val baseline = if (ownership.ownsVolume && ownership.originalVolume != null) {
      ownership.originalVolume
    } else {
      currentBeforeWrite
    }
    return VolumeOwnership(originalVolume = baseline, lastAppliedVolume = appliedVolume, ownsVolume = true)
  }

  /**
   * Restores only when the current volume still matches Attune's last write. Silent/vibrate modes
   * defer the decision so an unreliable volume reading cannot discard ownership.
   */
  fun restoreDecision(
    ownership: VolumeOwnership,
    currentVolume: Int,
    ringerMode: AmbientRingerMode,
    headphonesConnected: Boolean = false,
    leaveHeadphonesAlone: Boolean = false
  ): VolumeRestoreDecision {
    if (!ownership.ownsVolume) return VolumeRestoreDecision.None
    if (ringerMode != AmbientRingerMode.NORMAL) return VolumeRestoreDecision.Defer
    val original = ownership.originalVolume ?: return VolumeRestoreDecision.Relinquish
    val lastApplied = ownership.lastAppliedVolume ?: return VolumeRestoreDecision.Relinquish
    if (currentVolume != lastApplied) return VolumeRestoreDecision.Relinquish
    if (headphonesConnected && leaveHeadphonesAlone) return VolumeRestoreDecision.Defer
    return VolumeRestoreDecision.Restore(original)
  }

  fun afterRestoreAttempt(
    ownership: VolumeOwnership,
    decision: VolumeRestoreDecision,
    writeSucceeded: Boolean
  ): VolumeOwnership = when (decision) {
    is VolumeRestoreDecision.Restore -> if (writeSucceeded) cleared() else ownership
    VolumeRestoreDecision.Relinquish -> cleared()
    VolumeRestoreDecision.None, VolumeRestoreDecision.Defer -> ownership
  }

  fun cleared(): VolumeOwnership = VolumeOwnership(null, null, ownsVolume = false)
}

/**
 * Single-process owner for scheduled ringer profiles. It resolves the active profile, writes only
 * the ring stream, and arms the next inexact boundary alarm. It is independent of microphone
 * sensing: the profile target is explicit, so no audio permission or foreground service is used.
 *
 * Only the ring stream is touched. Silent/vibrate modes are never overridden, headphone volume is
 * respected, and a manual change during an already-applied window is left alone until the next
 * boundary. State is persisted so a process restart does not re-assert an already-applied window.
 */
class AmbientProfileRuntime private constructor(
  private val context: Context,
  private val store: VolumeProfileStore = VolumeProfileStore(context),
  private val settingsStore: AmbientUserSettingsStore = AmbientUserSettingsStore(context),
  private val controller: SystemVolumeController = AndroidSystemVolumeController(context),
  private val platform: AmbientProfilePlatform = AmbientProfilePlatform(context),
  private val zone: () -> ZoneId = { ZoneId.systemDefault() },
  private val clock: () -> Long = { System.currentTimeMillis() }
) {
  private val preferences = context.getSharedPreferences("attune_ambient_profile_runtime", Context.MODE_PRIVATE)

  private var lastAppliedWindowKey: String? = preferences.getString(KEY_APPLIED_WINDOW, null)
  private var armed = false
  private var enabledProfileCount = 0
  private var activeProfileId: String? = null
  private var nextBoundaryAtMs: Long? = null
  private var lastResult: String? = null
  private var lastTargetVolume: Int? = null
  private var lastAppliedAtMs: Long? = null
  private var ownership: VolumeOwnership = loadOwnership()
  private val contextQuiet = AndroidAmbientQuiet(context, controller, settingsStore, store)
  private val contextWorker = Executors.newSingleThreadExecutor { task ->
    Thread(task, "AttuneAmbientContext").apply { isDaemon = true }
  }
  private val contextCheckRunning = AtomicBoolean(false)
  private val contextGeneration = AtomicLong()
  @Volatile private var contextResult: String? = null
  private var nextContextAtMs: Long? = null

  /** Resolves the current window, applies it once, and arms the next boundary or bounded retry. Idempotent. */
  fun reconcile(): Map<String, Any?> {
    val status = reconcileProfiles()
    if (contextModeActive()) contextWorker.execute { checkContext() }
    return status
  }

  private fun reconcileProfiles(): Map<String, Any?> = synchronized(LOCK) {
    val now = clock()
    val profiles = store.read()
    enabledProfileCount = profiles.count { it.enabled }
    val active = VolumeProfileResolver.resolve(profiles, now, zone())
    activeProfileId = active?.profile?.id
    if (active == null) {
      if (lastAppliedWindowKey != null) persistAppliedWindow(null)
      lastAppliedWindowKey = null
      lastResult = if (enabledProfileCount == 0) "no_enabled_profiles" else "no_active_profile"
      restoreIfNeeded()
      scheduleNext(profiles, now)
      return@synchronized publishAndStatus()
    }

    val key = VolumeApplication.appliedWindowKey(active.profile, active.startAt)
    var retryDeferred = false
    if (key != lastAppliedWindowKey) {
      val settings = settingsStore.read()
      val min = controller.minRingVolume()
      val max = controller.maxRingVolume()
      val target = VolumeApplication.targetVolume(active.profile.targetVolumeFraction, min, max)
      val current = controller.currentRingVolume()
      lastTargetVolume = target
      val decision = VolumeApplication.decide(
        targetVolume = target,
        currentVolume = current,
        ringerMode = controller.ringerMode(),
        headphonesConnected = controller.headphonesConnected(),
        leaveHeadphonesAlone = settings.leaveHeadphonesAlone
      )
      val applied = decision.changed && controller.setRingVolume(decision.targetVolume, settings.leaveHeadphonesAlone)
      val updatedOwnership = VolumeOwnershipPolicy.afterWriteAttempt(ownership, current, decision.targetVolume, applied)
      if (updatedOwnership != ownership) {
        ownership = updatedOwnership
        persistOwnership(ownership)
      }
      lastResult = if (decision.changed && !applied) "volume_write_rejected" else decision.reason
      // Silent, vibrate, headphones and rejected writes are not marked applied. Schedule a bounded
      // retry so the profile can apply once conditions allow, without waiting for the next boundary.
      if (applied || decision.reason == "already_at_target") {
        lastAppliedWindowKey = key
        persistAppliedWindow(key)
        if (applied) lastAppliedAtMs = now
      } else {
        retryDeferred = true
      }
    } else {
      lastResult = "already_applied"
    }
    scheduleNext(profiles, now, active.endAt, retryDeferred)
    publishAndStatus()
  }

  /** Read-only status for the UI and the native snapshot. Never writes or reschedules. */
  fun status(): Map<String, Any?> = synchronized(LOCK) { statusLocked() }

  internal fun onAlarm() {
    reconcileProfiles()
    // Keep the receiver's goAsync lifetime through the five-second warning.
    checkContext()
  }

  internal fun onClockOrBootChanged() {
    // Elapsed-based alarms and window offsets are invalid after a civil-time or boot change.
    onAlarm()
  }

  fun setContextEnabled(enabled: Boolean): Boolean {
    if (!settingsStore.setContextEnabled(enabled)) return false
    contextGeneration.incrementAndGet()
    if (!enabled) contextResult = null
    reconcile()
    return true
  }

  private fun hasPermission(permission: String): Boolean =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

  private fun contextModeActive(): Boolean = settingsStore.contextEnabled() &&
    (!AmbientRuntime.running || !hasPermission(Manifest.permission.RECORD_AUDIO))

  private fun checkContext() {
    if (!contextModeActive() || !contextCheckRunning.compareAndSet(false, true)) return
    try {
      val generation = contextGeneration.get()
      val stillEnabled = { contextGeneration.get() == generation && contextModeActive() }
      val reason = runCatching {
        if (!stillEnabled()) return@runCatching null
        if (contextQuiet.hasActiveVolumeProfile()) return@runCatching "scheduled_profile_active"
        val quiet = contextQuiet.current() ?: return@runCatching "no_matching_context"
        contextQuiet.decide(quiet, controller.currentRingVolume(), stillEnabled).reason
      }.getOrDefault("context_check_unavailable")
      if (stillEnabled() && contextResult != reason) {
        contextResult = reason
        AttuneEventHub.publish("onNativeStatusChanged", mapOf("ambientProfilesChanged" to true))
      }
    } finally {
      contextCheckRunning.set(false)
    }
  }

  private fun scheduleNext(
    profiles: List<VolumeProfile>,
    now: Long,
    activeEndAtMs: Long? = null,
    retryDeferred: Boolean = false
  ) {
    val boundary = VolumeProfileResolver.nextBoundary(profiles, now, zone())
    val plan = AmbientProfileScheduling.plan(now, boundary, activeEndAtMs, retryDeferred)
    nextBoundaryAtMs = plan.alarmAtMs
    nextContextAtMs = if (settingsStore.contextEnabled()) {
      val (schedule, anchor) = FocusRuntime.get(context).ambientScheduleAndPlace()
      val canCheckPlace = anchor != null && (
        hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ||
          hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
          (Build.VERSION.SDK_INT >= 33 && hasPermission(Manifest.permission.NEARBY_WIFI_DEVICES))
        )
      val nextClass = if (canCheckPlace || settingsStore.allowTimetableOnly()) {
        FocusTimetable.nextBoundary(schedule, now, false, zone().id)
      } else null
      nextAmbientContextCheck(now, true, nextClass, canCheckPlace)
    } else null
    val nextCheck = listOfNotNull(plan.alarmAtMs, nextContextAtMs).minOrNull()
    armed = if (nextCheck == null) {
      platform.cancel()
      false
    } else {
      platform.schedule(nextCheck)
    }
  }

  private fun persistAppliedWindow(key: String?) {
    val editor = preferences.edit()
    if (key == null) editor.remove(KEY_APPLIED_WINDOW) else editor.putString(KEY_APPLIED_WINDOW, key)
    editor.commit()
  }

  private fun loadOwnership(): VolumeOwnership {
    val owns = preferences.getBoolean(KEY_OWNS_VOLUME, false)
    val original = preferences.getInt(KEY_ORIGINAL_VOLUME, NO_VOLUME).takeIf { it != NO_VOLUME }
    val lastApplied = preferences.getInt(KEY_LAST_APPLIED_VOLUME, NO_VOLUME).takeIf { it != NO_VOLUME }
    return VolumeOwnership(original, lastApplied, owns)
  }

  private fun persistOwnership(value: VolumeOwnership) {
    val editor = preferences.edit()
    val original = value.originalVolume
    val lastApplied = value.lastAppliedVolume
    if (value.ownsVolume && original != null && lastApplied != null) {
      editor.putBoolean(KEY_OWNS_VOLUME, true)
        .putInt(KEY_ORIGINAL_VOLUME, original)
        .putInt(KEY_LAST_APPLIED_VOLUME, lastApplied)
    } else {
      editor.remove(KEY_OWNS_VOLUME)
        .remove(KEY_ORIGINAL_VOLUME)
        .remove(KEY_LAST_APPLIED_VOLUME)
    }
    editor.commit()
  }

  private fun restoreIfNeeded() {
    val settings = settingsStore.read()
    val decision = VolumeOwnershipPolicy.restoreDecision(
      ownership = ownership,
      currentVolume = controller.currentRingVolume(),
      ringerMode = controller.ringerMode(),
      headphonesConnected = controller.headphonesConnected(),
      leaveHeadphonesAlone = settings.leaveHeadphonesAlone
    )
    val restored = when (decision) {
      is VolumeRestoreDecision.Restore ->
        controller.setRingVolume(decision.originalVolume, respectHeadphones = false)
      else -> false
    }
    val updated = VolumeOwnershipPolicy.afterRestoreAttempt(ownership, decision, restored)
    if (updated != ownership) {
      ownership = updated
      persistOwnership(updated)
    }
  }

  private fun publishAndStatus(): Map<String, Any?> {
    val status = statusLocked()
    runCatching { AttuneEventHub.publish("onNativeStatusChanged", mapOf("ambientProfilesChanged" to true)) }
    return status
  }

  private fun statusLocked(): Map<String, Any?> = mapOf(
    "armed" to armed,
    "enabledProfileCount" to enabledProfileCount,
    "activeProfileId" to activeProfileId,
    "nextBoundaryAtMs" to nextBoundaryAtMs,
    "contextModeActive" to contextModeActive(),
    "contextLastResult" to contextResult.takeIf { contextModeActive() },
    "nextContextAtMs" to nextContextAtMs,
    "lastResult" to lastResult,
    "lastTargetVolume" to lastTargetVolume,
    "lastAppliedAtMs" to lastAppliedAtMs,
    "ownsRingVolume" to ownership.ownsVolume,
    "originalRingVolume" to ownership.originalVolume,
    "timeZone" to zone().id,
    "source" to "scheduled_profile",
    "confidence" to null,
    "limitations" to LIMITATIONS
  )

  companion object {
    private val LOCK = Any()
    @Volatile private var instance: AmbientProfileRuntime? = null
    private const val KEY_APPLIED_WINDOW = "last_applied_window"
    private const val KEY_OWNS_VOLUME = "owns_ring_volume"
    private const val KEY_ORIGINAL_VOLUME = "original_ring_volume"
    private const val KEY_LAST_APPLIED_VOLUME = "last_applied_ring_volume"
    private const val NO_VOLUME = -1
    private val LIMITATIONS = listOf(
      "Scheduled profiles change only the ring stream; notification, media and alarm volumes are untouched.",
      "Attune restores the ring volume it changed once the last profile ends, but never overwrites a volume the user set later.",
      "Restoration also waits for headphones to disconnect when you asked to leave headphone volume alone.",
      "Restoration waits for normal ringer mode; a deferred restore retries on the next reconcile (app open or next profile boundary).",
      "Silent and vibrate modes are never overridden; the profile waits for normal ringer mode.",
      "A manual volume change during an applied window is left alone until the next scheduled boundary.",
      "Inexact Android alarms and Doze can delay a change; deferred writes retry about once a minute while the window is active, and opening the app reconciles immediately.",
      "An Android force-stop cancels alarms; scheduled profiles resume after the app is opened again.",
      "Scheduling needs no microphone or location; only the saved profile times and target are used on this phone."
    )

    fun get(context: Context): AmbientProfileRuntime = instance ?: synchronized(LOCK) {
      instance ?: AmbientProfileRuntime(context.applicationContext).also { instance = it }
    }
  }
}

package app.attune.attunenative.context

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import app.attune.attunenative.focus.FocusReceiverExecutor
import app.attune.attunenative.focus.FocusRuntime
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity

internal data class FocusActivityTransition(val activity: ActivityKind, val entered: Boolean, val elapsedMs: Long)

internal fun activityRecognitionPermission(): String = if (Build.VERSION.SDK_INT >= 29) {
  Manifest.permission.ACTIVITY_RECOGNITION
} else {
  "com.google.android.gms.permission.ACTIVITY_RECOGNITION"
}

internal class FocusActivityState {
  private var current: FocusActivityTransition? = null
  private var lastElapsedMs = 0L

  fun clear() {
    current = null
    lastElapsedMs = 0L
  }

  fun accept(events: List<FocusActivityTransition>, nowElapsedMs: Long): Boolean {
    var changed = false
    for (event in events) {
      if (event.activity == ActivityKind.UNKNOWN || event.elapsedMs <= 0 ||
        event.elapsedMs < lastElapsedMs || event.elapsedMs > nowElapsedMs) continue
      lastElapsedMs = event.elapsedMs
      val next = if (event.entered) event else current?.takeUnless { it.activity == event.activity }
      if (current != next) {
        current = next
        changed = true
      }
    }
    return changed
  }

  fun evidence(nowElapsedMs: Long, nowWallMs: Long): SignalEvidence {
    val observation = current ?: return SignalEvidence.unavailable(SOURCE, "activity_no_recent_transition")
    val age = nowElapsedMs - observation.elapsedMs
    if (age < 0) return SignalEvidence.unavailable(SOURCE, "activity_observation_in_future")
    val observedAt = nowWallMs - age
    return if (age <= ContextEvidenceBuilder.FRESHNESS_WINDOW_MS) {
      SignalEvidence.available(observation.activity.name.lowercase(), SOURCE, observedAt)
    } else {
      SignalEvidence.stale(null, SOURCE, observedAt, "activity_transition_stale")
    }
  }

  companion object {
    const val SOURCE = "android_activity_transitions"
  }
}

/** Holds coarse transition evidence in process memory only. The OS/GMS provides the event cadence. */
object FocusActivitySignal {
  private val state = FocusActivityState()
  private var configured = false
  private var desired = false
  private var registered = false
  private var inFlight = false
  private var retryAtMs = 0L

  private fun hasPermission(context: Context): Boolean =
    context.checkSelfPermission(activityRecognitionPermission()) == PackageManager.PERMISSION_GRANTED

  @Synchronized
  fun setEnabled(context: Context, enabled: Boolean) {
    configured = true
    val shouldTrack = enabled && runCatching { hasPermission(context) }.getOrDefault(false)
    if (desired != shouldTrack) retryAtMs = 0L
    desired = shouldTrack
    if (!desired) state.clear()
    reconcile(context.applicationContext)
  }

  @Synchronized
  fun evidence(permissionGranted: Boolean, nowWallMs: Long): SignalEvidence = when {
    !permissionGranted -> SignalEvidence.unavailable(FocusActivityState.SOURCE, "activity_permission_required")
    !desired -> SignalEvidence.unavailable(FocusActivityState.SOURCE, "activity_tracking_disabled")
    retryAtMs > 0 && !registered && !inFlight ->
      SignalEvidence.readFailed(FocusActivityState.SOURCE, "activity_transition_registration_failed")
    else -> state.evidence(SystemClock.elapsedRealtime(), nowWallMs)
  }

  @Synchronized
  internal fun isConfigured(): Boolean = configured

  @Synchronized
  internal fun record(context: Context, events: List<FocusActivityTransition>): Boolean =
    desired && runCatching { hasPermission(context) }.getOrDefault(false) &&
      state.accept(events, SystemClock.elapsedRealtime())

  @SuppressLint("MissingPermission")
  private fun reconcile(context: Context) {
    if (inFlight) return
    if (!desired) {
      val token = callback(context, PendingIntent.FLAG_NO_CREATE) ?: return
      inFlight = true
      runCatching {
        ActivityRecognition.getClient(context).removeActivityTransitionUpdates(token).addOnCompleteListener {
          registrationFinished(context, false, true, token)
        }
      }.onFailure { registrationFinished(context, false, true, token) }
      return
    }
    if (registered || SystemClock.elapsedRealtime() < retryAtMs) return
    val token = callback(context, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
    inFlight = true
    runCatching {
      ActivityRecognition.getClient(context).requestActivityTransitionUpdates(TRANSITIONS, token)
        .addOnCompleteListener { registrationFinished(context, true, it.isSuccessful, token) }
    }.onFailure { registrationFinished(context, true, false, token) }
  }

  @Synchronized
  private fun registrationFinished(context: Context, enabling: Boolean, success: Boolean, token: PendingIntent) {
    inFlight = false
    registered = enabling && success
    if (!registered) token.cancel()
    if (enabling && !success) retryAtMs = SystemClock.elapsedRealtime() + RETRY_MS
    if (desired != enabling) reconcile(context)
  }

  private fun callback(context: Context, flags: Int): PendingIntent? {
    // The provider fills in transition extras. The mutable token is explicit and targets an
    // unexported receiver. It cannot resolve an arbitrary component.
    val mutability = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
    return PendingIntent.getBroadcast(context, REQUEST_CODE,
      Intent(context, FocusActivityReceiver::class.java).setAction(ACTION), flags or mutability)
  }

  internal const val ACTION = "app.attune.focus.ACTIVITY_TRANSITION"
  private const val REQUEST_CODE = 7150
  private const val RETRY_MS = 5 * 60_000L
  private val ACTIVITY_TYPES = mapOf(
    DetectedActivity.STILL to ActivityKind.STILL,
    DetectedActivity.WALKING to ActivityKind.WALKING,
    DetectedActivity.RUNNING to ActivityKind.RUNNING,
    DetectedActivity.IN_VEHICLE to ActivityKind.VEHICLE,
    DetectedActivity.ON_BICYCLE to ActivityKind.CYCLING
  )
  private val TRANSITIONS = ActivityTransitionRequest(ACTIVITY_TYPES.keys.flatMap { type ->
    listOf(ActivityTransition.ACTIVITY_TRANSITION_ENTER, ActivityTransition.ACTIVITY_TRANSITION_EXIT).map { transition ->
      ActivityTransition.Builder().setActivityType(type).setActivityTransition(transition).build()
    }
  })

  internal fun decode(intent: Intent): List<FocusActivityTransition> = runCatching {
    ActivityTransitionResult.extractResult(intent)?.transitionEvents?.mapNotNull { event ->
      val type = ACTIVITY_TYPES[event.activityType] ?: return@mapNotNull null
      val entered = when (event.transitionType) {
        ActivityTransition.ACTIVITY_TRANSITION_ENTER -> true
        ActivityTransition.ACTIVITY_TRANSITION_EXIT -> false
        else -> return@mapNotNull null
      }
      FocusActivityTransition(type, entered, event.elapsedRealTimeNanos / 1_000_000L)
    }.orEmpty()
  }.getOrDefault(emptyList())
}

class FocusActivityReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != FocusActivitySignal.ACTION) return
    val events = FocusActivitySignal.decode(intent)
    if (events.isEmpty()) return
    val result = goAsync()
    FocusReceiverExecutor.executor.execute {
      try {
        val runtime = FocusRuntime.get(context)
        if (!FocusActivitySignal.isConfigured()) runtime.evaluate()
        if (FocusActivitySignal.record(context, events)) runtime.evaluate()
      } finally {
        result.finish()
      }
    }
  }
}

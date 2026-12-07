package app.attune.attunenative.attention

import android.app.KeyguardManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import app.attune.attunenative.AttuneEventHub
import app.attune.attunenative.history.NativeHistoryStore
import java.io.File
import java.util.Calendar

/** Owned by the sensor foreground service, so accounting continues with the React UI closed. */
class AttentionMeasurementRecorder(private val context: Context) {
  private val usage = usageSource(context)
  private val store = NativeHistoryStore(File(context.filesDir, "attune_history.json"))
  private val tracker = AttentionIntervalTracker()
  private val pending = AttentionIntervalBuffer()
  private var lastFlushMs = 0L
  private var generation = NativeHistoryStore.attentionGeneration

  fun sample() {
    if (generation != NativeHistoryStore.attentionGeneration) {
      pending.clear()
      tracker.reset()
      generation = NativeHistoryStore.attentionGeneration
    }
    usage.refreshAttentionEvidence()
    val now = System.currentTimeMillis()
    val elapsed = SystemClock.elapsedRealtime()
    val selected = selectCurrent(elapsed, now)
    val window = selected.usage?.window
    val calendar = Calendar.getInstance().apply { timeInMillis = now }
    tracker.advance(AttentionTick(elapsed, now, localDayStart(now), selected.screenUsable &&
      window?.usageAccessGranted == true && window.status == "active_foreground", selected.evidence.classification,
      foregroundPackage = window?.topPackage, hourOfDay = calendar.get(Calendar.HOUR_OF_DAY)))?.let { interval ->
      pending.add(interval)
    }
    // Publish the same bounded selection used for accounting before slow history I/O.
    AttuneEventHub.publish("onAttentionFrame", selected.event())
    if (elapsed - lastFlushMs >= 15_000L) {
      flush()
      val baseline = usage.dailyWindow(localDayStart(now), now)
      if (baseline.usageAccessGranted && baseline.status != "usage_stats_unavailable") {
        store.upsertAttentionSnapshot(localDayStart(now), baseline.foregroundMs, UsageStatsAttentionClassifier().classify(baseline))
      }
      lastFlushMs = elapsed
    }
  }

  fun reset() {
    flush()
    tracker.reset()
  }

  private fun flush() {
    val allWritten = pending.flush { interval -> store.recordAttention(
      interval.dayStartMs, 0L, interval.classification, interval.durationMs,
      generation, interval.foregroundPackage, interval.hourOfDay
    ) }
    val historyError = when {
      pending.droppedDurationMs > 0L -> "attention_history_buffer_overflow"
      !allWritten -> "attention_history_write_failed"
      else -> null
    }
    val status = AttentionSensorRuntime.status
    if (historyError != null) AttentionSensorRuntime.status = status.copy(error = historyError)
    else if (status.error in setOf("attention_history_write_failed", "attention_history_buffer_overflow")) {
      AttentionSensorRuntime.status = status.copy(error = null)
    }
  }

  companion object {
    @Volatile private var sharedUsage: AndroidUsageStatsSource? = null

    // Camera callbacks, the recorder and UI snapshots share an incremental usage
    // cache instead of rescanning a day of UsageEvents for every camera frame.
    @Synchronized fun usageSource(context: Context): AndroidUsageStatsSource =
      sharedUsage ?: AndroidUsageStatsSource(context.applicationContext).also { sharedUsage = it }

    fun localDayStart(nowMs: Long): Long = Calendar.getInstance().apply {
      timeInMillis = nowMs
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun screenUsable(context: Context): Boolean {
      val observed = SystemClock.elapsedRealtime()
      val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
      val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
      val usable = power?.isInteractive == true && keyguard?.isKeyguardLocked != true
      AttentionScreenRuntime.publish(usable, observed)
      return usable
    }

    /** The context is retained for call-site compatibility; selection performs no Android queries. */
    @Suppress("UNUSED_PARAMETER")
    fun currentClassification(context: Context): AttentionClassification =
      selectCurrent(SystemClock.elapsedRealtime(), System.currentTimeMillis()).evidence.classification

    @Suppress("UNUSED_PARAMETER")
    fun currentEvent(
      context: Context,
      elapsedMs: Long = SystemClock.elapsedRealtime(),
      wallMs: Long = System.currentTimeMillis()
    ): Map<String, Any?> = selectCurrent(elapsedMs, wallMs).event()

    private data class CurrentSelection(
      val evidence: TimedAttentionEvidence,
      val motion: AttentionMotionSnapshot,
      val sensors: AttentionSensorStatus,
      val camera: CameraRuntimeStatus,
      val cameraClassification: AttentionClassification?,
      val usage: AttentionUsageEvidence?,
      val screenUsable: Boolean,
      val calibrating: Boolean,
      val elapsedMs: Long,
      val wallMs: Long
    ) {
      fun event(): Map<String, Any?> {
        val motionEstimate = if (screenUsable && sensors.running && !calibrating) {
          if (evidence.classification.source == "sensor_fusion") evidence
          else AttentionCurrentEvidence.select(elapsedMs, screenUsable, false, null, motion, true) { usage }
            .takeIf { it.classification.source == "sensor_fusion" }
        } else null
        val cameraFields = if (evidence.classification.source == "camera") {
          camera.toMap(elapsedMs) + mapOf("frameNumber" to camera.framesObserved)
        } else emptyMap()
        return cameraFields + evidence.toEvent(elapsedMs, wallMs) + mapOf(
          "motion" to motion.toMap(),
          "sensorStatus" to sensors.toMap(),
          "motionEstimate" to motionEstimate?.toEvent(elapsedMs, wallMs),
          "cameraReason" to cameraClassification?.takeIf { it.label == AttentionLabel.UNKNOWN }?.reason,
          "calibrationStatus" to camera.calibrationStatus
        ) + AttentionCurrentEvidence.motionEventTiming(motion, elapsedMs, wallMs)
      }
    }

    private fun selectCurrent(elapsedMs: Long, wallMs: Long): CurrentSelection {
      // Never initialize a UsageStats source, acquire its query lock, scan history, or ask a
      // system service here. Camera publication/stop/expiry paths call this inside their locks.
      val cached = sharedUsage?.cachedAttentionEvidence()?.atTime(elapsedMs)
      val sensors = AttentionSensorRuntime.status
      val rawMotion = AttentionSensorRuntime.snapshot(elapsedMs)
      val motion = if (sensors.running) rawMotion else AttentionMotionSnapshot(
        screenOn = rawMotion.screenOn, sampledAtElapsedMs = rawMotion.sampledAtElapsedMs)
      val calibration = GazeCalibrationRuntime.publication()
      val camera = CameraAttentionRuntime.status
      val screen = AttentionScreenRuntime.current(elapsedMs)
      val cameraClassification = camera.freshClassification(elapsedMs)
      val gaze = cameraClassification?.let { TimedAttentionEvidence(it,
        camera.observationElapsedMs!!, camera.validUntilElapsedMs!!) }
      var evidence = AttentionCurrentEvidence.select(elapsedMs, screen?.usable, calibration.active, gaze, motion, sensors.running) { cached }
      if (screen != null) evidence = evidence.copy(validUntilElapsedMs = minOf(evidence.validUntilElapsedMs, screen.validUntilElapsedMs))
      evidence = calibration.guard(evidence, GazeCalibrationRuntime.publication(), elapsedMs)
      return CurrentSelection(evidence, motion, sensors, camera, cameraClassification, cached,
        screen?.usable == true, calibration.active, elapsedMs, wallMs)
    }
  }
}

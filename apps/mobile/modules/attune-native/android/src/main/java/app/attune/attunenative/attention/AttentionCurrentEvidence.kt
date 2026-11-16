package app.attune.attunenative.attention

/** Reduced usage evidence only; no raw events or inputs are retained by the publication cache. */
data class AttentionUsageEvidence(
  val window: UsageAttentionWindow,
  val screenUsable: Boolean,
  val observedElapsedMs: Long,
  val validUntilElapsedMs: Long,
  val interactionTimestampMs: Long? = null,
  val interactionObservedElapsedMs: Long? = null
) {
  fun atTime(nowElapsedMs: Long): AttentionUsageEvidence? = takeIf {
    observedElapsedMs >= 0L && nowElapsedMs >= observedElapsedMs &&
      nowElapsedMs <= validUntilElapsedMs && validUntilElapsedMs - observedElapsedMs == CACHE_MS
  }

  fun interactionExpiry(): Long? = interactionObservedElapsedMs?.let { it + INTERACTION_MS }

  fun hasRecentInteraction(nowElapsedMs: Long): Boolean = atTime(nowElapsedMs) != null && screenUsable &&
    window.usageAccessGranted && window.status == "active_foreground" &&
    interactionObservedElapsedMs?.let { nowElapsedMs >= it && nowElapsedMs <= it + INTERACTION_MS } == true

  companion object {
    const val CACHE_MS = 3_000L
    const val INTERACTION_MS = 5_000L
  }
}

/** Single immutable volatile publication. Reads never acquire the source/query lock. */
internal class AttentionUsageEvidenceCache {
  @Volatile var latest: AttentionUsageEvidence? = null; private set
  private var anchoredInteractionTimestampMs: Long? = null
  private var anchoredInteractionElapsedMs: Long? = null

  fun publish(
    window: UsageAttentionWindow,
    screenUsable: Boolean,
    observedElapsedMs: Long,
    queryWallMs: Long,
    queryElapsedMs: Long,
    interactionTimestampMs: Long?
  ): AttentionUsageEvidence {
    val previous = latest
    if (previous != null && observedElapsedMs < previous.observedElapsedMs) return previous
    val age = interactionTimestampMs?.let { queryWallMs - it }
    val candidate = age?.takeIf { it in 0L..AttentionUsageEvidence.INTERACTION_MS && queryElapsedMs >= it }
      ?.let { queryElapsedMs - it }
    // Re-reading the same UsageEvent must never re-anchor its lifetime, even after a wall-clock change.
    val interactionAt = if (interactionTimestampMs != null && anchoredInteractionTimestampMs == interactionTimestampMs) {
      candidate?.let { minOf(it, anchoredInteractionElapsedMs ?: it) }
    } else candidate
    if (interactionAt != null) {
      anchoredInteractionTimestampMs = interactionTimestampMs
      anchoredInteractionElapsedMs = interactionAt
    }
    val evidence = AttentionUsageEvidence(window, screenUsable, observedElapsedMs,
      observedElapsedMs + AttentionUsageEvidence.CACHE_MS,
      interactionTimestampMs.takeIf { interactionAt != null }, interactionAt)
    latest = evidence
    return evidence
  }
}

/** Every claim carries the lifetime of its original evidence, not the event's publication time. */
internal data class TimedAttentionEvidence(
  val classification: AttentionClassification,
  val observedElapsedMs: Long,
  val validUntilElapsedMs: Long
) {
  fun atTime(nowElapsedMs: Long): TimedAttentionEvidence? = takeIf {
    observedElapsedMs >= 0L && nowElapsedMs >= observedElapsedMs &&
      validUntilElapsedMs >= observedElapsedMs && nowElapsedMs <= validUntilElapsedMs
  }

  fun toEvent(nowElapsedMs: Long, wallMs: Long): Map<String, Any?> = classification.toMap() + mapOf(
    "timestampMs" to wallMs - (nowElapsedMs - observedElapsedMs),
    "validUntilMs" to wallMs + (validUntilElapsedMs - nowElapsedMs)
  )
}

/** Pure, lazy selection: screen/calibration/known camera and physical obstruction need no usage read. */
internal object AttentionCurrentEvidence {
  fun select(
    nowElapsedMs: Long,
    screenUsable: Boolean?,
    calibrating: Boolean,
    camera: TimedAttentionEvidence?,
    motion: AttentionMotionSnapshot,
    sensorsRunning: Boolean,
    usage: () -> AttentionUsageEvidence?
  ): TimedAttentionEvidence {
    fun immediate(label: AttentionLabel, confidence: Float, source: String, reason: String) =
      TimedAttentionEvidence(AttentionClassification(label, confidence, source, reason), nowElapsedMs,
        nowElapsedMs + AttentionMotionReducer.FRESHNESS_MS)
    if (screenUsable == null) return immediate(AttentionLabel.UNKNOWN, 0f, "screen", "screen_evidence_unavailable_or_stale")
    if (!screenUsable) return immediate(AttentionLabel.NOT_IN_USE, 1f, "screen", "screen_off_or_locked")
    if (calibrating) return immediate(AttentionLabel.UNKNOWN, 0f, "calibration", "gaze_calibration_in_progress")
    val gaze = camera?.atTime(nowElapsedMs)
    if (gaze != null && gaze.classification.label != AttentionLabel.UNKNOWN) return gaze

    val sensor = motion.copy(screenOn = screenUsable).atTime(nowElapsedMs)
    val sensorExpires = motionExpiry(sensor, nowElapsedMs)
    val classifier = SensorAttentionClassifier()
    val obstruction = if (sensorsRunning) classifier.classify(sensor) else null
    if (obstruction?.label == AttentionLabel.PASSIVE) {
      val expires = if (sensor.faceDown) minOf(sensorExpires,
        sensor.postureSampledAtElapsedMs + AttentionMotionReducer.FRESHNESS_MS) else sensorExpires
      return TimedAttentionEvidence(obstruction, sensor.sampledAtElapsedMs, expires)
    }

    // Current timestamped OS state is authoritative. An older locked-screen
    // usage cache cannot restore NOT_IN_USE after unlock, even without sensors.
    val cached = usage()?.atTime(nowElapsedMs)?.takeIf { it.screenUsable }
    val recentInteraction = cached?.hasRecentInteraction(nowElapsedMs) == true
    val fallback = if (sensorsRunning) classifier.classify(sensor, recentInteraction,
      cached?.window?.usageAccessGranted == true,
      cached?.window?.takeIf { it.status == "active_foreground" }?.foregroundMs ?: 0L) else null
    if (fallback?.label == AttentionLabel.ATTENDED && cached != null) return TimedAttentionEvidence(
      fallback, maxOf(sensor.sampledAtElapsedMs, cached.interactionObservedElapsedMs!!),
      minOf(sensorExpires, cached.validUntilElapsedMs, cached.interactionExpiry()!!)
    )
    if (gaze != null) return gaze
    if (fallback != null) return if (sensor.reliable && sensor.fresh) TimedAttentionEvidence(
      fallback, sensor.sampledAtElapsedMs,
      if (cached != null) minOf(sensorExpires, cached.validUntilElapsedMs) else sensorExpires
    ) else immediate(AttentionLabel.UNKNOWN, 0f, "sensor_fusion", "motion_unavailable_or_stale")
    if (cached != null) {
      val expires = minOf(cached.validUntilElapsedMs, cached.observedElapsedMs + AttentionMotionReducer.FRESHNESS_MS)
      if (nowElapsedMs <= expires) return TimedAttentionEvidence(UsageStatsAttentionClassifier().classify(cached.window),
        cached.observedElapsedMs, expires)
    }
    return immediate(AttentionLabel.UNKNOWN, 0f, "usage_stats", "usage_evidence_unavailable_or_stale")
  }

  fun motionExpiry(motion: AttentionMotionSnapshot, nowElapsedMs: Long): Long {
    val sensor = motion.atTime(nowElapsedMs)
    if (!sensor.fresh || !sensor.reliable) return nowElapsedMs
    // Published still/moving flags can depend on older gyro evidence. Expire the
    // event at that boundary too; new acceleration cannot renew the gyro result.
    val expires = if (sensor.gyroscopeFresh) minOf(
      sensor.sampledAtElapsedMs + AttentionMotionReducer.FRESHNESS_MS,
      sensor.gyroscopeSampledAtElapsedMs + AttentionMotionReducer.FRESHNESS_MS
    ) else sensor.sampledAtElapsedMs + AttentionMotionReducer.FRESHNESS_MS
    return if (sensor.postureReliable) minOf(expires,
      sensor.postureSampledAtElapsedMs + AttentionMotionReducer.FRESHNESS_MS) else expires
  }

  fun motionEventTiming(motion: AttentionMotionSnapshot, nowElapsedMs: Long, wallMs: Long): Map<String, Long> = mapOf(
    "motionTimestampMs" to wallMs - (nowElapsedMs - motion.sampledAtElapsedMs.coerceIn(0L, nowElapsedMs)),
    "motionValidUntilMs" to wallMs + (motionExpiry(motion, nowElapsedMs) - nowElapsedMs)
  )
}

package app.attune.attunenative.attention

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AttentionCurrentEvidenceTest {
  private val window = UsageAttentionWindow(20_000L, true, "app", "active_foreground")
  private fun motion(at: Long = 1_000L, postureAt: Long? = null, faceDown: Boolean = false) = AttentionMotionSnapshot(
    sampledAtElapsedMs = at, reliable = true, fresh = true, still = true,
    postureReliable = postureAt != null, postureSampledAtElapsedMs = postureAt ?: 0L,
    faceDown = faceDown, posture = if (faceDown) AttentionDevicePosture.FACE_DOWN else AttentionDevicePosture.UNKNOWN)
  private fun gaze(label: AttentionLabel = AttentionLabel.ATTENDED, at: Long = 1_500L) = TimedAttentionEvidence(
    AttentionClassification(label, .8f, "camera", "camera_evidence"), at, at + 2_000L)
  private fun usage(at: Long = 1_000L, interactionAt: Long? = null) = AttentionUsageEvidence(
    window, true, at, at + AttentionUsageEvidence.CACHE_MS, interactionObservedElapsedMs = interactionAt)
  private fun select(now: Long = 2_000L, camera: TimedAttentionEvidence? = null,
    sensor: AttentionMotionSnapshot = motion(), running: Boolean = true,
    screen: Boolean = true, calibrating: Boolean = false, cached: AttentionUsageEvidence? = usage()): TimedAttentionEvidence =
    AttentionCurrentEvidence.select(now, screen, calibrating, camera, sensor, running) { cached }

  @Test fun screenAndCalibrationAreResolvedWithoutReadingFallback() {
    var reads = 0
    val lookup = { reads++; usage(interactionAt = 1_000L) }
    val off = AttentionCurrentEvidence.select(2_000L, false, false, gaze(), motion(faceDown = true), true, lookup)
    assertEquals(AttentionLabel.NOT_IN_USE, off.classification.label)
    val calibrating = AttentionCurrentEvidence.select(2_000L, true, true, gaze(), motion(), true, lookup)
    assertEquals(AttentionLabel.UNKNOWN, calibrating.classification.label)
    assertEquals("calibration", calibrating.classification.source)
    assertEquals(0, reads)
  }

  @Test fun knownCameraWinsOverFaceDownWithoutReadingUsage() {
    for (label in listOf(AttentionLabel.ATTENDED, AttentionLabel.PASSIVE)) {
      val camera = gaze(label)
      assertEquals(camera, AttentionCurrentEvidence.select(2_000L, true, false, camera,
        motion(postureAt = 900L, faceDown = true), true) { error("fallback must stay lazy") })
    }
  }

  @Test fun unknownCameraAllowsBoundedObstructionWithoutReadingUsage() {
    val result = AttentionCurrentEvidence.select(2_000L, true, false, gaze(AttentionLabel.UNKNOWN),
      motion(postureAt = 900L, faceDown = true), true) { error("obstruction needs no usage query") }
    assertEquals(AttentionLabel.PASSIVE, result.classification.label)
    assertEquals("sensor_fusion", result.classification.source)
    assertEquals(2_900L, result.validUntilElapsedMs)
  }

  @Test fun aRefreshQueriesOnceAndRepeatedSelectionsOnlyReadItsPublication() {
    var queries = 0
    val cache = AttentionUsageEvidenceCache()
    fun refresh() {
      queries++
      cache.publish(window, true, 1_000L, 10_000L, 1_000L, 9_500L)
    }
    refresh()
    repeat(200) { offset ->
      val selected = AttentionCurrentEvidence.select(1_500L + offset, true, false,
        gaze(AttentionLabel.UNKNOWN, 1_000L), motion(), true) { cache.latest }
      assertEquals(AttentionLabel.ATTENDED, selected.classification.label)
      assertEquals(3_000L, selected.validUntilElapsedMs)
    }
    assertEquals(1, queries)
  }

  @Test fun motionAndPostureDeadlinesUseOriginalObservationsNotPublication() {
    val sensor = motion(postureAt = 900L, faceDown = true)
    val first = select(now = 2_000L, sensor = sensor).toEvent(2_000L, 10_000L)
    val repeated = select(now = 2_500L, sensor = sensor).toEvent(2_500L, 10_500L)
    assertEquals(9_000L, first["timestampMs"])
    assertEquals(10_900L, first["validUntilMs"])
    assertEquals(first["timestampMs"], repeated["timestampMs"])
    assertEquals(first["validUntilMs"], repeated["validUntilMs"])
    assertEquals(AttentionLabel.USAGE_ONLY, select(now = 2_901L, sensor = sensor).classification.label)
  }

  @Test fun expiredPostureDoesNotDiscardFreshAccelerationOrClaimFaceDown() {
    val sensor = motion(at = 2_000L, postureAt = 500L, faceDown = true)
    val result = select(now = 2_501L, sensor = sensor)
    assertEquals(AttentionLabel.USAGE_ONLY, result.classification.label)
    val timing = AttentionCurrentEvidence.motionEventTiming(sensor.atTime(2_501L), 2_501L, 10_000L)
    assertEquals(9_499L, timing["motionTimestampMs"])
    assertEquals(11_499L, timing["motionValidUntilMs"])
  }

  @Test fun interactionExpiryCanBeEarlierThanFreshMotionAndUsageCache() {
    val sensor = motion(at = 5_800L)
    val cached = usage(at = 5_500L, interactionAt = 1_000L)
    val result = select(now = 5_999L, sensor = sensor, cached = cached)
    assertEquals(AttentionLabel.ATTENDED, result.classification.label)
    assertEquals(6_000L, result.validUntilElapsedMs)
    assertEquals(AttentionLabel.USAGE_ONLY, select(now = 6_001L, sensor = sensor, cached = cached).classification.label)
  }

  @Test fun expiredOrFutureUsageCannotSupplyCachedInteractionOrInventAttention() {
    for (cached in listOf(usage(at = 0L, interactionAt = 2_000L), usage(at = 4_000L, interactionAt = 2_000L), null)) {
      val selected = select(now = 3_001L, sensor = motion(at = 3_000L), cached = cached)
      assertEquals(AttentionLabel.UNKNOWN, selected.classification.label)
      assertFalse(selected.classification.reason.contains("recent_interaction"))
    }
  }

  @Test fun staleFutureOrStoppedMotionCannotClaimCachedInteraction() {
    for ((sensor, running) in listOf(motion(at = 0L) to true, motion(at = 4_000L) to true, motion() to false)) {
      val result = select(now = 3_000L, sensor = sensor, running = running, cached = usage(interactionAt = 2_500L))
      assertFalse(result.classification.label == AttentionLabel.ATTENDED)
    }
  }

  @Test fun expiredFutureAndMissingCameraFallBackWithoutKeepingItsLabel() {
    for (camera in listOf(gaze(at = 0L), gaze(at = 4_000L), null)) {
      val selected = select(now = 3_000L, camera = camera, sensor = motion(at = 2_900L), cached = usage(interactionAt = 2_500L))
      assertEquals(AttentionLabel.ATTENDED, selected.classification.label)
      assertEquals("sensor_fusion", selected.classification.source)
    }
  }

  @Test fun uncertainCameraKeepsItsOriginalReasonAndTimeWhenFallbackIsUnknown() {
    val camera = gaze(AttentionLabel.UNKNOWN)
    assertEquals(camera, select(camera = camera, cached = null))
    assertEquals(9_500L, select(camera = camera, cached = null).toEvent(2_000L, 10_000L)["timestampMs"])
  }

  @Test fun uprightStillOrMovingPhoneDoesNotBecomeAttention() {
    for (sensor in listOf(motion().copy(heldOrientation = true), motion().copy(moving = true, still = false), motion())) {
      val result = select(sensor = sensor)
      assertEquals(AttentionLabel.USAGE_ONLY, result.classification.label)
    }
  }

  @Test fun cameraAndMotionExposeIndependentOriginalWallClockTimesAndDeadlines() {
    val camera = select(camera = gaze(), sensor = motion(postureAt = 900L, faceDown = true))
    val event = camera.toEvent(2_000L, 10_000L) +
      AttentionCurrentEvidence.motionEventTiming(motion(postureAt = 900L), 2_000L, 10_000L)
    assertEquals(9_500L, event["timestampMs"])
    assertEquals(11_500L, event["validUntilMs"])
    assertEquals(9_000L, event["motionTimestampMs"])
    assertEquals(10_900L, event["motionValidUntilMs"])
    assertEquals("camera", select(now = 3_001L, camera = gaze(), sensor = motion()).classification.source)
    val fallback = select(now = 3_501L, camera = gaze(), sensor = motion(at = 3_400L), cached = usage(at = 3_400L))
    assertEquals("sensor_fusion", fallback.classification.source)
    assertEquals(5_400L, fallback.validUntilElapsedMs)
  }

  @Test fun unreliableMotionHasNoFutureDeadlineEvenWithFreshCamera() {
    val timing = AttentionCurrentEvidence.motionEventTiming(AttentionMotionSnapshot(), 2_000L, 10_000L)
    assertEquals(10_000L, timing["motionValidUntilMs"])
    assertEquals("camera", select(camera = gaze(), sensor = AttentionMotionSnapshot()).classification.source)
  }

  @Test fun usagePublicationExpiresFromItsQueryObservationNotRefreshTime() {
    val cache = AttentionUsageEvidenceCache()
    val result = cache.publish(window, true, 1_000L, 11_000L, 2_000L, 10_000L)
    assertEquals(4_000L, result.validUntilElapsedMs)
    assertNull(result.atTime(999L))
    assertTrue(result.atTime(4_000L) != null)
    assertNull(result.atTime(4_001L))
  }

  @Test fun rereadingSameInteractionCannotRenewItsMonotonicLifetimeAfterWallClockChanges() {
    val cache = AttentionUsageEvidenceCache()
    val first = cache.publish(window, true, 1_000L, 10_000L, 1_000L, 9_500L)
    val second = cache.publish(window, true, 2_000L, 10_000L, 2_000L, 9_500L)
    assertEquals(500L, first.interactionObservedElapsedMs)
    assertEquals(first.interactionObservedElapsedMs, second.interactionObservedElapsedMs)
    val last = cache.publish(window, true, 5_500L, 10_000L, 5_500L, 9_500L)
    assertTrue(last.hasRecentInteraction(5_500L))
    assertFalse(last.hasRecentInteraction(5_501L))
  }

  @Test fun outOfOrderPublicationCannotReplaceNewerEvidence() {
    val cache = AttentionUsageEvidenceCache()
    val first = cache.publish(window, true, 2_000L, 10_000L, 2_000L, 9_500L)
    assertEquals(first, cache.publish(window, true, 1_000L, 9_000L, 1_000L, null))
    assertEquals(first, cache.latest)
  }

  @Test fun absenceBetweenRefreshesDoesNotForgetAnOriginalInteractionAnchor() {
    val cache = AttentionUsageEvidenceCache()
    cache.publish(window, true, 1_000L, 10_000L, 1_000L, 9_500L)
    cache.publish(window, true, 6_000L, 15_000L, 6_000L, null)
    val reread = cache.publish(window, true, 7_000L, 10_000L, 7_000L, 9_500L)
    assertEquals(500L, reread.interactionObservedElapsedMs)
    assertFalse(reread.hasRecentInteraction(7_000L))
  }

  @Test fun futureInteractionAndPermissionDeniedNeverBecomeRecentInteraction() {
    val cache = AttentionUsageEvidenceCache()
    assertNull(cache.publish(window, true, 1_000L, 10_000L, 1_000L, 10_001L).interactionObservedElapsedMs)
    val denied = usage(interactionAt = 1_000L).copy(window = window.copy(usageAccessGranted = false))
    assertFalse(denied.hasRecentInteraction(2_000L))
    assertEquals(AttentionLabel.UNKNOWN, select(cached = denied).classification.label)
  }

  @Test fun olderScreenOffUsageCannotOverrideCurrentUnlockedState() {
    val off = usage(interactionAt = 1_000L).copy(screenUsable = false)
    assertEquals(AttentionLabel.UNKNOWN, select(cached = off).classification.label)
    assertEquals(AttentionLabel.NOT_IN_USE, select(screen = false, cached = off).classification.label)
    assertEquals(AttentionLabel.UNKNOWN, select(running = false, cached = null).classification.label)
    assertEquals(AttentionLabel.USAGE_ONLY, select(running = false).classification.label)
  }

  @Test fun currentStatusIsVisibleBrieflyWithoutBeingAnAttentionClaim() {
    for ((screen, checking, label) in listOf(Triple(false, false, AttentionLabel.NOT_IN_USE),
      Triple(true, true, AttentionLabel.UNKNOWN))) {
      val result = select(screen = screen, calibrating = checking)
      assertEquals(label, result.classification.label)
      assertEquals(2_000L, result.observedElapsedMs)
      assertEquals(4_000L, result.validUntilElapsedMs)
    }
  }

  @Test fun usageOnlyPublicationsRespectTheAppTwoSecondEvidenceContract() {
    val result = select(running = false)
    assertEquals(1_000L, result.observedElapsedMs)
    assertEquals(3_000L, result.validUntilElapsedMs)
    assertEquals(AttentionLabel.UNKNOWN, select(now = 3_001L, running = false).classification.label)
  }

  @Test fun olderScreenOffCacheCannotSuppressFreshUnlockedCameraOrSensorEvidence() {
    val off = usage().copy(screenUsable = false)
    assertEquals(AttentionLabel.ATTENDED, select(camera = gaze(at = 2_000L), cached = off).classification.label)
    val current = select(camera = gaze(AttentionLabel.UNKNOWN, 2_000L), sensor = motion(at = 2_000L), cached = off)
    assertFalse(current.classification.label == AttentionLabel.NOT_IN_USE)
    assertFalse(current.classification.label == AttentionLabel.ATTENDED)
  }

  @Test fun publishedMotionAndFaceDownDoNotOutliveOlderGyroscopeEvidence() {
    val sensor = motion(at = 2_000L, postureAt = 2_000L, faceDown = true).copy(
      gyroscopeFresh = true, gyroscopeSampledAtElapsedMs = 500L)
    val event = AttentionCurrentEvidence.motionEventTiming(sensor, 2_000L, 10_000L)
    assertEquals(10_500L, event["motionValidUntilMs"])
    assertEquals(2_500L, select(sensor = sensor).validUntilElapsedMs)
    val expired = select(now = 2_501L, sensor = sensor)
    assertFalse(expired.classification.label == AttentionLabel.PASSIVE)
    assertEquals("camera", select(now = 2_501L, camera = gaze(), sensor = sensor).classification.source)
  }
}

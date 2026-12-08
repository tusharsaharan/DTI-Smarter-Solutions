package app.attune.attunenative.attention

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttentionMotionClassifierTest {
  private val classifier = SensorAttentionClassifier()

  @Test
  fun pocketEstimateNeedsSustainedDarknessAndProximityEvenWithAFaceDownTilt() {
    val reducer = AttentionMotionReducer()
    reducer.ambientLightReceipt(0, 3f)
    repeat(8) { reducer.rotationVectorGravity(it * 200L, 0f, 0.85f, -9.77f) }
    assertFalse(reducer.snapshot(1_400, true).pocketLikely)

    reducer.proximityReceipt(1_400, true)
    assertFalse(reducer.snapshot(2_899, true).pocketLikely)
    val pocket = reducer.snapshot(2_900, true)
    assertTrue(pocket.pocketLikely)
    assertEquals("pocket_or_covered_estimate", classifier.classify(pocket).reason)
    assertFalse(reducer.snapshot(2_900, false).pocketLikely)

    reducer.ambientLightReceipt(3_000, 25f)
    assertFalse(reducer.snapshot(3_000, true).pocketLikely)
    reducer.ambientLightReceipt(3_050, 2f)
    reducer.proximityReceipt(3_100, false)
    reducer.rotationVectorGravity(3_200, 0f, 0.85f, -9.77f)
    assertFalse(reducer.snapshot(4_600, true).pocketLikely)
    reducer.reset()
    assertFalse(reducer.snapshot(4_600, true).pocketLikely)
  }

  @Test
  fun fusedRotationStillReportsPostureWhenRawAccelerationIsUnreliable() {
    val reducer = AttentionMotionReducer()
    repeat(6) { reducer.rotationVectorGravity(it * 200L, 0f, 1.45f, 9.70f) }
    reducer.invalidateAccelerometer()
    assertEquals(AttentionDevicePosture.FACE_UP, reducer.snapshot(1_000L, true).posture)

    reducer.rotationVectorGravity(1_200L, 0f, 7.73f, 6.04f)
    assertEquals(AttentionDevicePosture.UNKNOWN, reducer.snapshot(1_200L, true).posture)
    repeat(5) { reducer.rotationVectorGravity(1_400L + it * 200L, 0f, 7.73f, 6.04f) }
    val held = reducer.snapshot(2_200L, true)
    assertEquals(AttentionDevicePosture.TILTED, held.posture)
    assertEquals("android_game_rotation", held.gravitySource)
    assertEquals(52f, held.tiltDegrees!!, 1f)
    assertFalse(held.still)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(held).label)

    repeat(6) { reducer.rotationVectorGravity(2_400L + it * 200L, 0f, 1.47f, 9.70f) }
    assertEquals(AttentionDevicePosture.FACE_UP, reducer.snapshot(3_400L, true).posture)
    assertFalse(reducer.snapshot(5_401L, true).reliable)
    assertFalse(reducer.snapshot(3_400L, false).postureReliable)
  }

  @Test
  fun rotationOnlyDoesNotCountFaceDownAsPassive() {
    val reducer = AttentionMotionReducer()
    repeat(7) { reducer.rotationVectorGravity(it * 200L, 0f, 0f, -9.81f) }
    val snapshot = reducer.snapshot(1_200L, true)
    assertEquals(AttentionDevicePosture.FACE_DOWN, snapshot.posture)
    assertFalse(snapshot.faceDown)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(snapshot).label)
    reducer.reset()
    assertFalse(reducer.snapshot(1_200L, true).postureReliable)
  }

  @Test
  fun motionNeverProvesAttentionAndStillnessDoesNotMeanLookingAway() {
    listOf(
      AttentionMotionSnapshot(reliable = true, fresh = true, still = true),
      AttentionMotionSnapshot(reliable = true, fresh = true, moving = true, heldOrientation = true)
    ).forEach { snapshot ->
      assertEquals(AttentionLabel.USAGE_ONLY, classifier.classify(snapshot, foregroundMs = 10_000L).label)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(snapshot).label)
    }
  }

  @Test
  fun staleSensorsCannotClaimPassiveOrAttendedEvenWithInteraction() {
    val stale = AttentionMotionSnapshot(reliable = true, fresh = false, faceDown = true)
    val result = classifier.classify(stale, recentInteraction = true, foregroundMs = 10_000L)
    assertEquals(AttentionLabel.UNKNOWN, result.label)
    assertEquals(0f, result.confidence)
  }

  @Test
  fun realRecentInteractionIsOnlyALowConfidenceEstimate() {
    val result = classifier.classify(AttentionMotionSnapshot(reliable = true, fresh = true), recentInteraction = true)
    assertEquals(AttentionLabel.ATTENDED, result.label)
    assertTrue(result.confidence < 0.5f)
    assertTrue(result.reason.endsWith("estimate_not_gaze"))
  }

  @Test
  fun stableFaceDownAndCoveredScreenAreLabelledAsEstimates() {
    val reducer = AttentionMotionReducer()
    repeat(12) { index -> reducer.accelerometer(index * 200L, 0f, 0f, -9.81f) }
    val snapshot = reducer.snapshot(2_200L, true)
    assertTrue(snapshot.faceDown)
    val result = classifier.classify(snapshot)
    assertEquals(AttentionLabel.PASSIVE, result.label)
    assertEquals("face_down_estimate_not_gaze", result.reason)
    reducer.proximity(2_200L, true)
    reducer.accelerometer(3_200L, 0f, 0f, 9.81f)
    assertFalse(reducer.snapshot(3_200L, true).faceDown)
    assertTrue(reducer.snapshot(3_200L, true).proximityNear)
  }

  @Test
  fun singleFrameAndBriefPhoneFlipsCannotClaimStableFaceDown() {
    val reducer = AttentionMotionReducer()
    reducer.accelerometer(1_000L, 0f, 0f, -9.81f)
    assertFalse(reducer.snapshot(1_000L, true).reliable)
    repeat(10) { index -> reducer.accelerometer(1_200L + index * 200L, 0f, 0f, 9.81f) }
    reducer.accelerometer(3_200L, 0f, 0f, -9.81f)
    assertFalse(reducer.snapshot(3_200L, true).faceDown)
  }

  @Test
  fun primaryGapWithdrawsLabelsButKeepsProximityUntilSessionReset() {
    val reducer = AttentionMotionReducer()
    reducer.proximity(0L, true)
    repeat(12) { index -> reducer.accelerometer(index * 200L, 0f, 0f, -9.81f) }
    assertTrue(reducer.snapshot(2_200L, true).faceDown)
    assertFalse(reducer.snapshot(5_000L, true).reliable)
    reducer.accelerometer(5_000L, 0f, 0f, 9.81f)
    assertFalse(reducer.snapshot(5_000L, true).proximityNear)
    assertFalse(reducer.snapshot(5_000L, true).reliable)
    repeat(6) { reducer.accelerometer(5_200L + it * 200L, 0f, 0f, 9.81f) }
    assertTrue(reducer.snapshot(6_200L, true).reliable)
    assertTrue(reducer.snapshot(6_200L, true).proximityNear)
    reducer.reset()
    assertFalse(reducer.snapshot(6_400L, true).fresh)
    repeat(7) { reducer.accelerometer(6_400L + it * 200L, 0f, 0f, 9.81f) }
    assertFalse(reducer.snapshot(7_600L, true).proximityKnown)
  }

  @Test
  fun nonFiniteAndOutOfOrderReadingsDoNotReplaceValidObservations() {
    val reducer = AttentionMotionReducer()
    repeat(12) { index -> reducer.accelerometer(index * 200L, 0f, 0f, 9.81f) }
    reducer.accelerometer(2_400L, Float.NaN, 0f, -9.81f)
    reducer.accelerometer(2_000L, 0f, 0f, -9.81f)
    val result = reducer.snapshot(2_400L, true)
    assertEquals(2_200L, result.sampledAtElapsedMs)
    assertTrue(result.still)
    assertFalse(result.faceDown)
    assertFalse(reducer.snapshot(2_000L, true).fresh)
  }

  @Test
  fun gyroscopeCapturesRotationButNeverClaimsAttention() {
    val reducer = AttentionMotionReducer()
    repeat(12) { index -> reducer.accelerometer(index * 200L, 0f, 9.81f, 0f) }
    reducer.gyroscope(2_200L, 0f, 0.8f, 0f)
    val snapshot = reducer.snapshot(2_200L, true)
    assertTrue(snapshot.moving)
    assertTrue(snapshot.heldOrientation) // Physical upright orientation is not proof of holding/attention.
    assertEquals(AttentionDevicePosture.UPRIGHT, snapshot.posture)
    assertFalse(snapshot.still)
    assertEquals(AttentionLabel.USAGE_ONLY, classifier.classify(snapshot, foregroundMs = 5_000L).label)
  }

  @Test
  fun screenOffOverridesEverySensorAndPermissionState() {
    val result = classifier.classify(
      AttentionMotionSnapshot(screenOn = false, fresh = false),
      recentInteraction = true, usageAccessGranted = false
    )
    assertEquals(AttentionLabel.NOT_IN_USE, result.label)
    assertEquals("screen_off", result.reason)
  }

  @Test
  fun sensorOnlyMissingUsageAccessIsExplicit() {
    val result = classifier.classify(
      AttentionMotionSnapshot(reliable = true, fresh = true, still = true),
      usageAccessGranted = false, foregroundMs = 10_000L
    )
    assertEquals(AttentionLabel.UNKNOWN, result.label)
    assertEquals("motion_only_usage_access_required", result.reason)
  }

  @Test
  fun fasterThanRequestedAndroidRatesStillAccumulateARealTimeWindow() {
    listOf(200L, 100L, 20L, 5L, 1L).forEach { period ->
      val reducer = AttentionMotionReducer()
      var at = 10_000L
      while (at <= 20_000L) {
        reducer.accelerometer(at, 0f, 0f, -9.81f)
        at += period
      }
      val snapshot = reducer.snapshot(20_000L, true)
      assertTrue("period=$period", snapshot.reliable)
      assertTrue("period=$period", snapshot.faceDown)
      assertEquals(AttentionDevicePosture.FACE_DOWN, snapshot.posture)
    }
  }

  @Test
  fun burstSamplesCannotSkipStartupTimeOrSettleWithoutNewObservations() {
    val reducer = AttentionMotionReducer()
    repeat(1_001) { reducer.accelerometer(it.toLong(), 0f, 0f, -9.81f) }
    assertFalse(reducer.snapshot(1_000L, true).reliable)
    assertFalse(reducer.snapshot(1_800L, true).faceDown)
    reducer.accelerometer(1_200L, 0f, 0f, -9.81f)
    assertTrue(reducer.snapshot(1_200L, true).faceDown)
  }

  @Test
  fun faceUpFlatReadingAndStationaryUprightRemainUnknownWithoutInteraction() {
    listOf(Triple(0f, 0f, 9.81f), Triple(0f, 9.81f, 0f), Triple(9.81f, 0f, 0f), Triple(0f, 6.9367f, 6.9367f))
      .forEachIndexed { index, vector ->
        val reducer = AttentionMotionReducer()
        repeat(12) { reducer.accelerometer(1_000L + it * 200L, vector.first, vector.second, vector.third) }
        val snapshot = reducer.snapshot(3_200L, true)
        assertTrue(snapshot.postureReliable)
        assertTrue(snapshot.still)
        assertFalse(snapshot.gyroscopeFresh)
        assertFalse(snapshot.proximityKnown)
        assertEquals(listOf(AttentionDevicePosture.FACE_UP, AttentionDevicePosture.UPRIGHT,
          AttentionDevicePosture.UPRIGHT, AttentionDevicePosture.TILTED)[index], snapshot.posture)
        assertEquals(AttentionLabel.UNKNOWN, classifier.classify(snapshot).label)
        assertEquals(AttentionLabel.USAGE_ONLY, classifier.classify(snapshot, foregroundMs = 5_000L).label)
        assertEquals(AttentionLabel.ATTENDED, classifier.classify(snapshot, recentInteraction = true).label)
      }
  }

  @Test
  fun nativeGravityWinsOverAccelerometerNoiseButNotContradictoryOldPosture() {
    val reducer = AttentionMotionReducer()
    repeat(12) { index ->
      val at = index * 200L
      reducer.accelerometer(at, if (index % 2 == 0) 0.2f else -0.2f, 0f, -9.81f)
      reducer.gravity(at, 0f, 0f, -9.81f)
    }
    assertTrue(reducer.snapshot(2_200L, true).faceDown)
    assertEquals("android_gravity", reducer.snapshot(2_200L, true).gravitySource)
    // Accelerometer flips up while the Android gravity stream stops delivering.
    repeat(15) { index -> reducer.accelerometer(2_400L + index * 200L, 0f, 0f, 9.81f) }
    assertTrue(reducer.snapshot(5_200L, true).faceUp)
    assertEquals("accelerometer_low_pass", reducer.snapshot(5_200L, true).gravitySource)
  }

  @Test
  fun stillOldNativeGravityCannotDismissARecentlyLiftedScreen() {
    val reducer = AttentionMotionReducer()
    repeat(12) { index ->
      reducer.accelerometer(index * 200L, 0f, 0f, -9.81f)
      reducer.gravity(index * 200L, 0f, 0f, -9.81f)
    }
    repeat(6) { reducer.accelerometer(2_400L + it * 200L, 0f, 0f, 9.81f) }
    val snapshot = reducer.snapshot(3_400L, true)
    assertTrue(snapshot.reliable)
    assertFalse(snapshot.faceDown)
    assertFalse(snapshot.postureReliable)
  }

  @Test
  fun liftAndPlaceClearOldLabelsAndRequireFreshDwellBeforeNewFaceDown() {
    val reducer = AttentionMotionReducer()
    fun observe(at: Long, z: Float) {
      reducer.accelerometer(at, 0f, 0f, z)
      reducer.gravity(at, 0f, 0f, z)
    }
    repeat(12) { observe(it * 200L, -9.81f) }
    assertTrue(reducer.snapshot(2_200L, true).faceDown)
    observe(2_400L, 9.81f)
    assertFalse(reducer.snapshot(2_400L, true).faceDown)
    assertEquals(AttentionDevicePosture.UNKNOWN, reducer.snapshot(2_400L, true).posture)
    repeat(4) { observe(2_600L + it * 200L, 9.81f) }
    assertTrue(reducer.snapshot(3_200L, true).faceUp)
    observe(3_400L, -9.81f)
    repeat(5) { observe(3_600L + it * 200L, -9.81f) }
    assertFalse(reducer.snapshot(4_400L, true).faceDown)
    observe(4_600L, -9.81f)
    assertTrue(reducer.snapshot(4_600L, true).faceDown)
  }

  @Test
  fun freeFallAndStrongAccelerationAreNotUsablePosture() {
    listOf(0f, 20f).forEach { z ->
      val reducer = AttentionMotionReducer()
      repeat(12) { reducer.accelerometer(it * 200L, 0f, 0f, z) }
      val snapshot = reducer.snapshot(2_200L, true)
      assertTrue(snapshot.reliable) // Real motion samples, but not a valid gravity estimate.
      assertFalse(snapshot.postureReliable)
      assertEquals(AttentionDevicePosture.UNKNOWN, snapshot.posture)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(snapshot).label)
    }
  }

  @Test
  fun briefHighRateMovementInsideATimeBucketIsNotLostByDownsampling() {
    val reducer = AttentionMotionReducer()
    repeat(601) { index ->
      reducer.accelerometer(index * 5L, if (index % 10 == 0) 4f else 0f, 0f, 9.81f)
    }
    val snapshot = reducer.snapshot(3_000L, true)
    assertTrue(snapshot.reliable)
    assertTrue(snapshot.moving)
    assertFalse(snapshot.still)
  }

  @Test
  fun missingOrUnreliableOptionalSensorsCannotPermanentlyRestartWarmup() {
    val reducer = AttentionMotionReducer()
    repeat(12) {
      reducer.accelerometer(it * 200L, 0f, 9.81f, 0f)
      reducer.invalidateGravity()
      reducer.invalidateGyroscope()
      reducer.invalidateProximity()
    }
    val snapshot = reducer.snapshot(2_200L, true)
    assertTrue(snapshot.reliable)
    assertFalse(snapshot.gyroscopeFresh)
    assertFalse(snapshot.proximityKnown)
    repeat(6) { reducer.accelerometer(2_400L + it * 200L, 0f, 9.81f, 0f) }
    assertEquals(AttentionDevicePosture.UPRIGHT, reducer.snapshot(3_400L, true).posture)
  }

  @Test
  fun optionalOutOfOrderAndDuplicateEventsCannotRewriteCurrentEvidence() {
    val reducer = AttentionMotionReducer()
    repeat(12) { reducer.accelerometer(it * 200L, 0f, 0f, 9.81f) }
    reducer.proximity(1_000L, false)
    reducer.proximity(1_000L, true)
    reducer.proximity(900L, true)
    reducer.gyroscope(2_200L, 0f, 0f, 0f)
    reducer.gyroscope(2_200L, 8f, 0f, 0f)
    reducer.gyroscope(2_000L, 8f, 0f, 0f)
    reducer.gravity(2_200L, 0f, 0f, 9.81f)
    reducer.gravity(2_200L, 0f, 0f, -9.81f)
    assertFalse(reducer.snapshot(2_200L, true).proximityNear)
    assertFalse(reducer.snapshot(2_200L, true).moving)
    repeat(5) {
      reducer.accelerometer(2_400L + it * 200L, 0f, 0f, 9.81f)
      reducer.gravity(2_400L + it * 200L, 0f, 0f, 9.81f)
    }
    assertTrue(reducer.snapshot(3_200L, true).faceUp)
  }

  @Test
  fun unchangedOnChangeProximityIsSessionEvidenceNotAHeartbeatSensor() {
    val reducer = AttentionMotionReducer()
    reducer.proximity(0L, true)
    repeat(61) { reducer.accelerometer(it * 200L, 0f, 9.81f, 0f) }
    assertTrue(reducer.snapshot(12_000L, true).proximityNear)
    assertTrue(reducer.snapshot(12_000L, true).proximityKnown)
    reducer.reset()
    repeat(12) { reducer.accelerometer(12_200L + it * 200L, 0f, 9.81f, 0f) }
    assertFalse(reducer.snapshot(14_400L, true).proximityKnown)
  }

  @Test
  fun cachedRuntimeExpiryClearsAllPhysicalLabelsEvenForConsumersOutsideClassifier() {
    val reducer = AttentionMotionReducer()
    reducer.proximity(0L, true)
    repeat(12) { reducer.accelerometer(it * 200L, 0f, 0f, -9.81f) }
    val cached = reducer.snapshot(2_200L, true)
    assertTrue(cached.faceDown)
    listOf(1_000L, 4_201L).forEach { now ->
      val expired = cached.atTime(now)
      assertFalse(expired.reliable)
      assertFalse(expired.fresh)
      assertFalse(expired.faceDown)
      assertFalse(expired.proximityNear)
      assertFalse(expired.postureReliable)
      assertEquals("unknown", expired.toMap()["posture"])
    }
  }

  @Test
  fun slowHalCanReportPostureWithoutPretendingOneRecentSampleProvesStillness() {
    val reducer = AttentionMotionReducer()
    repeat(6) { reducer.accelerometer(it * 1_000L, 0f, 9.81f, 0f) }
    val snapshot = reducer.snapshot(5_000L, true)
    assertTrue(snapshot.reliable)
    assertTrue(snapshot.postureReliable)
    assertEquals(AttentionDevicePosture.UPRIGHT, snapshot.posture)
    assertFalse(snapshot.still)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(snapshot).label)
  }

  @Test
  fun oldGyroscopeRotationExpiresWhileFreshAccelerometerPostureRemainsAvailable() {
    val reducer = AttentionMotionReducer()
    reducer.gyroscope(0L, 0f, 0.8f, 0f)
    repeat(17) { reducer.accelerometer(it * 200L, 0f, 9.81f, 0f) }
    val snapshot = reducer.snapshot(3_200L, true)
    assertTrue(snapshot.reliable)
    assertTrue(snapshot.still)
    assertFalse(snapshot.moving)
    assertFalse(snapshot.gyroscopeFresh)
    assertEquals(AttentionDevicePosture.UPRIGHT, snapshot.posture)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(snapshot).label)
  }

  @Test
  fun flipUpAndReturnDownCannotInheritAnOldNativeGravityFaceDownDwell() {
    listOf(false, true).forEach { refreshWhileFlipping ->
      val reducer = AttentionMotionReducer()
      repeat(12) { index ->
        reducer.accelerometer(index * 200L, 0f, 0f, -9.81f)
        reducer.gravity(index * 200L, 0f, 0f, -9.81f)
      }
      assertTrue(reducer.snapshot(2_200L, true).faceDown)
      repeat(3) { index ->
        val at = 2_400L + index * 200L
        reducer.accelerometer(at, 0f, 0f, 9.81f)
        if (refreshWhileFlipping) assertFalse(reducer.snapshot(at, true).faceDown)
      }
      repeat(5) { index ->
        val at = 3_000L + index * 200L
        reducer.accelerometer(at, 0f, 0f, -9.81f)
        assertFalse("Old gravity must not revive at $at", reducer.snapshot(at, true).faceDown)
      }
      // The native gravity sensor resumes: a complete new dwell is required from this real sample.
      reducer.gravity(3_800L, 0f, 0f, -9.81f)
      repeat(5) { index ->
        val at = 4_000L + index * 200L
        reducer.accelerometer(at, 0f, 0f, -9.81f)
        reducer.gravity(at, 0f, 0f, -9.81f)
        assertFalse(reducer.snapshot(at, true).faceDown)
      }
      reducer.accelerometer(5_000L, 0f, 0f, -9.81f)
      reducer.gravity(5_000L, 0f, 0f, -9.81f)
      assertTrue(reducer.snapshot(5_000L, true).faceDown)
    }
  }

  @Test
  fun primaryAccuracyRecoveryPreservesBothNearAndFarOnChangeStateWithoutNewEvent() {
    listOf(false, true).forEach { near ->
      val reducer = AttentionMotionReducer()
      reducer.proximity(0L, near)
      repeat(12) { reducer.accelerometer(it * 200L, 0f, 0f, 9.81f) }
      assertTrue(reducer.snapshot(2_200L, true).proximityKnown)
      reducer.resetMotion() // Same path as an unreliable accelerometer event.
      val withdrawn = reducer.snapshot(2_400L, true)
      assertFalse(withdrawn.proximityKnown)
      assertFalse(withdrawn.proximityNear)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(withdrawn).label)
      repeat(7) { reducer.accelerometer(2_400L + it * 200L, 0f, 0f, 9.81f) }
      val recovered = reducer.snapshot(3_600L, true)
      assertTrue(recovered.reliable)
      assertTrue(recovered.proximityKnown)
      assertEquals(near, recovered.proximityNear)
      assertEquals(if (near) AttentionLabel.PASSIVE else AttentionLabel.UNKNOWN, classifier.classify(recovered).label)
    }
  }

  @Test
  fun primaryGapPreservesAnUnchangedFarValueAsKnownRatherThanInventingNear() {
    val reducer = AttentionMotionReducer()
    reducer.proximity(0L, false)
    repeat(12) { reducer.accelerometer(it * 200L, 0f, 0f, 9.81f) }
    repeat(7) { reducer.accelerometer(5_000L + it * 200L, 0f, 0f, 9.81f) }
    val recovered = reducer.snapshot(6_200L, true)
    assertTrue(recovered.proximityKnown)
    assertFalse(recovered.proximityNear)
    reducer.reset()
    repeat(7) { reducer.accelerometer(6_400L + it * 200L, 0f, 0f, 9.81f) }
    assertFalse(reducer.snapshot(7_600L, true).proximityKnown)
  }

  @Test
  fun cachedGyroscopeMotionExpiresIndependentlyOfFreshAccelerationAndPosture() {
    val reducer = AttentionMotionReducer()
    repeat(16) { reducer.accelerometer(it * 200L, 0f, 9.81f, 0f) }
    reducer.gyroscope(1_200L, 0f, 0.8f, 0f)
    val cached = reducer.snapshot(3_000L, true)
    assertTrue(cached.gyroscopeFresh)
    assertTrue(cached.moving)
    assertFalse(cached.still)
    assertEquals(1_200L, cached.toMap()["gyroscopeSampledAtElapsedMs"])
    assertTrue(cached.atTime(3_200L).gyroscopeFresh)
    val expired = cached.atTime(3_201L)
    assertTrue(expired.reliable)
    assertTrue(expired.fresh)
    assertTrue(expired.postureReliable)
    assertFalse(expired.gyroscopeFresh)
    assertFalse(expired.moving)
    assertFalse(expired.still) // Expiry is not evidence that rotation stopped.
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(expired).label)
  }

  @Test
  fun cachedCalmGyroscopeCannotKeepStillnessOrFaceDownAfterItsOwnExpiry() {
    val reducer = AttentionMotionReducer()
    repeat(10) { reducer.accelerometer(it * 200L, 0f, 0f, -9.81f) }
    reducer.gyroscope(0L, 0f, 0f, 0f)
    val cached = reducer.snapshot(1_800L, true)
    assertTrue(cached.faceDown)
    assertTrue(cached.still)
    val expired = cached.atTime(2_001L)
    assertTrue(expired.postureReliable)
    assertFalse(expired.gyroscopeFresh)
    assertFalse(expired.still)
    assertFalse(expired.faceDown)
    assertFalse(expired.atTime(2_200L).still)
    assertFalse(expired.atTime(2_200L).faceDown)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(expired).label)
  }

  @Test
  fun gyroExpiryDoesNotDiscardMotionObservedByFreshAccelerometer() {
    val reducer = AttentionMotionReducer()
    repeat(16) { reducer.accelerometer(it * 200L, if (it % 2 == 0) 2f else -2f, 9.81f, 0f) }
    reducer.gyroscope(1_200L, 0f, 0.8f, 0f)
    val expired = reducer.snapshot(3_000L, true).atTime(3_201L)
    assertFalse(expired.gyroscopeFresh)
    assertTrue(expired.moving)
    assertFalse(expired.still)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(expired).label)
  }
}

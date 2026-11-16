package app.attune.attunenative.attention

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure production registration/event policies; actual SensorManager behavior still needs a phone. */
class AndroidAttentionSensorSourceTest {
  @Test
  fun rejectedRegistrationRetriesWithoutAScreenBroadcastAndBacksOff() {
    val gate = AttentionSensorRegistrationGate()
    assertTrue(gate.shouldAttempt(1_000L, true, false))
    gate.attempted(1_000L, false)
    assertFalse(gate.shouldAttempt(5_999L, true, false))
    assertTrue(gate.shouldAttempt(6_000L, true, false))
    gate.attempted(6_000L, false)
    assertFalse(gate.shouldAttempt(15_999L, true, false))
    assertTrue(gate.shouldAttempt(16_000L, true, false))
    gate.attempted(16_000L, true)
    gate.observed(17_000L)
    assertFalse(gate.shouldAttempt(21_999L, true, true))
    assertTrue(gate.shouldAttempt(22_000L, true, true))
  }

  @Test
  fun registrationGetsStartupGraceButAStalledHalIsResubscribed() {
    val gate = AttentionSensorRegistrationGate()
    gate.attempted(100_000L, true)
    assertFalse(gate.shouldAttempt(104_999L, true, true))
    assertTrue(gate.shouldAttempt(105_000L, true, true))
    gate.attempted(105_000L, true)
    assertFalse(gate.shouldAttempt(106_000L, true, true))
  }

  @Test
  fun fastContinuousSamplesDoNotTriggerRegistrationWatchdog() {
    val gate = AttentionSensorRegistrationGate()
    gate.attempted(0L, true)
    repeat(10_001) { index ->
      gate.observed(index.toLong())
      assertFalse(gate.shouldAttempt(index.toLong(), true, true))
    }
  }

  @Test
  fun screenOffDoesNotRetryAndUnlockCanRegisterImmediatelyAfterReset() {
    val gate = AttentionSensorRegistrationGate()
    gate.attempted(1_000L, false)
    assertFalse(gate.shouldAttempt(100_000L, false, false))
    gate.reset()
    assertTrue(gate.shouldAttempt(1_100L, true, false))
  }

  @Test
  fun staleAndBackwardClockObservationsCannotDelayOrAccelerateRecovery() {
    val gate = AttentionSensorRegistrationGate()
    gate.attempted(10_000L, true)
    gate.observed(12_000L)
    gate.observed(11_000L)
    gate.observed(9_000L)
    assertFalse(gate.shouldAttempt(9_999L, true, true))
    assertFalse(gate.shouldAttempt(16_999L, true, true))
    assertTrue(gate.shouldAttempt(17_000L, true, true))
  }

  @Test
  fun eventGateRejectsStaleFuturePreRegistrationDuplicateAndOutOfOrderEvents() {
    val gate = AttentionSensorEventGate()
    gate.reset(10_000L)
    assertFalse(gate.accept(1, 9_999L, 10_000L))
    assertFalse(gate.accept(1, 10_000L, 12_001L))
    assertFalse(gate.accept(1, 12_001L, 12_000L))
    assertTrue(gate.accept(1, 12_000L, 12_000L))
    assertFalse(gate.accept(1, 12_000L, 12_100L))
    assertFalse(gate.accept(1, 11_999L, 12_100L))
    // Sensor streams have independent monotonic timestamps, not a single global event sequence.
    assertTrue(gate.accept(4, 11_999L, 12_100L))
    gate.reset()
    assertFalse(gate.accept(1, 12_101L, 12_101L))
    gate.reset(13_000L)
    assertFalse(gate.accept(4, 12_900L, 13_000L))
    assertTrue(gate.accept(1, 13_000L, 13_000L))
  }

  @Test
  fun hardwareAvailabilityIsNotReportedAsSuccessfulRegistration() {
    val status = AttentionSensorStatus(accelerometerAvailable = true, gravityAvailable = true)
    assertEquals(true, status.toMap()["accelerometerAvailable"])
    assertEquals(false, status.toMap()["accelerometerRegistered"])
    assertEquals(true, status.toMap()["gravityAvailable"])
    assertEquals(false, status.toMap()["gravityRegistered"])
    assertEquals(false, status.toMap()["running"])
  }

  @Test
  fun runtimeReadoutExpiresCachedPostureWithoutANewCallback() {
    val previous = AttentionSensorRuntime.latest
    try {
      AttentionSensorRuntime.latest = AttentionMotionSnapshot(
        sampledAtElapsedMs = 1_000L, reliable = true, fresh = true, faceDown = true, still = true,
        posture = AttentionDevicePosture.FACE_DOWN, postureReliable = true, postureSampledAtElapsedMs = 1_000L
      )
      assertTrue(AttentionSensorRuntime.snapshot(3_000L).faceDown)
      val expired = AttentionSensorRuntime.snapshot(3_001L)
      assertFalse(expired.faceDown)
      assertFalse(expired.postureReliable)
      assertEquals("unknown", expired.toMap()["posture"])
    } finally {
      AttentionSensorRuntime.latest = previous
    }
  }

  @Test
  fun failedOptionalRegistrationRetriesWithoutRestartingPrimaryWarmup() {
    val gate = AttentionSensorRegistrationGate()
    gate.attempted(10_000L, true)
    assertFalse(gate.shouldRetryOptional(39_999L, true))
    assertTrue(gate.shouldRetryOptional(40_000L, true))
    assertFalse(gate.shouldRetryOptional(40_000L, false)) // No absent hardware to repeatedly retry.
    gate.optionalAttempted(40_000L)
    gate.observed(40_000L)
    assertFalse(gate.shouldAttempt(40_000L, true, true))
    assertFalse(gate.shouldRetryOptional(40_001L, true))
    assertTrue(gate.shouldRetryOptional(70_000L, true))
    gate.reset()
    assertFalse(gate.shouldRetryOptional(100_000L, true))
  }

  @Test
  fun firstCachedNearOrFarMayPredateRegistrationButDwellStartsAtReceipt() {
    listOf(false, true).forEach { near ->
      val gate = AttentionSensorEventGate()
      val reducer = AttentionMotionReducer()
      gate.reset(10_000L)
      repeat(12) { reducer.accelerometer(10_000L + it * 200L, 0f, 9.81f, 0f) }
      val receipt = gate.acceptOnChange(8, 1_000L, 12_210L)
      assertEquals(12_210L, receipt)
      reducer.proximityReceipt(receipt!!, near)
      assertTrue(reducer.snapshot(12_210L, true).proximityKnown)
      assertFalse(reducer.snapshot(12_210L, true).proximityNear)
      repeat(5) { reducer.accelerometer(12_400L + it * 200L, 0f, 9.81f, 0f) }
      assertFalse(reducer.snapshot(13_209L, true).proximityNear)
      assertEquals(near, reducer.snapshot(13_210L, true).proximityNear)
      gate.reset()
      reducer.reset()
      assertEquals(null, gate.acceptOnChange(8, 13_211L, 13_211L))
      assertFalse(reducer.snapshot(13_211L, true).proximityKnown)
    }
  }

  @Test
  fun queuedOldOnChangeValuesCannotOverwriteNewerNearOrFarEvidence() {
    val gate = AttentionSensorEventGate()
    val reducer = AttentionMotionReducer()
    gate.reset(10_000L)
    val initial = gate.acceptOnChange(8, 9_000L, 10_000L)!!
    reducer.proximityReceipt(initial, true)
    val far = gate.acceptOnChange(8, 10_400L, 10_500L)!!
    reducer.proximityReceipt(far, false)
    assertEquals(null, gate.acceptOnChange(8, 10_300L, 10_600L))
    assertEquals(null, gate.acceptOnChange(8, 10_400L, 10_600L))
    assertEquals(null, gate.acceptOnChange(8, 9_500L, 10_600L))
    assertEquals(null, gate.acceptOnChange(8, 10_600L, 12_601L))
    assertEquals(null, gate.acceptOnChange(8, 13_001L, 13_000L))
    repeat(7) { reducer.accelerometer(10_600L + it * 200L, 0f, 9.81f, 0f) }
    assertTrue(reducer.snapshot(11_800L, true).proximityKnown)
    assertFalse(reducer.snapshot(11_800L, true).proximityNear)
    val near = gate.acceptOnChange(8, 13_000L, 13_010L)!!
    reducer.proximityReceipt(near, true)
    assertEquals(null, gate.acceptOnChange(8, 12_900L, 13_020L))
    repeat(7) { reducer.accelerometer(13_010L + it * 200L, 0f, 9.81f, 0f) }
    assertTrue(reducer.snapshot(14_210L, true).proximityNear)
  }

  @Test
  fun onChangeInitialExceptionDoesNotWeakenContinuousEventFreshnessOrOrdering() {
    val gate = AttentionSensorEventGate()
    gate.reset(10_000L)
    assertEquals(null, gate.acceptOnChange(8, -1L, 10_000L))
    assertEquals(null, gate.acceptOnChange(8, 10_001L, 10_000L))
    assertEquals(10_000L, gate.acceptOnChange(8, 0L, 10_000L))
    assertFalse(gate.accept(1, 9_999L, 10_000L))
    assertFalse(gate.accept(1, 10_000L, 12_001L))
    assertFalse(gate.accept(1, 12_002L, 12_001L))
    assertTrue(gate.accept(1, 12_001L, 12_001L))
    assertFalse(gate.accept(1, 12_000L, 12_002L))
    assertEquals(null, gate.acceptOnChange(8, 9_999L, 12_002L)) // Initial exception is consumed.
  }

  @Test
  fun twoDistinctOnChangeTransitionsAtOneReceiptMillisecondStillApplyInOrder() {
    val gate = AttentionSensorEventGate()
    val reducer = AttentionMotionReducer()
    gate.reset(10_000L)
    reducer.proximityReceipt(gate.acceptOnChange(8, 10_000L, 10_010L)!!, true)
    reducer.proximityReceipt(gate.acceptOnChange(8, 10_001L, 10_010L)!!, false)
    assertEquals(null, gate.acceptOnChange(8, 10_000L, 10_011L))
    repeat(7) { reducer.accelerometer(10_010L + it * 200L, 0f, 9.81f, 0f) }
    val snapshot = reducer.snapshot(11_210L, true)
    assertTrue(snapshot.proximityKnown)
    assertFalse(snapshot.proximityNear)
  }
}

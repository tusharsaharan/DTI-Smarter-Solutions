package app.attune.attunenative.attention

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttentionDevicePostureTest {
  private fun observe(estimator: AttentionDevicePostureEstimator, at: Long, degrees: Double) {
    val radians = Math.toRadians(degrees)
    estimator.observe(at, 0f, (9.81 * sin(radians)).toFloat(), (9.81 * cos(radians)).toFloat(), "android_gravity")
  }

  @Test
  fun flatAngleHysteresisAvoidsBoundaryFlickerButClearsBeyondExit() {
    val estimator = AttentionDevicePostureEstimator()
    repeat(7) { observe(estimator, it * 200L, 180.0) }
    assertEquals(AttentionDevicePosture.FACE_DOWN, estimator.snapshot(1_200L).posture)
    listOf(154.0, 150.0, 146.0, 153.0).forEachIndexed { index, degrees ->
      val at = 1_400L + index * 200L
      observe(estimator, at, degrees)
      assertEquals(AttentionDevicePosture.FACE_DOWN, estimator.snapshot(at).posture)
    }
    observe(estimator, 2_200L, 140.0)
    assertFalse(estimator.snapshot(2_200L).reliable)
    repeat(4) { observe(estimator, 2_400L + it * 200L, 140.0) }
    assertEquals(AttentionDevicePosture.TILTED, estimator.snapshot(3_000L).posture)
  }

  @Test
  fun briefPlaceAndLiftDoesNotReachFaceDownDwell() {
    val estimator = AttentionDevicePostureEstimator()
    repeat(5) { observe(estimator, it * 200L, 90.0) }
    assertEquals(AttentionDevicePosture.UPRIGHT, estimator.snapshot(800L).posture)
    observe(estimator, 1_000L, 180.0)
    observe(estimator, 1_800L, 180.0)
    assertEquals(AttentionDevicePosture.UNKNOWN, estimator.snapshot(1_800L).posture)
    observe(estimator, 2_000L, 90.0)
    observe(estimator, 2_800L, 90.0)
    assertEquals(AttentionDevicePosture.UPRIGHT, estimator.snapshot(2_800L).posture)
  }

  @Test
  fun stationaryUprightHysteresisWorksInBothTiltDirections() {
    val estimator = AttentionDevicePostureEstimator()
    repeat(5) { observe(estimator, it * 200L, 90.0) }
    observe(estimator, 1_000L, 65.0)
    observe(estimator, 1_200L, 115.0)
    assertEquals(AttentionDevicePosture.UPRIGHT, estimator.snapshot(1_200L).posture)
    observe(estimator, 1_400L, 60.0)
    assertEquals(AttentionDevicePosture.UNKNOWN, estimator.snapshot(1_400L).posture)
  }

  @Test
  fun staleFutureAndOutOfOrderReadsDoNotPromoteAWaitingPosture() {
    val estimator = AttentionDevicePostureEstimator()
    observe(estimator, 1_000L, 180.0)
    assertFalse(estimator.snapshot(1_800L).reliable)
    observe(estimator, 900L, 0.0)
    observe(estimator, 1_000L, 0.0)
    observe(estimator, 2_200L, 180.0)
    assertTrue(estimator.snapshot(2_200L).reliable)
    assertFalse(estimator.snapshot(2_100L).reliable)
    assertFalse(estimator.snapshot(4_201L).reliable)
    observe(estimator, 4_400L, 180.0)
    assertFalse(estimator.snapshot(4_400L).reliable)
  }

  @Test
  fun sourceSwitchAndInvalidGravityRestartDwellRatherThanInheritOldLabel() {
    val estimator = AttentionDevicePostureEstimator()
    repeat(7) { observe(estimator, it * 200L, 180.0) }
    estimator.observe(1_400L, 0f, 0f, -9.81f, "accelerometer_low_pass")
    assertFalse(estimator.snapshot(1_400L).reliable)
    estimator.observe(2_600L, 0f, 0f, -9.81f, "accelerometer_low_pass")
    assertTrue(estimator.snapshot(2_600L).reliable)
    estimator.observe(2_800L, 0f, 0f, 0f, "accelerometer_low_pass")
    assertFalse(estimator.snapshot(2_800L).reliable)
    assertEquals(null, estimator.snapshot(2_800L).tiltDegrees)
  }

  @Test
  fun contradictionInvalidatesDwellAndBlocksBackdatedGravityRecovery() {
    val estimator = AttentionDevicePostureEstimator()
    repeat(7) { observe(estimator, it * 200L, 180.0) }
    estimator.invalidate(1_600L)
    assertFalse(estimator.snapshot(1_600L).reliable)
    observe(estimator, 1_400L, 180.0)
    assertFalse(estimator.snapshot(1_600L).reliable)
    // A real new sample at the contradiction boundary may begin, but never complete, new dwell.
    observe(estimator, 1_600L, 180.0)
    assertFalse(estimator.snapshot(1_600L).reliable)
    observe(estimator, 2_600L, 180.0)
    assertFalse(estimator.snapshot(2_600L).reliable)
    observe(estimator, 2_800L, 180.0)
    assertTrue(estimator.snapshot(2_800L).reliable)
  }
}

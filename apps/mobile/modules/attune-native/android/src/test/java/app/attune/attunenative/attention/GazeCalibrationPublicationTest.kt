package app.attune.attunenative.attention

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GazeCalibrationPublicationTest {
  private val attended = TimedAttentionEvidence(
    AttentionClassification(AttentionLabel.ATTENDED, .45f, "sensor_fusion", "recent_interaction_estimate_not_gaze"), 1_000L, 3_000L)

  @Test fun beginBetweenSelectionReadsCannotEmitOrAccountAttention() {
    val before = GazeCalibrationPublication(7L, false)
    val after = before.changed(true)
    assertTrue(after.active)
    assertEquals(8L, after.revision)
    assertEquals(AttentionLabel.UNKNOWN, before.guard(attended, after, 2_000L).classification.label)
    assertEquals("calibration", before.guard(attended, after, 2_000L).classification.source)
  }

  @Test fun beginAndCancelDuringSelectionStillInvalidateTheOldDecision() {
    val before = GazeCalibrationPublication(7L, false)
    val after = before.changed(true).changed(false)
    assertFalse(after.active)
    assertEquals(AttentionLabel.UNKNOWN, before.guard(attended, after, 2_000L).classification.label)
  }

  @Test fun unchangedInactivePublicationPreservesOriginalEvidenceTiming() {
    val publication = GazeCalibrationPublication(7L, false)
    assertEquals(attended, publication.guard(attended, publication, 2_000L))
  }

  @Test fun activeAndProfileRevisionChangesWithdrawCameraAndSensorClaims() {
    val active = GazeCalibrationPublication(7L, true)
    assertEquals(AttentionLabel.UNKNOWN, active.guard(attended, active, 2_000L).classification.label)
    val inactive = active.changed(false)
    assertEquals(AttentionLabel.UNKNOWN, inactive.guard(attended, inactive.changed(false), 2_000L).classification.label)
  }
}

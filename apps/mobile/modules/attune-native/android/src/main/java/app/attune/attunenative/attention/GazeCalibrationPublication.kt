package app.attune.attunenative.attention

/** One atomic publication binds calibration activity to its classifier revision. */
internal data class GazeCalibrationPublication(val revision: Long = 0L, val active: Boolean = false) {
  fun changed(active: Boolean) = GazeCalibrationPublication(revision + 1L, active)

  fun guard(evidence: TimedAttentionEvidence, current: GazeCalibrationPublication, nowElapsedMs: Long): TimedAttentionEvidence {
    if (!active && !current.active && this == current) return evidence
    return TimedAttentionEvidence(AttentionClassification(AttentionLabel.UNKNOWN, 0f, "calibration",
      if (active || current.active) "gaze_calibration_in_progress" else "gaze_calibration_changed"),
      nowElapsedMs, nowElapsedMs + AttentionMotionReducer.FRESHNESS_MS)
  }
}

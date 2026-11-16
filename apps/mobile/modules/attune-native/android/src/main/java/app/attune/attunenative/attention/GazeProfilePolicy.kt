package app.attune.attunenative.attention

/** A profile belongs to one camera geometry. A mismatch must not disable fresh gaze. */
data class GazeProfilePolicy(val profile: PersonalGazeProfile?, val status: String) {
  fun classifier(): GazeClassifier = profile?.let { GazeClassifier(it::classify) } ?: GazeClassifier()

  companion object {
    fun select(saved: PersonalGazeProfile?, cameraKey: String, nowMs: Long): GazeProfilePolicy = when {
      saved == null || !saved.valid(nowMs) -> GazeProfilePolicy(null, "uncalibrated")
      saved.cameraKey != cameraKey -> GazeProfilePolicy(null, "uncalibrated_camera_position")
      else -> GazeProfilePolicy(saved, "personal_checked")
    }
  }
}

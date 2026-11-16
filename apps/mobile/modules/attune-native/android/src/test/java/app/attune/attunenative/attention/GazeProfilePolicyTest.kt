package app.attune.attunenative.attention

import org.junit.Assert.*
import org.junit.Test

class GazeProfilePolicyTest {
  private fun stable(policy: GazeProfilePolicy, frame: GazeFrame): AttentionClassification {
    val classifier = policy.classifier()
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(frame, 0).label)
    return classifier.classify(frame, 500)
  }

  @Test fun cameraRotationFallsBackWithoutReusingOrDeletingTheOtherPositionsProfile() {
    val saved = PersonalGazeProfile.fit(screenTargets(), "front:270:portrait", 1000)!!
    val rotated = GazeProfilePolicy.select(saved, "front:270:landscape", 1000)
    assertNull(rotated.profile)
    assertEquals("uncalibrated_camera_position", rotated.status)
    val neutral = readingFrame().copy(left = EyeGaze(0f, .025f, .25f), right = EyeGaze(0f, .025f, .25f),
      pitch = .45f, leftDirection = EyeDirection(0f, .1f), rightDirection = EyeDirection(0f, .1f),
      lookHorizontal = 0f, lookVertical = .1f)
    assertEquals(AttentionLabel.ATTENDED, stable(rotated, neutral).label)
    assertEquals(AttentionLabel.UNKNOWN, stable(rotated, neutral.copy(blinkRight = .9f)).label)
    val original = GazeProfilePolicy.select(saved, saved.cameraKey, 1000)
    assertSame(saved, original.profile)
    assertEquals("personal_checked", original.status)
    assertEquals("calibrated_eyes_toward_screen", stable(original, readingFrame()).reason)
  }

  @Test fun expiredAndInvalidProfilesCannotControlTheFallbackClassifier() {
    val saved = PersonalGazeProfile.fit(screenTargets(), "front", 1000)!!
    for (policy in listOf(
      GazeProfilePolicy.select(saved, saved.cameraKey, 1001 + PersonalGazeProfile.MAX_AGE_MS),
      GazeProfilePolicy.select(saved.copy(radii = emptyList()), saved.cameraKey, 1000),
      GazeProfilePolicy.select(null, saved.cameraKey, 1000)
    )) {
      assertNull(policy.profile)
      assertEquals("uncalibrated", policy.status)
      assertEquals(AttentionLabel.UNKNOWN, stable(policy, readingFrame().copy(faceCount = 0)).label)
    }
  }
}

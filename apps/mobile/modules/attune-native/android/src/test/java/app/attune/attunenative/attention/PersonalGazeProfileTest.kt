package app.attune.attunenative.attention

import org.junit.Assert.*
import org.junit.Test

internal fun readingFrame(dx: Float = 0f, dy: Float = 0f): GazeFrame = GazeFrame(
  1, EyeGaze(-.08f + dx, .12f + dy, .25f), EyeGaze(.08f + dx, .10f + dy, .25f),
  yaw = 0f, pitch = .25f, blinkLeft = .1f, blinkRight = .1f,
  lookHorizontal = dx, lookVertical = .65f + dy,
  leftDirection = EyeDirection(-.03f + dx, .65f + dy), rightDirection = EyeDirection(.03f + dx, .65f + dy),
  faceSpan = .35f, faceCenterX = .5f, faceCenterY = .4f, roll = 0f
)

internal fun screenTargets(): List<List<GazeFrame>> = listOf(0f to 0f, -.06f to -.04f, .06f to -.04f, -.06f to .04f, .06f to .04f)
  .map { (x, y) -> List(10) { readingFrame(x + (it % 3 - 1) * .002f, y) } }

class PersonalGazeProfileTest {
  private fun profile() = PersonalGazeProfile.fit(screenTargets(), "front:270", 1000L)!!

  @Test fun personalEvidenceStrengthRespondsToVisibilityAndCheckedEnvelopeMargin() {
    val p = profile()
    val clear = readingFrame()
    val baseline = p.classify(clear)
    assertEquals(AttentionLabel.ATTENDED, baseline.label)
    for (frame in listOf(readingFrame(dx = .08f), clear.copy(blinkLeft = .4f),
      clear.copy(left = clear.left!!.copy(openness = .13f)))) {
      val result = p.classify(frame)
      assertEquals(AttentionLabel.ATTENDED, result.label)
      assertTrue(result.confidence in 0f..1f)
      assertTrue(result.confidence < baseline.confidence)
    }
    val nearerAway = p.classify(readingFrame(dx = .18f))
    val fartherAway = p.classify(readingFrame(dx = .4f))
    assertEquals(AttentionLabel.PASSIVE, nearerAway.label)
    assertEquals(AttentionLabel.PASSIVE, fartherAway.label)
    assertTrue(fartherAway.confidence > nearerAway.confidence)
  }

  @Test fun personalUnknownDirectionHasNoDirectionConfidence() {
    val p = profile()
    for (frame in listOf(readingFrame().copy(faceCount = 0), readingFrame().copy(pitch = .6f),
      readingFrame().copy(leftDirection = EyeDirection(.8f, .65f)))) {
      val result = p.classify(frame)
      assertEquals(AttentionLabel.UNKNOWN, result.label)
      assertEquals(0f, result.confidence, 0f)
    }
  }

  @Test fun classifierPolicyUpdatesPreserveCompatibleCheckedProfiles() {
    assertTrue(PersonalGazeProfile.supportsStorageVersion("", "gaze-heuristic-3"))
    assertTrue(PersonalGazeProfile.supportsStorageVersion("", "gaze-heuristic-4"))
    assertTrue(PersonalGazeProfile.supportsStorageVersion("", "gaze-heuristic-5"))
    assertTrue(PersonalGazeProfile.supportsStorageVersion(PersonalGazeProfile.STORAGE_VERSION, "future-policy"))
    assertFalse(PersonalGazeProfile.supportsStorageVersion("", "gaze-heuristic-2"))
    assertFalse(PersonalGazeProfile.supportsStorageVersion("unknown-profile-format", "gaze-heuristic-3"))
  }

  @Test fun calibratesDownwardReadingBaselineAndNaturalVergenceWithoutWideningOtherDirections() {
    val p = profile()
    for (frame in screenTargets().flatten()) assertEquals(AttentionLabel.ATTENDED, p.classify(frame).label)
    assertEquals(AttentionLabel.PASSIVE, p.classify(readingFrame(dx = -.4f)).label)
    assertEquals(AttentionLabel.PASSIVE, p.classify(readingFrame(dx = .4f)).label)
    assertEquals(AttentionLabel.PASSIVE, p.classify(readingFrame(dy = -.4f)).label)
    assertEquals(AttentionLabel.PASSIVE, p.classify(readingFrame(dy = .3f)).label)
  }

  @Test fun singleChannelAndOpposingChannelEvidenceAbstain() {
    val p = profile()
    val f = readingFrame()
    assertEquals(AttentionLabel.UNKNOWN, p.classify(f.copy(leftDirection = EyeDirection(.7f, .65f), rightDirection = EyeDirection(.7f, .65f))).label)
    assertEquals(AttentionLabel.UNKNOWN, p.classify(readingFrame(dx = -.4f).copy(leftDirection = EyeDirection(.7f, .65f), rightDirection = EyeDirection(.7f, .65f))).label)
    assertEquals(AttentionLabel.UNKNOWN, p.classify(f.copy(left = EyeGaze(.7f, .12f, .25f))).label)
  }

  @Test fun lateralAwayCanHaveUnequalIrisShiftsButBothMustLeaveTheScreenEnvelope() {
    val p = profile()
    val baseline = readingFrame()
    for (sign in listOf(-1f, 1f)) {
      val away = baseline.copy(
        left = baseline.left!!.copy(x = p.centers[0] + sign * 1.15f * p.radii[0]),
        right = baseline.right!!.copy(x = p.centers[2] + sign * 1.50f * p.radii[2]),
        leftDirection = baseline.leftDirection!!.copy(x = p.centers[4] + sign * 1.9f * p.radii[4]),
        rightDirection = baseline.rightDirection!!.copy(x = p.centers[6] + sign * 1.9f * p.radii[6])
      )
      assertEquals(AttentionLabel.PASSIVE, p.classify(away).label)
      assertEquals(AttentionLabel.UNKNOWN, p.classify(away.copy(left = baseline.left)).label)
      assertEquals(AttentionLabel.UNKNOWN, p.classify(away.copy(rightDirection = baseline.rightDirection)).label)
    }
  }

  @Test fun opposingEyesInsideIndependentRangesStillAbstainRelativeToPersonalVergence() {
    val f = readingFrame()
    val contradictory = f.copy(left = f.left!!.copy(x = f.left.x + .09f), right = f.right!!.copy(x = f.right.x - .09f),
      leftDirection = f.leftDirection!!.copy(x = f.leftDirection.x + .09f), rightDirection = f.rightDirection!!.copy(x = f.rightDirection.x - .09f))
    assertEquals("calibrated_eyes_disagree", profile().classify(contradictory).reason)
    assertEquals(AttentionLabel.ATTENDED, profile().classify(f).label)
  }

  @Test fun newPhonePositionAndMissingContextCannotReuseCalibration() {
    val p = profile()
    for (f in listOf(readingFrame().copy(pitch = .5f), readingFrame().copy(faceSpan = .6f),
      readingFrame().copy(faceCenterX = .8f), readingFrame().copy(roll = .5f), readingFrame().copy(faceSpan = null))) {
      assertEquals(AttentionLabel.UNKNOWN, p.classify(f).label)
    }
  }

  @Test fun blinkOcclusionAndMultipleFacesCannotBecomeCalibratedLooking() {
    val p = profile()
    for (f in listOf(readingFrame().copy(blinkLeft = .9f), readingFrame().copy(right = null),
      readingFrame().copy(faceCount = 2), readingFrame().copy(leftDirection = EyeDirection(Float.NaN, 0f)))) {
      assertEquals(AttentionLabel.UNKNOWN, p.classify(f).label)
    }
  }

  @Test fun boundedFitRejectsIncompleteNoisyAndHeadMovedTargets() {
    assertNull(PersonalGazeProfile.fit(screenTargets().take(4), "front", 1000))
    assertNull(PersonalGazeProfile.fit(screenTargets().map { it.take(5) }, "front", 1000))
    assertNull(PersonalGazeProfile.fit(screenTargets().map { frames -> frames.mapIndexed { i, f -> f.copy(yaw = if (i % 2 == 0) .5f else -.5f) } }, "front", 1000))
    val moved = screenTargets().toMutableList().apply { this[4] = this[4].map { it.copy(pitch = .55f) } }
    assertNull(PersonalGazeProfile.fit(moved, "front", 1000))
  }

  @Test fun fitAllowsWideExpressionRangeAcrossStableScreenCorners() {
    val targets = screenTargets().mapIndexed { i, batch ->
      val x = if (i == 0) 0f else if (i % 2 == 0) .51f else -.51f
      batch.map { it.copy(leftDirection = EyeDirection(x, .65f), rightDirection = EyeDirection(x, .65f)) }
    }
    val p = PersonalGazeProfile.fit(targets, "front:270", 1000L)!!
    assertTrue(p.valid(1000L))
    for (frame in targets.flatten()) assertEquals(AttentionLabel.ATTENDED, p.classify(frame).label)
  }

  @Test fun corruptExpiredAndFutureProfilesAreRejected() {
    val p = profile()
    assertTrue(p.valid(1000))
    assertFalse(p.valid(999))
    assertFalse(p.valid(1001 + PersonalGazeProfile.MAX_AGE_MS))
    assertFalse(p.copy(radii = List(PersonalGazeProfile.DIMENSIONS) { 100f }).valid(1000))
    assertFalse(p.copy(centers = List(PersonalGazeProfile.DIMENSIONS) { Float.NaN }).valid(1000))
    assertFalse(p.copy(centers = emptyList()).valid(1000))
  }

  @Test fun normalClassificationNeverLearnsFromItsOwnPredictions() {
    val p = profile()
    val before = p.copy(centers = p.centers.toList(), radii = p.radii.toList())
    repeat(200) { p.classify(readingFrame(dx = .6f)) }
    assertEquals(before, p)
  }
}

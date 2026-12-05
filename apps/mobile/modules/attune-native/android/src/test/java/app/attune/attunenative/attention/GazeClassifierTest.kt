package app.attune.attunenative.attention

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class GazeClassifierTest {
  private fun neutral() = GazeFrame(1, EyeGaze(0f, 0.025f, 0.25f), EyeGaze(0f, 0.025f, 0.25f),
    blinkLeft = 0f, blinkRight = 0f, lookHorizontal = 0f, lookVertical = 0.1f,
    leftDirection = EyeDirection(0f, 0.1f), rightDirection = EyeDirection(0f, 0.1f))
  private fun GazeFrame.withDirections(left: EyeDirection, right: EyeDirection = left) = copy(
    leftDirection = left, rightDirection = right,
    lookHorizontal = (left.x + right.x) / 2f, lookVertical = (left.y + right.y) / 2f)
  private fun away() = neutral().copy(left = EyeGaze(0.55f, 0f, 0.25f), right = EyeGaze(0.55f, 0f, 0.25f))
    .withDirections(EyeDirection(0.65f, 0f))
  private fun stabilize(classifier: GazeClassifier, frame: GazeFrame, since: Long): AttentionClassification {
    classifier.classify(frame, since)
    return classifier.classify(frame, since + 500)
  }

  @Test fun safelyCenteredNaturalVergenceDoesNotBecomeEyeDisagreement() {
    val frame = neutral().copy(left = EyeGaze(-.1f, .025f, .25f), right = EyeGaze(.1f, .025f, .25f))
      .withDirections(EyeDirection(-.1f, .1f), EyeDirection(.1f, .1f))
    assertEquals(AttentionLabel.ATTENDED, stabilize(GazeClassifier(), frame, 0).label)
    val displaced = frame.copy(left = frame.left!!.copy(x = -.2f), right = frame.right!!.copy(x = .2f))
    assertEquals("eyes_disagree", stabilize(GazeClassifier(), displaced, 0).reason)
    val verticalConflict = frame.copy(left = frame.left.copy(y = -.06f), right = frame.right.copy(y = .06f))
    assertEquals("eyes_disagree", stabilize(GazeClassifier(), verticalConflict, 0).reason)
  }

  @Test fun tinyCentralVerticalOffsetDoesNotVetoDownwardScreenReading() {
    for (y in listOf(-.05f, -.07f)) {
      val frame = neutral().copy(left = EyeGaze(.03f, y, .25f), right = EyeGaze(.03f, y, .25f))
        .withDirections(EyeDirection(0f, .7f))
      val result = stabilize(GazeClassifier(), frame, 0)
      assertEquals(AttentionLabel.ATTENDED, result.label)
      assertEquals("iris_geometry_toward_screen", result.reason)
      val opposed = frame.copy(left = frame.left!!.copy(y = -.16f), right = frame.right!!.copy(y = -.16f))
      assertEquals("eye_direction_conflict", stabilize(GazeClassifier(), opposed, 0).reason)
    }
  }

  @Test fun nearScreenReadingCanCombineVergenceAndDownwardExpression() {
    val reading = neutral().copy(left = EyeGaze(-.11f, -.05f, .22f), right = EyeGaze(.12f, -.04f, .23f))
      .withDirections(EyeDirection(-.12f, .72f), EyeDirection(.13f, .68f))
    val classifier = GazeClassifier()
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(reading, 0).label)
    assertEquals(AttentionLabel.ATTENDED, classifier.classify(reading, 500).label)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(away(), 1000).label)
    assertEquals(AttentionLabel.PASSIVE, classifier.classify(away(), 1500).label)

    val displaced = reading.copy(left = reading.left!!.copy(x = -.22f))
    val verticalConflict = reading.withDirections(EyeDirection(-.12f, .72f), EyeDirection(.13f, -.68f))
    val horizontalConflict = reading.withDirections(EyeDirection(.11f, .72f), EyeDirection(.13f, .68f))
    for (frame in listOf(displaced, verticalConflict, horizontalConflict)) {
      assertEquals(AttentionLabel.UNKNOWN, stabilize(GazeClassifier(), frame, 0).label)
    }
  }

  @Test fun symmetricIrisOffsetsAtTheSameHeightCanSupportScreenReading() {
    val reading = neutral().copy(left = EyeGaze(.11f, -.10f, .28f), right = EyeGaze(-.09f, -.13f, .31f), pitch = .48f)
      .withDirections(EyeDirection(.19f, -.02f), EyeDirection(.16f, -.01f))
    val classifier = GazeClassifier()
    assertEquals(AttentionLabel.ATTENDED, stabilize(classifier, reading, 0).label)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(away(), 1000).label)
    assertEquals(AttentionLabel.PASSIVE, classifier.classify(away(), 1500).label)
    for (frame in listOf(
      reading.copy(left = reading.left!!.copy(x = .22f)),
      reading.copy(right = reading.right!!.copy(y = -.04f)),
      reading.withDirections(EyeDirection(.4f, 0f))
    )) {
      assertEquals(AttentionLabel.UNKNOWN, stabilize(GazeClassifier(), frame, 0).label)
    }
  }

  @Test fun centeredIrisesWithMatchingDownwardExpressionsCanRecoverDeviceReading() {
    val readings = listOf(
      Triple(EyeGaze(.11f, -.06f, .25f), EyeGaze(-.06f, -.08f, .25f), EyeDirection(.20f, .43f)),
      Triple(EyeGaze(.17f, -.08f, .25f), EyeGaze(-.02f, -.10f, .25f), EyeDirection(.32f, .33f)),
      Triple(EyeGaze(.13f, -.11f, .25f), EyeGaze(-.05f, -.13f, .25f), EyeDirection(.21f, .19f))
    )
    for ((left, right, direction) in readings) {
      val reading = neutral().copy(left = left, right = right).withDirections(direction)
      val classifier = GazeClassifier()
      assertEquals(AttentionLabel.ATTENDED, stabilize(classifier, reading, 0).label)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(away(), 1000).label)
      assertEquals(AttentionLabel.PASSIVE, classifier.classify(away(), 1500).label)
      assertEquals(AttentionLabel.UNKNOWN, stabilize(GazeClassifier(), reading.withDirections(EyeDirection(.55f, .2f)), 0).label)
    }
  }

  @Test fun liveReadingAndLeftwardShiftProduceDifferentStableLabels() {
    val reading = neutral().copy(left = EyeGaze(.21f, -.07f, .25f), right = EyeGaze(-.05f, -.09f, .25f),
      yaw = 0f, pitch = .39f).withDirections(EyeDirection(.25f, .17f), EyeDirection(.24f, .19f))
    val lookingLeft = neutral().copy(left = EyeGaze(-.18f, -.25f, .25f), right = EyeGaze(-.39f, -.27f, .25f),
      yaw = -.27f, pitch = .28f).withDirections(EyeDirection(-.20f, -.11f), EyeDirection(-.22f, -.11f))
    val classifier = GazeClassifier()
    assertEquals(AttentionLabel.ATTENDED, stabilize(classifier, reading, 0).label)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(lookingLeft, 1000).label)
    assertEquals(AttentionLabel.PASSIVE, classifier.classify(lookingLeft, 1500).label)
    assertEquals(AttentionLabel.UNKNOWN, stabilize(GazeClassifier(),
      lookingLeft.withDirections(EyeDirection(.20f, -.11f)), 0).label)
  }

  @Test fun guidedReadingAndLargeEyeOnlyShiftSeparateAtTheSameHeadPose() {
    val reading = neutral().copy(left = EyeGaze(.16f, -.07f, .27f), right = EyeGaze(.01f, -.06f, .27f),
      yaw = -.09f, pitch = .34f).withDirections(EyeDirection(.45f, .38f), EyeDirection(.46f, .36f))
    val away = reading.copy(left = EyeGaze(.31f, -.04f, .27f), right = EyeGaze(.12f, -.05f, .27f))
      .withDirections(EyeDirection(.69f, .37f), EyeDirection(.71f, .35f))
    val ambiguous = reading.copy(left = EyeGaze(.18f, -.10f, .27f), right = EyeGaze(-.06f, -.10f, .27f))
      .withDirections(EyeDirection(.33f, .19f), EyeDirection(.34f, .22f))
    val classifier = GazeClassifier()
    assertEquals(AttentionLabel.ATTENDED, stabilize(classifier, reading, 0).label)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(ambiguous, 1000).label)
    assertEquals(AttentionLabel.PASSIVE, stabilize(classifier, away, 1500).label)
    assertEquals(AttentionLabel.ATTENDED, stabilize(classifier, reading, 2500).label)
  }

  @Test fun knownDirectionStrengthVariesWithActualVisibilityBoundaryAndAgreement() {
    val clear = neutral()
    val nearerEdge = clear.copy(left = EyeGaze(.29f, .025f, .25f), right = EyeGaze(.29f, .025f, .25f))
      .withDirections(EyeDirection(.22f, .1f))
    val partlyBlinking = clear.copy(blinkLeft = .4f)
    val narrowerEyes = clear.copy(left = clear.left!!.copy(openness = .13f))
    val normalScore = stabilize(GazeClassifier(), clear, 0).confidence
    for (weaker in listOf(nearerEdge, partlyBlinking, narrowerEyes)) {
      val result = stabilize(GazeClassifier(), weaker, 0)
      assertEquals(AttentionLabel.ATTENDED, result.label)
      assertTrue(result.confidence in 0f..1f)
      assertTrue(result.confidence < normalScore)
    }
    val vergence = clear.copy(left = clear.left!!.copy(x = -.1f), right = clear.right!!.copy(x = .1f))
      .withDirections(EyeDirection(-.1f, .1f), EyeDirection(.1f, .1f))
    assertTrue(stabilize(GazeClassifier(), vergence, 0).confidence < normalScore)
  }

  @Test fun fartherCorroboratedAwayDirectionHasMoreSupportThanBoundaryAway() {
    val near = away()
    val far = near.copy(left = near.left!!.copy(x = .75f), right = near.right!!.copy(x = .75f))
      .withDirections(EyeDirection(.85f, 0f))
    val first = stabilize(GazeClassifier(), near, 0)
    val second = stabilize(GazeClassifier(), far, 0)
    assertEquals(AttentionLabel.PASSIVE, first.label)
    assertEquals(AttentionLabel.PASSIVE, second.label)
    assertTrue(second.confidence > first.confidence)
  }

  @Test fun unknownDirectionNeverPublishesAChosenDirectionConfidence() {
    val classifier = GazeClassifier()
    assertEquals(0f, classifier.classify(neutral(), 0).confidence, 0f)
    for (frame in listOf(neutral().copy(faceCount = 0), neutral().copy(blinkLeft = .9f),
      neutral().copy(yaw = .5f), away().withDirections(EyeDirection(-.6f, 0f)))) {
      val result = stabilize(GazeClassifier(), frame, 0)
      assertEquals(AttentionLabel.UNKNOWN, result.label)
      assertEquals(0f, result.confidence, 0f)
    }
  }

  @Test fun corroboratedEyeOnlyLookAwayWithdrawsOldLookingClaimImmediately() {
    val classifier = GazeClassifier()
    assertEquals(AttentionLabel.ATTENDED, stabilize(classifier, neutral(), 100).label)
    val away = away()
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(away, 1100).label)
    assertEquals(AttentionLabel.PASSIVE, classifier.classify(away, 1600).label)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral(), 2100).label)
    assertEquals(AttentionLabel.ATTENDED, classifier.classify(neutral(), 2600).label)
  }

  @Test fun conflictingEyesNeverAverageToLooking() {
    val conflicting = neutral().copy(left = EyeGaze(-0.4f, 0f, 0.25f), right = EyeGaze(0.4f, 0f, 0.25f))
    assertEquals("eyes_disagree", stabilize(GazeClassifier(), conflicting, 0).reason)
  }

  @Test fun bilateralBlendCancellationCannotBecomeLooking() {
    for ((left, right) in listOf(EyeDirection(-0.6f, 0f) to EyeDirection(0.6f, 0f),
      EyeDirection(0f, -0.6f) to EyeDirection(0f, 0.6f))) {
      val frame = neutral().withDirections(left, right)
      assertEquals(0f, frame.lookHorizontal!!, 0f)
      assertEquals(0f, frame.lookVertical!!, 0f)
      val result = stabilize(GazeClassifier(), frame, 0)
      assertEquals(AttentionLabel.UNKNOWN, result.label)
      assertEquals("eye_directions_disagree", result.reason)
    }
  }

  @Test fun aSingleDisplacedIrisChannelCannotForceAwayOrRetainLooking() {
    val frames = listOf(
      neutral().copy(left = EyeGaze(0.55f, 0f, 0.25f), right = EyeGaze(0.55f, 0f, 0.25f)))
    for (frame in frames) {
      val classifier = GazeClassifier()
      assertEquals(AttentionLabel.ATTENDED, stabilize(classifier, neutral(), 0).label)
      assertEquals("eye_direction_conflict", classifier.classify(frame, 1000).reason)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(frame, 1500).label)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral(), 2000).label)
      assertEquals(AttentionLabel.ATTENDED, classifier.classify(neutral(), 2500).label)
    }
  }

  @Test fun expressionMagnitudeAloneDoesNotVetoReliableScreenGeometry() {
    // Synthetic boundary cases, not accuracy observations or a tuned threshold.
    for (direction in listOf(EyeDirection(0f, .71f), EyeDirection(0f, 1f))) {
      val frame = neutral().copy(left = EyeGaze(-.068f, -.02f, .25f), right = EyeGaze(.074f, -.01f, .25f), pitch = .246f)
        .withDirections(direction)
      val classifier = GazeClassifier()
      val result = stabilize(classifier, frame, 0)
      assertEquals(AttentionLabel.ATTENDED, result.label)
      assertEquals("iris_geometry_toward_screen", result.reason)
      assertTrue(result.confidence < .72f)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(frame.copy(blinkLeft = .9f), 1000).label)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(frame, 1500).label)
      assertEquals(AttentionLabel.ATTENDED, classifier.classify(frame, 2000).label)
    }
  }

  @Test fun centeredIrisesDoNotOverridePerpendicularEyeEvidenceOrUnexplainedUpAndSideDirections() {
    val centered = neutral().copy(left = EyeGaze(.1f, 0f, .25f), right = EyeGaze(.1f, 0f, .25f))
    val conflicts = listOf(
      centered.withDirections(EyeDirection(.8f, 0f), EyeDirection(0f, .8f)),
      centered.copy(left = EyeGaze(.2f, 0f, .25f), right = EyeGaze(.2f, 0f, .25f))
        .withDirections(EyeDirection(0f, .8f)),
      neutral().withDirections(EyeDirection(.65f, 0f)),
      neutral().withDirections(EyeDirection(0f, -.8f))
    )
    for (frame in conflicts) {
      val classifier = GazeClassifier()
      assertEquals(AttentionLabel.ATTENDED, stabilize(classifier, neutral(), 0).label)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(frame, 1000).label)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(frame, 1500).label)
      assertEquals(AttentionLabel.PASSIVE, stabilize(classifier, away(), 2000).label)
    }
  }

  @Test fun uncalibratedDownwardDirectionCannotMistakeLowerScreenForAway() {
    val frame = neutral().copy(left = EyeGaze(0f, .35f, .25f), right = EyeGaze(0f, .35f, .25f))
      .withDirections(EyeDirection(0f, .8f))
    val result = stabilize(GazeClassifier(), frame, 0)
    assertEquals(AttentionLabel.UNKNOWN, result.label)
    assertEquals("downward_gaze_needs_personal_check", result.reason)
    assertEquals(AttentionLabel.PASSIVE, stabilize(GazeClassifier(), away(), 0).label)
  }

  @Test fun oppositeAndPerpendicularChannelsAreUnknownEvenWhenBothHaveAwayMagnitude() {
    val verticalIris = neutral().copy(left = EyeGaze(0f, 0.3f, 0.25f), right = EyeGaze(0f, 0.3f, 0.25f))
    for (frame in listOf(away().withDirections(EyeDirection(-0.65f, 0f)),
      verticalIris.withDirections(EyeDirection(0f, -0.65f)),
      away().withDirections(EyeDirection(0f, 0.65f)))) {
      val result = stabilize(GazeClassifier(), frame, 0)
      assertEquals(AttentionLabel.UNKNOWN, result.label)
      assertEquals("eye_direction_conflict", result.reason)
    }
  }

  @Test fun corroborationIsRequiredForEachEyeIndividually() {
    val frame = away().copy(right = neutral().right)
    assertEquals("eye_direction_conflict", stabilize(GazeClassifier(), frame, 0).reason)
    val opposedButIndividuallyCentered = neutral().copy(left = EyeGaze(-0.2f, 0f, 0.25f), right = EyeGaze(0.2f, 0f, 0.25f))
    assertEquals("eyes_disagree", stabilize(GazeClassifier(), opposedButIndividuallyCentered, 0).reason)
    // Aggregate fields cannot substitute for either missing eye direction.
    assertEquals("eye_direction_unavailable", stabilize(GazeClassifier(), neutral().copy(rightDirection = null), 0).reason)
  }

  @Test fun aSingleContradictionRequiresTwoFreshConfirmationsInEitherDirection() {
    val toward = neutral()
    val away = away()
    for ((first, contradiction) in listOf(toward to away, away to toward)) {
      val classifier = GazeClassifier()
      val stable = stabilize(classifier, first, 0).label
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(contradiction, 1000).label)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(first, 1500).label)
      assertEquals(stable, classifier.classify(first, 2000).label)
    }
  }

  @Test fun alternatingFramesAndDuplicateOrReorderedTimestampsCannotReuseStableEvidence() {
    val classifier = GazeClassifier()
    stabilize(classifier, neutral(), 0)
    assertEquals("gaze_timestamp_invalid", classifier.classify(neutral(), 500).reason)
    assertEquals("gaze_timestamp_invalid", classifier.classify(neutral(), 400).reason)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral(), 1000).label)
    assertEquals(AttentionLabel.ATTENDED, classifier.classify(neutral(), 1500).label)
    for (i in 1..10) {
      val frame = if (i % 2 == 0) neutral() else away()
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(frame, 1500 + i * 500L).label)
    }
  }

  @Test fun invalidAndMissingEvidenceRequireFreshConfirmation() {
    for (invalid in listOf(neutral().copy(faceCount = 0), neutral().copy(blinkRight = 0.9f),
      neutral().copy(right = null), neutral().copy(lookVertical = Float.NaN),
      neutral().copy(leftDirection = null), neutral().copy(rightDirection = EyeDirection(Float.NaN, 0f)))) {
      val classifier = GazeClassifier()
      stabilize(classifier, neutral(), 0)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(invalid, 1000).label)
      assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral(), 1500).label)
      assertEquals(AttentionLabel.ATTENDED, classifier.classify(neutral(), 2000).label)
    }
  }

  @Test fun blinkAndOcclusionDoNotBecomeLookingAwayOrStayLooking() {
    val classifier = GazeClassifier()
    stabilize(classifier, neutral(), 0)
    val blink = classifier.classify(neutral().copy(blinkLeft = 0.9f), 1000)
    assertEquals(AttentionLabel.UNKNOWN, blink.label)
    assertEquals("eyes_closed_or_occluded", blink.reason)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral().copy(left = null), 1500).label)
  }

  @Test fun lookingAtLowerPartOfScreenRemainsAttended() {
    val frame = neutral().copy(left = EyeGaze(0.1f, 0.11f, 0.22f), right = EyeGaze(0.12f, 0.10f, 0.21f))
      .withDirections(EyeDirection(0.08f, 0.28f), EyeDirection(0.1f, 0.27f))
    assertEquals(AttentionLabel.ATTENDED, stabilize(GazeClassifier(), frame, 0).label)
  }

  @Test fun headTurnCannotIndependentlyEstablishAway() {
    assertEquals("head_pose_uncertain", stabilize(GazeClassifier(), neutral().copy(yaw = 0.55f), 0).reason)
    assertEquals("head_pose_uncertain", stabilize(GazeClassifier(), away().copy(pitch = 0.8f), 0).reason)
    assertEquals("eyes_looking_away", stabilize(GazeClassifier(), away(), 0).reason)
  }

  @Test fun compensatedModerateHeadTurnStaysUnknownAndDiagonalEyesDoNotLookCentered() {
    val compensated = neutral().copy(yaw = 0.3f, left = EyeGaze(-0.2f, 0.025f, 0.25f), right = EyeGaze(-0.2f, 0.025f, 0.25f))
    assertEquals("head_pose_uncertain", stabilize(GazeClassifier(), compensated, 0).reason)
    val diagonal = neutral().copy(left = EyeGaze(0.32f, 0.20f, 0.25f), right = EyeGaze(0.32f, 0.20f, 0.25f))
      .withDirections(EyeDirection(0.42f, 0.35f))
    assertEquals(AttentionLabel.PASSIVE, stabilize(GazeClassifier(), diagonal, 0).label)
  }

  @Test fun missedFramesResetEvidenceAndInvalidDataIsUnknown() {
    val classifier = GazeClassifier()
    stabilize(classifier, neutral(), 0)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral(), 4000).label)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral().copy(yaw = Float.NaN), 4500).label)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral().copy(leftDirection = null), 5000).label)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(neutral().copy(faceCount = 2), 5500).label)
  }

  @Test fun geometryPreservesEyeDirectionDespiteOppositeCornerOrderAndRoll() {
    for (angle in listOf(0f, 0.3f, 1.5708f, 1.7f, -2f)) {
      fun point(x: Float, y: Float) = GazePoint(x * cos(angle) - y * sin(angle), x * sin(angle) + y * cos(angle))
      val a = point(0.2f, 0.3f); val b = point(0.3f, 0.3f)
      val iris = point(0.27f, 0.305f); val top = point(0.25f, 0.2875f); val bottom = point(0.25f, 0.3125f)
      val left = GazeGeometry.eye(iris, a, b, top, bottom)!!
      val right = GazeGeometry.eye(iris, b, a, top, bottom)!!
      assertEquals(0.4f, left.x, 0.001f)
      assertEquals(0.1f, left.y, 0.001f)
      assertEquals(left.x, right.x, 0.001f)
      assertEquals(left.y, right.y, 0.001f)
      assertNull(GazeGeometry.eye(iris.copy(x = Float.NaN), a, b, top, bottom))
    }
  }

  @Test fun fixedIrisDoesNotMoveWhenLidsMoveButOcclusionStillRejects() {
    val a = GazePoint(0.2f, 0.3f); val b = GazePoint(0.3f, 0.3f)
    val iris = GazePoint(0.265f, 0.302f)
    val bottom = GazePoint(0.25f, 0.3125f)
    val open = GazeGeometry.eye(iris, a, b, GazePoint(0.25f, 0.2875f), bottom)!!
    val narrowed = GazeGeometry.eye(iris, a, b, GazePoint(0.25f, 0.294f), bottom)!!
    assertEquals(0.3f, open.x, 0.001f)
    assertEquals(0.04f, open.y, 0.001f)
    assertEquals(open.x, narrowed.x, 0.001f)
    assertEquals(open.y, narrowed.y, 0.001f)
    assertTrue(narrowed.openness < open.openness)
    assertNull(GazeGeometry.eye(iris, a, b, GazePoint(0.25f, 0.309f), bottom))
    assertNull(GazeGeometry.eye(iris.copy(y = 0.34f), a, b, GazePoint(0.25f, 0.2875f), bottom))
  }

  private fun face(left: EyeDirection, right: EyeDirection, roll: Float = 0f): List<GazePoint> {
    val points = MutableList(478) { GazePoint(0.45f, 0.5f) }
    points[33] = GazePoint(0.25f, 0.35f); points[133] = GazePoint(0.35f, 0.35f)
    points[159] = GazePoint(0.30f, 0.3375f); points[145] = GazePoint(0.30f, 0.3625f)
    points[468] = GazePoint(0.30f + right.x * 0.05f, 0.35f + right.y * 0.05f)
    points[362] = GazePoint(0.55f, 0.35f); points[263] = GazePoint(0.65f, 0.35f)
    points[386] = GazePoint(0.60f, 0.3375f); points[374] = GazePoint(0.60f, 0.3625f)
    points[473] = GazePoint(0.60f + left.x * 0.05f, 0.35f + left.y * 0.05f)
    points[1] = GazePoint(0.45f, 0.45f); points[199] = GazePoint(0.45f, 0.60f)
    return points.map {
      val x = it.x - 0.45f; val y = it.y - 0.35f
      GazePoint(0.45f + x * cos(roll) - y * sin(roll), 0.35f + x * sin(roll) + y * cos(roll))
    }
  }

  private fun blends(left: EyeDirection, right: EyeDirection) = mapOf(
    "eyeLookInLeft" to maxOf(0f, -left.x), "eyeLookOutLeft" to maxOf(0f, left.x),
    "eyeLookInRight" to maxOf(0f, right.x), "eyeLookOutRight" to maxOf(0f, -right.x),
    "eyeLookUpLeft" to maxOf(0f, -left.y), "eyeLookDownLeft" to maxOf(0f, left.y),
    "eyeLookUpRight" to maxOf(0f, -right.y), "eyeLookDownRight" to maxOf(0f, right.y),
    "eyeBlinkLeft" to 0.12f, "eyeBlinkRight" to 0.34f)

  @Test fun fullFaceMapsSubjectEyesAndBlendAxesInAllFourDirections() {
    for (axis in listOf(EyeDirection(1f, 0f), EyeDirection(-1f, 0f), EyeDirection(0f, 1f), EyeDirection(0f, -1f))) {
      val left = EyeDirection(axis.x * 0.2f, axis.y * 0.2f)
      val right = EyeDirection(axis.x * 0.1f, axis.y * 0.1f)
      for (roll in listOf(0f, 0.3f, 1.7f, -2f)) {
        val frame = GazeGeometry.frame(face(left, right, roll), 1, blends(left, right))
        assertNull(GazeQuality.rejection(frame))
        assertEquals(left.x, frame.left!!.x, 0.001f)
        assertEquals(left.y, frame.left.y, 0.001f)
        assertEquals(right.x, frame.right!!.x, 0.001f)
        assertEquals(right.y, frame.right.y, 0.001f)
        assertEquals(left, frame.leftDirection)
        assertEquals(right, frame.rightDirection)
        assertEquals((left.x + right.x) / 2f, frame.lookHorizontal!!, 0.001f)
        assertEquals((left.y + right.y) / 2f, frame.lookVertical!!, 0.001f)
        assertEquals(0.12f, frame.blinkLeft!!, 0f)
        assertEquals(0.34f, frame.blinkRight!!, 0f)
        assertEquals(0.4f, frame.faceSpan!!, 0.001f)
        assertEquals(0.45f, frame.faceCenterX!!, 0.001f)
        assertEquals(0.35f, frame.faceCenterY!!, 0.001f)
        assertEquals(roll, frame.roll!!, 0.001f)
        assertEquals(0f, frame.yaw, 0.001f)
        assertEquals(0.4f, frame.pitch, 0.001f)
      }
    }
  }

  @Test fun missingOrInvalidRawScoresInvalidateThatEyeInsteadOfInventingNeutral() {
    val center = EyeDirection(0f, 0f)
    for (badValue in listOf(null, Float.NaN, -0.1f, 1.1f)) {
      val scores = blends(center, center).toMutableMap()
      if (badValue == null) scores.remove("eyeLookUpRight") else scores["eyeLookUpRight"] = badValue
      val frame = GazeGeometry.frame(face(center, center), 1, scores)
      assertEquals(center, frame.leftDirection)
      assertNull(frame.rightDirection)
      assertNull(frame.lookHorizontal)
      assertNull(frame.lookVertical)
      assertEquals("eye_direction_unavailable", GazeQuality.rejection(frame))
    }
  }

  @Test fun qualityRejectsInvalidMeasurementsWithoutDefiningPersonalDirectionOrPose() {
    val valid = neutral()
    val invalid = listOf(
      valid.copy(faceCount = 0) to "no_face_detected",
      valid.copy(faceCount = -1) to "invalid_face_count",
      valid.copy(faceCount = 2) to "multiple_faces",
      valid.copy(left = null) to "eyes_not_reliable",
      valid.copy(right = EyeGaze(Float.NaN, 0f, 0.25f)) to "invalid_landmarks",
      valid.copy(left = EyeGaze(1.2f, 0f, 0.25f)) to "invalid_landmarks",
      valid.copy(left = EyeGaze(0f, 1.2f, 0.25f)) to "invalid_landmarks",
      valid.copy(left = EyeGaze(0f, 0f, 1.1f)) to "invalid_landmarks",
      valid.copy(right = EyeGaze(0f, 0f, 0.09f)) to "eyes_closed_or_occluded",
      valid.copy(blinkRight = 0.9f) to "eyes_closed_or_occluded",
      valid.copy(blinkLeft = Float.NaN) to "invalid_eye_scores",
      valid.copy(blinkRight = -0.1f) to "invalid_eye_scores",
      valid.copy(leftDirection = null) to "eye_direction_unavailable",
      valid.copy(rightDirection = EyeDirection(Float.POSITIVE_INFINITY, 0f)) to "invalid_eye_direction",
      valid.copy(leftDirection = EyeDirection(0f, 1.1f)) to "invalid_eye_direction",
      valid.copy(pitch = Float.NaN) to "invalid_landmarks",
      valid.copy(faceSpan = 0.08f) to "invalid_face_geometry",
      valid.copy(faceCenterX = -0.1f) to "invalid_face_geometry",
      valid.copy(faceCenterY = Float.NaN) to "invalid_face_geometry",
      valid.copy(roll = 4f) to "invalid_face_geometry")
    for ((frame, reason) in invalid) assertEquals(reason, GazeQuality.rejection(frame))
    assertNull(GazeQuality.rejection(valid.copy(blinkLeft = null, blinkRight = null)))
    assertNull(GazeQuality.rejection(valid.copy(left = EyeGaze(-0.6f, 0.3f, 0.25f), right = EyeGaze(0.6f, -0.3f, 0.25f),
      yaw = 0.8f, pitch = 1.2f).withDirections(EyeDirection(-0.8f, 0.6f), EyeDirection(0.8f, -0.6f))))
  }

  @Test fun calibratedEvidenceRunsAfterQualityAndRetainsTemporalWithdrawal() {
    var calls = 0
    val classifier = GazeClassifier {
      calls++
      AttentionClassification(AttentionLabel.ATTENDED, 0.8f, "camera", "calibrated_test")
    }
    val offset = neutral().copy(left = EyeGaze(-0.6f, 0.3f, 0.25f), right = EyeGaze(0.6f, -0.3f, 0.25f), yaw = 0.8f, pitch = 1.2f)
      .withDirections(EyeDirection(-0.8f, 0.6f), EyeDirection(0.8f, -0.6f))
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(offset, 0).label)
    assertEquals("calibrated_test", classifier.classify(offset, 500).reason)
    assertEquals(2, calls)
    assertEquals("eyes_closed_or_occluded", classifier.classify(offset.copy(blinkLeft = 0.9f), 1000).reason)
    assertEquals(2, calls)
    assertEquals(AttentionLabel.UNKNOWN, classifier.classify(offset, 1500).label)
    assertEquals(AttentionLabel.ATTENDED, classifier.classify(offset, 2000).label)
    assertEquals(4, calls)
  }

  @Test fun runtimeNeverReturnsStaleOrStoppedGaze() {
    val previous = CameraAttentionRuntime.status
    try {
      val result = AttentionClassification(AttentionLabel.ATTENDED, 0.7f, "camera", "eyes_toward_screen")
      CameraAttentionRuntime.status = CameraRuntimeStatus(running = true, classification = result,
        observationElapsedMs = 100L, completionElapsedMs = 200L, validUntilElapsedMs = 2100L)
      assertEquals(result, CameraAttentionRuntime.currentClassification(500))
      assertNull(CameraAttentionRuntime.currentClassification(199))
      assertNull(CameraAttentionRuntime.currentClassification(2101))
      assertEquals("UNKNOWN", CameraAttentionRuntime.status.toMap(2101)["label"])
      assertEquals("gaze_unavailable", CameraAttentionRuntime.status.toMap(2101)["status"])
      assertEquals(9600L, CameraAttentionRuntime.event(500, 10000)["timestampMs"])
      assertEquals(11600L, CameraAttentionRuntime.event(500, 10000)["validUntilMs"])
      CameraAttentionRuntime.status = CameraAttentionRuntime.status.copy(running = false)
      assertNull(CameraAttentionRuntime.currentClassification(500))
    } finally { CameraAttentionRuntime.status = previous }
  }
}

package app.attune.attunenative.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientVolumeTest {
  @Test
  fun volumeNearStepBoundaryDoesNotBounce() {
    val controller = AmbientVolumeController(
      AmbientVolumeConfig(quietDb = 40f, loudDb = 80f, minVolume = 2, maxVolume = 6)
    )
    assertFalse(controller.decide(db = 65.5f, currentVolume = 4).changed)
    assertFalse(controller.decide(db = 64.5f, currentVolume = 5).changed)
    assertTrue(controller.decide(db = 69f, currentVolume = 4).changed)
  }

  @Test
  fun transientNoiseAndBlockedSamplesDoNotChangeTheRinger() {
    val confirmation = AmbientVolumeConfirmation()
    val loud = AmbientVolumeDecision(80f, 4, 7, true, "ambient_curve")
    assertFalse(confirmation.confirm(loud).changed)
    assertFalse(confirmation.confirm(loud.copy(changed = false, reason = "scheduled_profile_active")).changed)
    assertFalse(confirmation.confirm(loud).changed)
    assertFalse(confirmation.confirm(loud.copy(previousVolume = 5)).changed)
    assertEquals(loud.copy(previousVolume = 5), confirmation.confirm(loud.copy(previousVolume = 5)))
  }

  @Test
  fun speechThatObscuresBackgroundCannotQuietTheRinger() {
    val classification = AmbientClassification(41f, "unknown", true, false, 0f, "speech_dominates", backgroundObservable = false)
    val quieter = AmbientVolumeDecision(41f, 6, 3, true, "ambient_curve")
    val decision = AmbientVolumePolicy.protectSpeech(quieter, classification, 6)
    assertFalse(decision.changed)
    assertEquals(6, decision.targetVolume)
    assertEquals("background_unobservable", decision.reason)
  }

  @Test
  fun volumeChangesOnlyOutsideHysteresisBand() {
    val controller = AmbientVolumeController(
      AmbientVolumeConfig(quietDb = 40f, loudDb = 80f, minVolume = 2, maxVolume = 12, hysteresisDb = 3f)
    )

    val stable = controller.decide(db = 60f, currentVolume = 7)
    val loud = controller.decide(db = 80f, currentVolume = 7)

    assertFalse(stable.changed)
    assertEquals("within_hysteresis", stable.reason)
    assertTrue(loud.changed)
    assertEquals(12, loud.targetVolume)
  }

  @Test
  fun headphonesBlockAutomaticWrite() {
    val decision = AmbientVolumeController().decide(85f, currentVolume = 4, headphonesConnected = true)

    assertFalse(decision.changed)
    assertEquals("headphones_connected", decision.reason)
  }

  @Test
  fun deviceVolumeRangeControlsMappingInsteadOfConfiguredRange() {
    val controller = AmbientVolumeController(
      AmbientVolumeConfig(quietDb = 40f, loudDb = 80f, minVolume = 2, maxVolume = 12)
    )

    val decision = controller.decide(
      db = 80f,
      currentVolume = 3,
      minVolume = 1,
      maxVolume = 7
    )

    assertEquals(7, decision.targetVolume)
    assertTrue(decision.changed)
  }

  @Test
  fun silentAndVibrateModesNeverRequestAWrite() {
    val controller = AmbientVolumeController()

    val silent = controller.decide(85f, currentVolume = 4, ringerMode = AmbientRingerMode.SILENT)
    val vibrate = controller.decide(85f, currentVolume = 4, ringerMode = AmbientRingerMode.VIBRATE)

    assertFalse(silent.changed)
    assertEquals("ringer_mode_silent", silent.reason)
    assertFalse(vibrate.changed)
    assertEquals("ringer_mode_vibrate", vibrate.reason)
  }

  @Test
  fun microphoneFallbackDoesNotInventSignalFields() {
    val status = AmbientStatusFactory.unavailable("microphone_permission_required")

    assertFalse(status.running)
    assertEquals(null, status.db)
    assertEquals(null, status.environment)
    assertEquals(null, status.source)
    assertEquals(null, status.confidence)
    assertEquals("microphone_permission_required", status.error)
  }

  @Test
  fun pcmSilenceIsFiniteAndBelowFullScale() {
    val silence = DecibelMeter.pcm16ToDb(ShortArray(1600))
    val fullScale = DecibelMeter.pcm16ToDb(ShortArray(1600) { Short.MAX_VALUE })

    assertTrue(silence.isFinite())
    assertTrue(silence < fullScale)
  }

  @Test
  fun aSinglePeriodicVoiceUsesTheQuietNonVoiceFloor() {
    val samples = ShortArray(16_000) { index ->
      (Short.MAX_VALUE * 0.20 * kotlin.math.sin(2.0 * Math.PI * 180.0 * index / 16_000.0)).toInt().toShort()
    }

    val result = AmbientAcousticClassifier.classify(samples, 16_000)

    assertTrue(result.speechDetected)
    assertEquals("quiet", result.environment)
    assertTrue(result.backgroundDb < 42f)
    assertEquals("speech_masked_from_quiet_floor", result.reason)
  }

  @Test
  fun speechInCalendarContextIsProtectedWithoutSpeakerIdentification() {
    val samples = ShortArray(16_000) { index ->
      (Short.MAX_VALUE * 0.20 * kotlin.math.sin(2.0 * Math.PI * 180.0 * index / 16_000.0)).toInt().toShort()
    }

    val result = AmbientAcousticClassifier.classify(
      samples,
      16_000,
      AmbientContext(calendarBusy = true)
    )

    assertTrue(result.speechDetected)
    assertTrue(result.protectedContext)
    assertEquals("quiet", result.environment)
    assertEquals("speech_masked_in_protected_context", result.reason)
  }

  @Test
  fun broadbandNoiseUsesTheBackgroundFloorInsteadOfVoicePeak() {
    val random = java.util.Random(7L)
    val samples = ShortArray(16_000) { (random.nextGaussian() * 0.24 * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort() }

    val result = AmbientAcousticClassifier.classify(samples, 16_000)

    assertFalse(result.speechDetected)
    assertTrue(result.backgroundDb >= 50f)
    assertTrue(result.environment == "street" || result.environment == "transit")
  }

  @Test
  fun protectedSpeechCannotReachTheAudioManagerWriteBoundary() {
    val measured = AmbientVolumeDecision(
      inputDb = 75f,
      previousVolume = 4,
      targetVolume = 9,
      changed = true,
      reason = "ambient_curve"
    )
    val classification = AmbientClassification(
      backgroundDb = 40f,
      environment = "quiet",
      speechDetected = true,
      protectedContext = true,
      confidence = 0.8f,
      reason = "speech_masked_in_protected_context"
    )

    val decision = AmbientVolumePolicy.protectSpeech(measured, classification, currentVolume = 4)

    assertFalse(decision.changed)
    assertEquals(4, decision.targetVolume)
    assertEquals("protected_context_speech", decision.reason)
  }
}

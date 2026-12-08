package app.attune.attunenative.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientVolumeTest {
  @Test
  fun percentageLimitsOnlyPermitStepsInsideTheRequestedRange() {
    assertEquals(2..7, resolveRingerSteps(0, 7, 0.20f, 1f))
    assertEquals(2..5, resolveRingerSteps(0, 7, 0.20f, 0.80f))
    assertEquals(3..8, resolveRingerSteps(0, 10, 0.30f, 0.80f))
    assertEquals(3..6, resolveRingerSteps(1, 8, 0.20f, 0.80f))
  }

  @Test
  fun aRangeWithoutAnyHardwareStepLeavesTheRingerUnchanged() {
    val limits = resolveRingerSteps(0, 7, 0.20f, 0.25f)
    val result = AmbientVolumeController().decide(70f, 1, limits.first, limits.last)

    assertTrue(limits.isEmpty())
    assertFalse(result.changed)
    assertEquals(1, result.targetVolume)
    assertEquals("invalid_volume_range", result.reason)
  }

  @Test
  fun narrowingRingerLimitsUsesTheActualPreviousStep() {
    val result = AmbientVolumeController().decide(35f, currentVolume = 7, minVolume = 2, maxVolume = 5)
    assertEquals(7, result.previousVolume)
    assertEquals(5, result.targetVolume)
    assertTrue(result.changed)
  }

  @Test
  fun sustainedBassAndTrebleCanClassifyMusic() {
    val rate = 16_000
    val samples = ShortArray(rate / 2) { i ->
      val time = 2 * Math.PI * i / rate
      (Short.MAX_VALUE * (.20 * kotlin.math.sin(time * 250) +
        .15 * kotlin.math.sin(time * 1_000) + .09 * kotlin.math.sin(time * 4_000))).toInt().toShort()
    }
    val result = AmbientAcousticClassifier.classify(samples, rate)
    assertEquals("music", result.environment)
    assertTrue(result.backgroundDb >= 50f)
  }

  @Test
  fun sustainedMusicWithVocalsRaisesTheRingerFromOneStepEvenDuringCalendarEvents() {
    val rate = 16_000
    val samples = ShortArray(rate / 2) { i ->
      val t = 2 * Math.PI * i / rate
      (Short.MAX_VALUE * (.075 * kotlin.math.sin(t * 173) +
        .102 * kotlin.math.sin(t * 201) + .05 * kotlin.math.sin(t * 739) +
        .035 * kotlin.math.sin(t * 3_333))).toInt().toShort()
    }
    val result = AmbientAcousticClassifier.classify(samples, rate, AmbientContext(calendarBusy = true))
    assertTrue(result.speechDetected)
    assertEquals("music", result.environment)
    assertTrue(result.backgroundDb in 65f..72f)
    val measured = AmbientVolumeController().decide(result.sustainedDb, 1, minVolume = 1, maxVolume = 7)
    assertTrue(measured.targetVolume >= 5)
  }

  @Test
  fun acousticAdjustmentWaitsForVisibleCountdownAndFourSeconds() {
    var elapsed = 100L
    var payload: Map<*, *>? = null
    val countdown = AmbientRingerCountdown({ payload = it["proposal"] as? Map<*, *> }, { elapsed }, { elapsed + 10_000 })
    val change = AmbientVolumeDecision(30f, 7, 2, true, "ambient_curve")
    var writes = 0
    fun sample() = countdown.sample(change, 7) { from, to, showPanel ->
      assertEquals(7, from)
      assertEquals(2, to)
      assertTrue(showPanel)
      writes++
      true
    }
    assertFalse(sample().changed)
    countdown.setAvailable(true)
    repeat(2) {
      assertFalse(sample().changed)
      elapsed += 1_000
    }
    val id = payload?.get("id") as Int
    repeat(5) {
      assertFalse(sample().changed)
      elapsed += 1_000
    }
    countdown.shown(id)
    repeat(4) {
      assertFalse(sample().changed)
      elapsed += 1_000
    }
    assertTrue(sample().changed)
    assertEquals(1, writes)
    assertEquals(null, payload)
  }

  @Test
  fun cancelSuppressesTheSameChangeAndBackgroundingWithdrawsTheNextProposal() {
    var id: Int? = null
    var elapsed = 100L
    val countdown = AmbientRingerCountdown({
      id = (it["proposal"] as? Map<*, *>)?.get("id") as? Int
    }, { elapsed }, { elapsed })
    val change = AmbientVolumeDecision(90f, 2, 7, true, "ambient_curve")
    fun sample(candidate: AmbientVolumeDecision = change) =
      countdown.sample(candidate, 7) { _, _, _ -> error("Ringer must not change") }
    countdown.setAvailable(true)
    sample()
    elapsed += 1_000
    sample()
    val first = requireNotNull(id)
    countdown.shown(first)
    countdown.cancel(first)
    countdown.setAvailable(false)
    elapsed += 10_000
    assertEquals("countdown_canceled", sample().reason)
    assertEquals(null, id)
    countdown.setAvailable(true)
    sample(change.copy(targetVolume = 2, changed = false))
    sample()
    elapsed += 1_000
    sample()
    val second = requireNotNull(id)
    assertTrue(first != second)
    countdown.shown(second)
    countdown.setAvailable(false)
    elapsed += 4_000
    assertEquals("waiting_for_stable_noise", sample().reason)
    assertEquals(null, id)
  }

  @Test
  fun countdownKeepsItsDeadlineWhenNoiseStillSupportsASmallerChange() {
    var elapsed = 100L
    var proposal: Map<*, *>? = null
    val countdown = AmbientRingerCountdown({ proposal = it["proposal"] as? Map<*, *> }, { elapsed }, { elapsed })
    val louder = AmbientVolumeDecision(70f, 1, 6, true, "ambient_curve")
    val softer = louder.copy(inputDb = 65f, targetVolume = 5)
    val writes = mutableListOf<Int>()
    fun sample(decision: AmbientVolumeDecision) = countdown.sample(decision, 7) { _, target, _ ->
      writes.add(target)
      true
    }
    countdown.setAvailable(true)
    sample(louder)
    elapsed += 1_000
    sample(louder)
    val id = proposal?.get("id") as Int
    countdown.shown(id)
    repeat(3) {
      elapsed += 1_000
      assertFalse(sample(louder).changed)
    }
    elapsed += 999
    assertFalse(sample(softer).changed)
    assertEquals(id, proposal?.get("id"))
    assertEquals(5, proposal?.get("to"))
    elapsed++
    assertTrue(sample(louder).changed)
    assertEquals(listOf(5), writes)
  }

  @Test
  fun onlyNoiseOutsideTheTenDbBandForFiveSecondsCanRaiseAndLowerTheRinger() {
    var elapsed = 100L
    var id: Int? = null
    val controller = AmbientVolumeController()
    val countdown = AmbientRingerCountdown({
      id = (it["proposal"] as? Map<*, *>)?.get("id") as? Int
    }, { elapsed }, { elapsed })
    var current = 4
    fun observe(db: Float) = countdown.sample(controller.decide(db, current, 1, 7), 7) { _, target, _ ->
      current = target
      true
    }
    fun holdThenApply(db: Float) {
      assertFalse(observe(db).changed)
      elapsed += 1_000
      assertFalse(observe(db).changed)
      countdown.shown(requireNotNull(id))
      repeat(3) {
        elapsed += 1_000
        assertFalse(observe(db).changed)
      }
      elapsed += 999
      assertFalse(observe(db).changed)
      elapsed++
      assertTrue(observe(db).changed)
    }

    countdown.setAvailable(true)
    assertEquals("within_hysteresis", observe(67f).reason)
    elapsed += 1_000
    assertEquals("within_hysteresis", observe(49f).reason)
    elapsed += 1_000
    assertFalse(observe(75f).changed)
    elapsed += 1_000
    assertFalse(observe(58f).changed)
    assertEquals(null, id)
    elapsed += 1_000
    holdThenApply(70f)
    assertEquals(6, current)
    elapsed += 1_000
    holdThenApply(40f)
    assertEquals(1, current)
  }

  @Test
  fun backgroundChangesWaitFiveSecondsWithoutShowingAnyCountdownOrSystemPanel() {
    var elapsed = 100L
    val countdown = AmbientRingerCountdown({ error("Countdown must stay hidden") }, { elapsed }, { elapsed })
    val louder = AmbientVolumeDecision(70f, 1, 6, true, "ambient_curve")
    var writes = 0
    fun sample() = countdown.sample(louder, 7) { _, target, showPanel ->
      assertEquals(6, target)
      assertFalse(showPanel)
      writes++
      true
    }
    repeat(5) {
      assertFalse(sample().changed)
      elapsed += 1_000
    }
    assertTrue(sample().changed)
    assertEquals(1, writes)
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
  fun continuousSpeechShowsItsLevelWithoutCallingTheRoomQuiet() {
    val samples = ShortArray(16_000) { index ->
      (Short.MAX_VALUE * 0.20 * kotlin.math.sin(2.0 * Math.PI * 180.0 * index / 16_000.0)).toInt().toShort()
    }

    val result = AmbientAcousticClassifier.classify(samples, 16_000)

    assertTrue(result.speechDetected)
    assertEquals("conversation", result.environment)
    assertTrue(result.backgroundDb < 42f)
    assertTrue(result.sustainedDb >= 50f)
    assertEquals("speech_background_unavailable", result.reason)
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
  fun aLoudBackgroundCanRaiseTheRingerEvenWithIntermittentSpeech() {
    val rate = 16_000
    val random = java.util.Random(11L)
    val samples = ShortArray(rate / 2) { i ->
      val voice = if (i < rate / 5) 0.3 * kotlin.math.sin(2 * Math.PI * i * 180 / rate) else 0.0
      ((random.nextGaussian() * 0.14 + voice) * Short.MAX_VALUE).toInt().coerceIn(-32768, 32767).toShort()
    }
    val result = AmbientAcousticClassifier.classify(samples, rate, AmbientContext(calendarBusy = true))
    assertTrue(result.speechDetected)
    assertTrue(result.backgroundDb >= 68f)
    val measured = AmbientVolumeController().decide(result.sustainedDb, 1, minVolume = 1, maxVolume = 7)
    assertTrue(measured.changed)
  }

  @Test
  fun aSpeechLikeSteadySoundStillSupportsARingerIncrease() {
    val samples = ShortArray(8_000) { i ->
      (Short.MAX_VALUE * 0.06 * kotlin.math.sin(2 * Math.PI * 183 * i / 16_000)).toInt().toShort()
    }
    val result = AmbientAcousticClassifier.classify(samples, 16_000, AmbientContext(calendarBusy = true))
    assertEquals("speech_masked_in_protected_context", result.reason)
    assertTrue(result.sustainedDb in 60f..66f)
    val decision = AmbientVolumeController().decide(result.sustainedDb, 1, minVolume = 1, maxVolume = 7)
    assertTrue(decision.changed)
    assertTrue(decision.targetVolume > 1)
  }
}

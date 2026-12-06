package app.attune.attunenative.ambient

import kotlin.math.roundToInt

data class AmbientVolumeConfig(
  val quietDb: Float = 38f,
  val loudDb: Float = 78f,
  /** Compatibility defaults for callers that do not have an AudioManager range. */
  val minVolume: Int = 2,
  val maxVolume: Int = 12,
  val hysteresisDb: Float = 3f,
  val enabled: Boolean = true
)

enum class AmbientRingerMode {
  NORMAL,
  SILENT,
  VIBRATE,
  UNKNOWN
}

data class AmbientStatus(
  val running: Boolean,
  val db: Float?,
  val environment: String?,
  val source: String?,
  val confidence: Float?,
  val error: String?
)

object AmbientStatusFactory {
  fun unavailable(reason: String): AmbientStatus = AmbientStatus(
    running = false,
    db = null,
    environment = null,
    source = null,
    confidence = null,
    error = reason
  )
}

data class AmbientVolumeDecision(
  val inputDb: Float,
  val previousVolume: Int,
  val targetVolume: Int,
  val changed: Boolean,
  val reason: String
) {
  fun toMap(): Map<String, Any?> = mapOf(
    "db" to inputDb,
    "previousVolume" to previousVolume,
    "targetVolume" to targetVolume,
    "changed" to changed,
    "reason" to reason
  )
}

object AmbientVolumePolicy {
  /** Speech in a protected context never gets to the AudioManager write boundary. */
  fun protectSpeech(
    measured: AmbientVolumeDecision,
    classification: AmbientClassification,
    currentVolume: Int
  ): AmbientVolumeDecision = if (!classification.backgroundObservable) {
    measured.copy(targetVolume = currentVolume, changed = false, reason = "background_unobservable")
  } else if (classification.speechDetected && classification.protectedContext) {
    measured.copy(targetVolume = currentVolume, changed = false, reason = "protected_context_speech")
  } else {
    measured
  }
}

/** Confirm the same target across independent microphone captures before writing the ringer. */
class AmbientVolumeConfirmation {
  private var pending: Pair<Int, Int>? = null

  fun confirm(decision: AmbientVolumeDecision): AmbientVolumeDecision {
    val target = decision.previousVolume to decision.targetVolume
    val confirmed = decision.changed && pending == target
    pending = if (decision.changed && !confirmed) target else null
    return if (decision.changed && !confirmed) {
      decision.copy(targetVolume = decision.previousVolume, changed = false, reason = "awaiting_noise_confirmation")
    } else {
      decision
    }
  }
}

class AmbientVolumeController(private val config: AmbientVolumeConfig = AmbientVolumeConfig()) {
  fun decide(db: Float, currentVolume: Int, headphonesConnected: Boolean): AmbientVolumeDecision =
    decide(
      db = db,
      currentVolume = currentVolume,
      minVolume = config.minVolume,
      maxVolume = config.maxVolume,
      headphonesConnected = headphonesConnected
    )

  fun decide(
    db: Float,
    currentVolume: Int,
    minVolume: Int = config.minVolume,
    maxVolume: Int = config.maxVolume,
    headphonesConnected: Boolean = false,
    ringerMode: AmbientRingerMode = AmbientRingerMode.NORMAL
  ): AmbientVolumeDecision {
    val boundedCurrent = currentVolume.coerceIn(minVolume.coerceAtMost(maxVolume), maxVolume.coerceAtLeast(minVolume))
    if (minVolume > maxVolume) {
      return AmbientVolumeDecision(db, boundedCurrent, boundedCurrent, false, "invalid_volume_range")
    }
    if (!config.enabled) return AmbientVolumeDecision(db, boundedCurrent, boundedCurrent, false, "disabled")
    if (ringerMode != AmbientRingerMode.NORMAL) {
      val reason = when (ringerMode) {
        AmbientRingerMode.SILENT -> "ringer_mode_silent"
        AmbientRingerMode.VIBRATE -> "ringer_mode_vibrate"
        AmbientRingerMode.UNKNOWN -> "ringer_mode_unknown"
        AmbientRingerMode.NORMAL -> error("unreachable")
      }
      return AmbientVolumeDecision(db, boundedCurrent, boundedCurrent, false, reason)
    }
    if (headphonesConnected) return AmbientVolumeDecision(db, boundedCurrent, boundedCurrent, false, "headphones_connected")
    if (!db.isFinite()) return AmbientVolumeDecision(db, boundedCurrent, boundedCurrent, false, "invalid_db")
    if (minVolume == maxVolume) return AmbientVolumeDecision(db, boundedCurrent, minVolume, false, "single_volume_step")
    if (config.loudDb <= config.quietDb || config.hysteresisDb < 0f) {
      return AmbientVolumeDecision(db, boundedCurrent, boundedCurrent, false, "invalid_curve")
    }

    val desired = ((db - config.quietDb) / (config.loudDb - config.quietDb) *
      (maxVolume - minVolume) + minVolume).roundToInt()
      .coerceIn(minVolume, maxVolume)
    val deltaDb = db - dbForVolume(boundedCurrent, minVolume, maxVolume)
    val halfStepDb = (config.loudDb - config.quietDb) / (2f * (maxVolume - minVolume))
    if (currentVolume == boundedCurrent && kotlin.math.abs(deltaDb) < halfStepDb + config.hysteresisDb) {
      return AmbientVolumeDecision(db, boundedCurrent, boundedCurrent, false, "within_hysteresis")
    }
    return AmbientVolumeDecision(db, currentVolume, desired, desired != currentVolume, "ambient_curve")
  }

  private fun dbForVolume(volume: Int, minVolume: Int, maxVolume: Int): Float {
    val ratio = (volume - minVolume).toFloat() / (maxVolume - minVolume).coerceAtLeast(1)
    return config.quietDb + ratio * (config.loudDb - config.quietDb)
  }
}

object DecibelMeter {
  /** Converts a PCM16 window to a relative level with an optional offset. */
  fun pcm16ToDb(samples: ShortArray, calibrationOffsetDb: Float = 90f): Float {
    if (samples.isEmpty()) return Float.NaN
    var sumSquares = 0.0
    samples.forEach { sample ->
      val normalized = sample.toDouble() / Short.MAX_VALUE
      sumSquares += normalized * normalized
    }
    val rms = kotlin.math.sqrt(sumSquares / samples.size).coerceAtLeast(1e-7)
    return (20.0 * kotlin.math.log10(rms) + calibrationOffsetDb).toFloat()
  }
}

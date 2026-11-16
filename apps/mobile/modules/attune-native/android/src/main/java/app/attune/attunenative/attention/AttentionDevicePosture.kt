package app.attune.attunenative.attention

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

enum class AttentionDevicePosture(val key: String) {
  UNKNOWN("unknown"), FACE_UP("face_up"), FACE_DOWN("face_down"), UPRIGHT("upright"), TILTED("tilted")
}

internal data class AttentionPostureEvidence(
  val posture: AttentionDevicePosture = AttentionDevicePosture.UNKNOWN,
  val sampledAtElapsedMs: Long = 0L,
  val reliable: Boolean = false,
  val tiltDegrees: Float? = null,
  val source: String = "unavailable"
)

/** Android's +Z points out of the screen, independent of portrait/landscape display rotation.
 * These are physical orientations, never a claim that the phone is held or being read.
 */
internal class AttentionDevicePostureEstimator {
  private var at = -1L
  private var source = "unavailable"
  private var stable = AttentionDevicePosture.UNKNOWN
  private var candidate = AttentionDevicePosture.UNKNOWN
  private var candidateSince = -1L
  private var tilt: Float? = null

  fun reset() {
    at = -1L
    source = "unavailable"
    stable = AttentionDevicePosture.UNKNOWN
    candidate = AttentionDevicePosture.UNKNOWN
    candidateSince = -1L
    tilt = null
  }

  /** Contradicting real evidence withdraws both the label and its dwell history.
   * Keep a monotonic barrier so an older gravity batch cannot backdate recovery.
   */
  fun invalidate(atElapsedMs: Long) {
    if (atElapsedMs < 0L || atElapsedMs < at) return
    at = atElapsedMs
    stable = AttentionDevicePosture.UNKNOWN
    candidate = AttentionDevicePosture.UNKNOWN
    candidateSince = -1L
    tilt = null
  }

  fun observe(atElapsedMs: Long, x: Float, y: Float, z: Float, gravitySource: String) {
    if (atElapsedMs < 0L || atElapsedMs < at || (atElapsedMs == at && candidateSince >= 0L) ||
      !x.isFinite() || !y.isFinite() || !z.isFinite()) return
    if (at >= 0L && (atElapsedMs - at > AttentionMotionReducer.FRESHNESS_MS || source != gravitySource)) reset()
    at = atElapsedMs
    source = gravitySource
    val magnitude = sqrt(x.toDouble() * x + y.toDouble() * y + z.toDouble() * z)
    // Free fall, strong acceleration and a filter crossing zero during a flip are not gravity evidence.
    if (magnitude !in 8.0..12.0) {
      stable = AttentionDevicePosture.UNKNOWN
      candidate = AttentionDevicePosture.UNKNOWN
      candidateSince = -1L
      tilt = null
      return
    }
    val normal = (z / magnitude).coerceIn(-1.0, 1.0)
    tilt = Math.toDegrees(acos(normal)).toFloat() // 0 face-up, 90 upright, 180 face-down.
    val retained = when (stable) {
      AttentionDevicePosture.FACE_UP -> normal >= FLAT_EXIT
      AttentionDevicePosture.FACE_DOWN -> normal <= -FLAT_EXIT
      AttentionDevicePosture.UPRIGHT -> abs(normal) <= UPRIGHT_EXIT
      AttentionDevicePosture.TILTED -> abs(normal) in UPRIGHT_ENTER..FLAT_ENTER
      AttentionDevicePosture.UNKNOWN -> false
    }
    if (retained) {
      candidate = stable
      candidateSince = atElapsedMs
      return
    }
    // Do not keep a face-down label during a lift while waiting for the next posture to settle.
    stable = AttentionDevicePosture.UNKNOWN
    val next = when {
      normal >= FLAT_ENTER -> AttentionDevicePosture.FACE_UP
      normal <= -FLAT_ENTER -> AttentionDevicePosture.FACE_DOWN
      abs(normal) <= UPRIGHT_ENTER -> AttentionDevicePosture.UPRIGHT
      else -> AttentionDevicePosture.TILTED
    }
    if (candidate != next) {
      candidate = next
      candidateSince = atElapsedMs
    }
    val dwell = if (next == AttentionDevicePosture.FACE_DOWN) FACE_DOWN_DWELL_MS else POSTURE_DWELL_MS
    if (candidateSince >= 0L && atElapsedMs - candidateSince >= dwell) stable = next
  }

  fun snapshot(nowElapsedMs: Long): AttentionPostureEvidence {
    val fresh = at >= 0L && nowElapsedMs >= at && nowElapsedMs - at <= AttentionMotionReducer.FRESHNESS_MS
    return AttentionPostureEvidence(
      posture = if (fresh) stable else AttentionDevicePosture.UNKNOWN,
      sampledAtElapsedMs = at.coerceAtLeast(0L),
      reliable = fresh && stable != AttentionDevicePosture.UNKNOWN,
      tiltDegrees = if (fresh) tilt else null,
      source = if (fresh) source else "unavailable"
    )
  }

  companion object {
    private const val FLAT_ENTER = 0.9063078 // cos(25 degrees)
    private const val FLAT_EXIT = 0.8191520 // cos(35 degrees)
    private const val UPRIGHT_ENTER = 0.3420202 // sin(20 degrees)
    private const val UPRIGHT_EXIT = 0.4694716 // sin(28 degrees)
    const val POSTURE_DWELL_MS = 800L
    const val FACE_DOWN_DWELL_MS = 1_200L
  }
}

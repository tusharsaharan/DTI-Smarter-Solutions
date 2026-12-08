package app.attune.attunenative.attention

import kotlin.math.exp
import kotlin.math.sqrt

/** Reduced device motion only. These signals cannot determine where somebody is looking. */
data class AttentionMotionSnapshot(
  val screenOn: Boolean = true,
  val sampledAtElapsedMs: Long = 0L,
  val reliable: Boolean = false,
  val fresh: Boolean = false,
  val faceDown: Boolean = false,
  val proximityNear: Boolean = false,
  val still: Boolean = false,
  val moving: Boolean = false,
  // Legacy API: upright/tilted orientation, NOT proof of being held.
  val heldOrientation: Boolean = false,
  val faceUp: Boolean = false,
  val posture: AttentionDevicePosture = AttentionDevicePosture.UNKNOWN,
  val postureReliable: Boolean = false,
  val postureSampledAtElapsedMs: Long = 0L,
  val tiltDegrees: Float? = null,
  val gravitySource: String = "unavailable",
  val gyroscopeFresh: Boolean = false,
  val proximityKnown: Boolean = false,
  val gyroscopeSampledAtElapsedMs: Long = -1L,
  internal val accelerometerMoving: Boolean = moving && !gyroscopeFresh,
  internal val gyroscopeMoving: Boolean = moving && gyroscopeFresh,
  val pocketLikely: Boolean = false
) {
  /** Expire derived labels together with their evidence, including camera-side consumers. */
  fun atTime(nowElapsedMs: Long): AttentionMotionSnapshot {
    val current = screenOn && fresh && nowElapsedMs >= sampledAtElapsedMs &&
      nowElapsedMs - sampledAtElapsedMs <= AttentionMotionReducer.FRESHNESS_MS
    if (!current) return AttentionMotionSnapshot(screenOn = screenOn, sampledAtElapsedMs = sampledAtElapsedMs)
    val postureCurrent = postureReliable && nowElapsedMs >= postureSampledAtElapsedMs &&
      nowElapsedMs - postureSampledAtElapsedMs <= AttentionMotionReducer.FRESHNESS_MS
    val gyroCurrent = gyroscopeFresh && gyroscopeSampledAtElapsedMs >= 0L &&
      nowElapsedMs >= gyroscopeSampledAtElapsedMs &&
      nowElapsedMs - gyroscopeSampledAtElapsedMs <= AttentionMotionReducer.FRESHNESS_MS
    // Expiry alone cannot establish stillness or a new face-down claim; wait for a new reduction.
    val stillCurrent = still && (!gyroscopeFresh || gyroCurrent)
    val result = copy(
      gyroscopeFresh = gyroCurrent,
      moving = accelerometerMoving || (gyroCurrent && gyroscopeMoving),
      still = stillCurrent,
      faceDown = faceDown && stillCurrent && postureCurrent
    )
    return if (postureCurrent) result else result.copy(
      faceUp = false, heldOrientation = false, posture = AttentionDevicePosture.UNKNOWN,
      postureReliable = false, tiltDegrees = null, gravitySource = "unavailable"
    )
  }

  fun toMap(): Map<String, Any?> = mapOf(
    "screenOn" to screenOn,
    "sampledAtElapsedMs" to sampledAtElapsedMs,
    "reliable" to reliable,
    "fresh" to fresh,
    "faceDown" to faceDown,
    "proximityNear" to proximityNear,
    "still" to still,
    "moving" to moving,
    "heldOrientation" to heldOrientation,
    "faceUp" to faceUp,
    "posture" to posture.key,
    "postureReliable" to postureReliable,
    "postureSampledAtElapsedMs" to postureSampledAtElapsedMs,
    "tiltDegrees" to tiltDegrees,
    "gravitySource" to gravitySource,
    "gyroscopeFresh" to gyroscopeFresh,
    "gyroscopeSampledAtElapsedMs" to gyroscopeSampledAtElapsedMs.takeIf { it >= 0L },
    "proximityKnown" to proximityKnown,
    "pocketLikely" to pocketLikely,
    "limitation" to "motion_estimate_not_gaze"
  )
}

/** Bounded time buckets, not a sample-count window: Android's requested rate is only a hint.
 * Raw vectors exist only in this in-memory reducer. Timestamps use elapsedRealtime, never wall time.
 */
class AttentionMotionReducer {
  private data class Acceleration(
    val bucket: Long, val firstAt: Long, var at: Long,
    var x: Double = 0.0, var y: Double = 0.0, var z: Double = 0.0,
    var squared: Double = 0.0, var count: Int = 0
  ) {
    fun add(time: Long, vx: Float, vy: Float, vz: Float) {
      at = time
      x += vx; y += vy; z += vz
      squared += vx.toDouble() * vx + vy.toDouble() * vy + vz.toDouble() * vz
      count++
    }
  }
  private data class Gravity(val at: Long, val x: Float, val y: Float, val z: Float)
  private val acceleration = ArrayDeque<Acceleration>()
  private val posture = AttentionDevicePostureEstimator()
  private val rotationPosture = AttentionDevicePostureEstimator()
  private var filteredGravity: Gravity? = null
  private var latestAcceleration: Gravity? = null
  private var nativeGravity: Gravity? = null
  private var gyroAt = -1L
  private var rotationRate = 0f
  private var nearSince: Long? = null
  private var proximityAt = -1L
  private var lightAt = -1L
  private var darkSince: Long? = null

  fun reset() {
    resetMotion()
    rotationPosture.reset()
    invalidateProximity()
    lightAt = -1L
    darkSince = null
  }

  /** A primary sensor gap/failure is not a new proximity registration session. */
  fun resetMotion() {
    invalidateAccelerometer()
    invalidateGyroscope()
  }

  /** Withdraw primary posture without discarding the fused rotation stream. */
  fun invalidateAccelerometer() {
    acceleration.clear()
    filteredGravity = null
    latestAcceleration = null
    nativeGravity = null
    posture.reset()
  }

  fun rotationVectorGravity(atElapsedMs: Long, x: Float, y: Float, z: Float) {
    rotationPosture.observe(atElapsedMs, x, y, z, "android_game_rotation")
  }

  fun accelerometer(atElapsedMs: Long, x: Float, y: Float, z: Float) {
    if (atElapsedMs < 0L || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
    val last = acceleration.lastOrNull()
    if (last != null && atElapsedMs <= last.at) return
    if (last != null && atElapsedMs - last.at > FRESHNESS_MS) resetMotion()
    val bucket = atElapsedMs / BUCKET_MS
    val summary = acceleration.lastOrNull()?.takeIf { it.bucket == bucket }
      ?: Acceleration(bucket, atElapsedMs, atElapsedMs).also { acceleration.addLast(it) }
    summary.add(atElapsedMs, x, y, z)
    while ((acceleration.firstOrNull()?.at ?: atElapsedMs) < atElapsedMs - WINDOW_MS) {
      acceleration.removeFirst()
    }
    val prior = filteredGravity
    // Rate-independent low-pass filter, initialized from the first sample rather than zero.
    val alpha = prior?.let { exp(-(atElapsedMs - it.at).toDouble() / GRAVITY_TIME_CONSTANT_MS).toFloat() } ?: 0f
    val filtered = Gravity(atElapsedMs,
      alpha * (prior?.x ?: x) + (1f - alpha) * x,
      alpha * (prior?.y ?: y) + (1f - alpha) * y,
      alpha * (prior?.z ?: z) + (1f - alpha) * z)
    filteredGravity = filtered
    latestAcceleration = Gravity(atElapsedMs, x, y, z)
    updatePosture(atElapsedMs)
  }

  fun gravity(atElapsedMs: Long, x: Float, y: Float, z: Float) {
    if (atElapsedMs < 0L || atElapsedMs <= (nativeGravity?.at ?: -1L) || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
    nativeGravity = Gravity(atElapsedMs, x, y, z)
    updatePosture(atElapsedMs)
  }

  private fun updatePosture(atElapsedMs: Long) {
    val raw = latestAcceleration ?: return
    val filtered = filteredGravity ?: return
    val evidenceAt = maxOf(atElapsedMs, raw.at)
    val native = nativeGravity?.takeIf { evidenceAt >= it.at && evidenceAt - it.at <= FRESHNESS_MS }
    val selected = native ?: filtered
    // A fresh native gravity vector agreeing with raw acceleration need not wait for our LP filter.
    if (!vectorsAgree(selected, raw)) {
      // Do this for every real observation, not only published snapshots, so brief flips count.
      posture.invalidate(evidenceAt)
      return
    }
    posture.observe(selected.at, selected.x, selected.y, selected.z,
      if (native != null) "android_gravity" else "accelerometer_low_pass")
  }

  private fun vectorsAgree(first: Gravity, second: Gravity): Boolean {
    val firstLength = sqrt(first.x.toDouble() * first.x + first.y.toDouble() * first.y + first.z.toDouble() * first.z)
    val secondLength = sqrt(second.x.toDouble() * second.x + second.y.toDouble() * second.y + second.z.toDouble() * second.z)
    return firstLength in 8.0..12.0 && secondLength in 8.0..12.0 &&
      (first.x.toDouble() * second.x + first.y.toDouble() * second.y + first.z.toDouble() * second.z) /
      (firstLength * secondLength) >= 0.8191520
  }

  fun invalidateGravity() {
    if (nativeGravity != null) {
      nativeGravity = null
      posture.reset()
    }
  }

  fun invalidateGyroscope() {
    gyroAt = -1L
    rotationRate = 0f
  }

  fun invalidateProximity() {
    proximityAt = -1L
    nearSince = null
  }

  fun gyroscope(atElapsedMs: Long, x: Float, y: Float, z: Float) {
    if (atElapsedMs < 0L || atElapsedMs <= gyroAt || !x.isFinite() || !y.isFinite() || !z.isFinite()) return
    gyroAt = atElapsedMs
    rotationRate = sqrt(x * x + y * y + z * z)
  }

  fun proximity(atElapsedMs: Long, near: Boolean) {
    if (atElapsedMs < 0L || atElapsedMs <= proximityAt) return
    updateProximity(atElapsedMs, near)
  }

  /** Source gate already validates raw ordering; two distinct changes may share a receipt ms. */
  internal fun proximityReceipt(atElapsedMs: Long, near: Boolean) {
    if (atElapsedMs < 0L || atElapsedMs < proximityAt) return
    updateProximity(atElapsedMs, near)
  }

  private fun updateProximity(atElapsedMs: Long, near: Boolean) {
    // This is an on-change sensor. Retain its value only within this active registration session.
    proximityAt = atElapsedMs
    if (near) {
      if (nearSince == null) nearSince = atElapsedMs
    } else nearSince = null
  }

  internal fun ambientLightReceipt(atElapsedMs: Long, lux: Float) {
    if (atElapsedMs < 0L || atElapsedMs < lightAt || !lux.isFinite() || lux < 0f) return
    lightAt = atElapsedMs
    if (lux >= 12f) darkSince = null
    else if (lux <= 5f && darkSince == null) darkSince = atElapsedMs
  }

  private fun pocketLikely(now: Long): Boolean {
    val near = nearSince ?: return false
    val dark = darkSince ?: return false
    // Both on-change readings must stay asserted through the dwell in this screen-on session.
    return now >= maxOf(proximityAt, lightAt) && now - maxOf(near, dark) >= 1_500L
  }

  fun snapshot(nowElapsedMs: Long, screenOn: Boolean): AttentionMotionSnapshot {
    val last = acceleration.lastOrNull()
    val fresh = last != null && nowElapsedMs >= last.at && nowElapsedMs - last.at <= FRESHNESS_MS
    val reliable = fresh && acceleration.size >= 3 && last!!.at - acceleration.first().firstAt >= STARTUP_MS
    if (!screenOn) return AttentionMotionSnapshot(screenOn = false, sampledAtElapsedMs = last?.at ?: 0L)
    if (!reliable) return rotationSnapshot(nowElapsedMs, last?.at ?: 0L, fresh)
    // Recent movement must not poison stillness for the whole posture/startup window.
    val recent = acceleration.filter { it.at >= last!!.at - MOTION_WINDOW_MS }
    val meanX = recent.map { it.x / it.count }.average()
    val meanY = recent.map { it.y / it.count }.average()
    val meanZ = recent.map { it.z / it.count }.average()
    val variance = (recent.map { it.squared / it.count }.average() -
      meanX * meanX - meanY * meanY - meanZ * meanZ).coerceAtLeast(0.0)
    val gyroFresh = nowElapsedMs >= gyroAt && gyroAt >= 0L && nowElapsedMs - gyroAt <= FRESHNESS_MS
    val still = recent.size >= 2 && variance < 0.16 && (!gyroFresh || rotationRate < 0.12f)
    val orientation = posture.snapshot(nowElapsedMs)
    // A delayed gravity stream must not keep calling a lifted/flipped phone face-down.
    val gravityAgrees = if (orientation.source == "android_gravity") {
      val native = nativeGravity
      val filtered = filteredGravity
      if (native == null || filtered == null) false else {
        val dot = native.x.toDouble() * filtered.x + native.y.toDouble() * filtered.y + native.z.toDouble() * filtered.z
        val lengths = sqrt((native.x.toDouble() * native.x + native.y.toDouble() * native.y + native.z.toDouble() * native.z) *
          (filtered.x.toDouble() * filtered.x + filtered.y.toDouble() * filtered.y + filtered.z.toDouble() * filtered.z))
        lengths > 0.0 && dot / lengths >= 0.8191520 // At most 35 degrees of disagreement.
      }
    } else true
    val selectedGravity = if (orientation.source == "android_gravity") nativeGravity else filteredGravity
    val accelerationAgrees = selectedGravity?.let { gravity ->
      val x = last!!.x / last.count
      val y = last.y / last.count
      val z = last.z / last.count
      val magnitude = sqrt(x * x + y * y + z * z)
      val gravityLength = sqrt(gravity.x.toDouble() * gravity.x + gravity.y.toDouble() * gravity.y + gravity.z.toDouble() * gravity.z)
      magnitude in 8.0..12.0 && gravityLength > 0.0 &&
        (x * gravity.x + y * gravity.y + z * gravity.z) / (magnitude * gravityLength) >= 0.8191520
    } == true
    // Physical posture can be known while translating or rotating about gravity. It is not attention.
    val postureReliable = orientation.reliable && gravityAgrees && accelerationAgrees
    return AttentionMotionSnapshot(
      screenOn = true,
      sampledAtElapsedMs = last!!.at,
      reliable = true,
      fresh = true,
      faceDown = still && postureReliable && orientation.posture == AttentionDevicePosture.FACE_DOWN,
      // Proximity is an on-change sensor; no events while unchanged is normal. Reset on suspend.
      proximityNear = proximityAt >= 0L && nowElapsedMs >= proximityAt &&
        nearSince?.let { nowElapsedMs >= it && nowElapsedMs - it >= 1_000L } == true,
      still = still,
      moving = variance > 0.64 || (gyroFresh && rotationRate > 0.3f),
      heldOrientation = postureReliable && (orientation.posture == AttentionDevicePosture.UPRIGHT ||
        orientation.posture == AttentionDevicePosture.TILTED),
      faceUp = postureReliable && orientation.posture == AttentionDevicePosture.FACE_UP,
      posture = if (postureReliable) orientation.posture else AttentionDevicePosture.UNKNOWN,
      postureReliable = postureReliable,
      postureSampledAtElapsedMs = orientation.sampledAtElapsedMs,
      tiltDegrees = orientation.tiltDegrees,
      gravitySource = orientation.source,
      gyroscopeFresh = gyroFresh,
      gyroscopeSampledAtElapsedMs = gyroAt,
      accelerometerMoving = variance > 0.64,
      gyroscopeMoving = rotationRate > 0.3f,
      proximityKnown = proximityAt >= 0L && nowElapsedMs >= proximityAt,
      pocketLikely = pocketLikely(nowElapsedMs)
    )
  }

  private fun rotationSnapshot(now: Long, lastAccelerationAt: Long, accelerationFresh: Boolean): AttentionMotionSnapshot {
    val orientation = rotationPosture.snapshot(now)
    if (!orientation.reliable) {
      return AttentionMotionSnapshot(sampledAtElapsedMs = lastAccelerationAt, fresh = accelerationFresh)
    }
    val gyroFresh = gyroAt >= 0L && now >= gyroAt && now - gyroAt <= FRESHNESS_MS
    val rotating = gyroFresh && rotationRate > 0.3f
    val proximityKnown = proximityAt >= 0L && now >= proximityAt
    return AttentionMotionSnapshot(
      sampledAtElapsedMs = orientation.sampledAtElapsedMs,
      reliable = true,
      fresh = true,
      // A fused orientation gives tilt. It does not measure translation, stillness or gaze.
      moving = rotating,
      proximityNear = proximityKnown && nearSince?.let { now - it >= 1_000L } == true,
      proximityKnown = proximityKnown,
      heldOrientation = orientation.posture == AttentionDevicePosture.UPRIGHT || orientation.posture == AttentionDevicePosture.TILTED,
      faceUp = orientation.posture == AttentionDevicePosture.FACE_UP,
      posture = orientation.posture,
      postureReliable = true,
      postureSampledAtElapsedMs = orientation.sampledAtElapsedMs,
      tiltDegrees = orientation.tiltDegrees,
      gravitySource = orientation.source,
      gyroscopeFresh = gyroFresh,
      gyroscopeSampledAtElapsedMs = gyroAt,
      gyroscopeMoving = rotating,
      pocketLikely = pocketLikely(now)
    )
  }

  companion object {
    const val FRESHNESS_MS = 2_000L
    private const val STARTUP_MS = 1_200L
    private const val BUCKET_MS = 50L // At most 61 buckets, even with a 200 Hz event stream.
    private const val WINDOW_MS = 3_000L
    private const val MOTION_WINDOW_MS = 800L
    private const val GRAVITY_TIME_CONSTANT_MS = 350.0
  }
}

class SensorAttentionClassifier {
  /** recentInteraction must come from an actual, fresh touch/typing event; motion is not interaction. */
  fun classify(
    snapshot: AttentionMotionSnapshot,
    recentInteraction: Boolean = false,
    usageAccessGranted: Boolean = true,
    foregroundMs: Long = 0L
  ): AttentionClassification {
    if (!snapshot.screenOn) return AttentionClassification(AttentionLabel.NOT_IN_USE, 0.99f, "screen", "screen_off")
    if (!snapshot.reliable || !snapshot.fresh) {
      return AttentionClassification(AttentionLabel.UNKNOWN, 0f, "sensor_fusion", "motion_unavailable_or_stale")
    }
    if (snapshot.pocketLikely) return AttentionClassification(AttentionLabel.PASSIVE, 0.75f, "sensor_fusion", "pocket_or_covered_estimate")
    if (snapshot.faceDown) return AttentionClassification(AttentionLabel.PASSIVE, 0.8f, "sensor_fusion", "face_down_estimate_not_gaze")
    if (snapshot.proximityNear) return AttentionClassification(AttentionLabel.PASSIVE, 0.65f, "sensor_fusion", "covered_screen_estimate_not_gaze")
    if (recentInteraction) return AttentionClassification(AttentionLabel.ATTENDED, 0.45f, "sensor_fusion", "recent_interaction_estimate_not_gaze")
    if (!usageAccessGranted) return AttentionClassification(AttentionLabel.UNKNOWN, 0.15f, "sensor_fusion", "motion_only_usage_access_required")
    // A still phone can be used for reading/video; a moving phone can be carried unseen.
    val reason = when {
      snapshot.moving -> "phone_moving_attention_unknown"
      snapshot.still -> "phone_still_attention_unknown"
      else -> "motion_estimate_not_gaze"
    }
    return AttentionClassification(
      if (foregroundMs > 0L) AttentionLabel.USAGE_ONLY else AttentionLabel.UNKNOWN,
      0.25f, "sensor_fusion", reason
    )
  }
}

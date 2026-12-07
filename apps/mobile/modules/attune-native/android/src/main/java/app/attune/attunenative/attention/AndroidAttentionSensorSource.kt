package app.attune.attunenative.attention

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock

data class AttentionSensorStatus(
  val running: Boolean = false,
  val state: String = "stopped",
  val accelerometerAvailable: Boolean = false,
  val gyroscopeAvailable: Boolean = false,
  val proximityAvailable: Boolean = false,
  val error: String? = null,
  val gravityAvailable: Boolean = false,
  val gameRotationAvailable: Boolean = false,
  val lightAvailable: Boolean = false,
  val accelerometerRegistered: Boolean = false,
  val gyroscopeRegistered: Boolean = false,
  val proximityRegistered: Boolean = false,
  val gravityRegistered: Boolean = false,
  val gameRotationRegistered: Boolean = false,
  val lightRegistered: Boolean = false,
  val accelerometerAccuracy: Int? = null,
  val lastSampleAtElapsedMs: Long = 0L
) {
  fun toMap(): Map<String, Any?> = mapOf(
    "running" to running,
    "state" to state,
    "accelerometerAvailable" to accelerometerAvailable,
    "gyroscopeAvailable" to gyroscopeAvailable,
    "proximityAvailable" to proximityAvailable,
    "gravityAvailable" to gravityAvailable,
    "gameRotationAvailable" to gameRotationAvailable,
    "lightAvailable" to lightAvailable,
    "accelerometerRegistered" to accelerometerRegistered,
    "gyroscopeRegistered" to gyroscopeRegistered,
    "proximityRegistered" to proximityRegistered,
    "gravityRegistered" to gravityRegistered,
    "gameRotationRegistered" to gameRotationRegistered,
    "lightRegistered" to lightRegistered,
    "accelerometerAccuracy" to accelerometerAccuracy,
    "lastSampleAtElapsedMs" to lastSampleAtElapsedMs,
    "error" to error,
    "source" to "sensor_fusion",
    "limitation" to "motion_estimate_not_gaze"
  )
}

object AttentionSensorRuntime {
  @Volatile var status = AttentionSensorStatus()
  @Volatile internal var latest = AttentionMotionSnapshot(reliable = false)

  fun snapshot(nowElapsedMs: Long = SystemClock.elapsedRealtime()): AttentionMotionSnapshot {
    return latest.atTime(nowElapsedMs)
  }
}

/** Registration retry/watchdog policy, driven by the service's existing 1 Hz tick (no extra poller). */
internal class AttentionSensorRegistrationGate {
  private var attemptedAt = -1L
  private var registeredAt = -1L
  private var observedAt = -1L
  private var optionalAttemptedAt = -1L
  private var retryDelayMs = RETRY_MIN_MS

  fun shouldAttempt(nowElapsedMs: Long, screenUsable: Boolean, registered: Boolean): Boolean {
    if (!screenUsable || nowElapsedMs < 0L || nowElapsedMs < attemptedAt) return false
    if (registered) {
      val last = maxOf(registeredAt, observedAt)
      return last >= 0L && nowElapsedMs >= last && nowElapsedMs - last >= STALL_MS &&
        nowElapsedMs - attemptedAt >= retryDelayMs
    }
    return attemptedAt < 0L || nowElapsedMs - attemptedAt >= retryDelayMs
  }

  fun attempted(nowElapsedMs: Long, success: Boolean) {
    val previousAttempt = attemptedAt
    attemptedAt = nowElapsedMs
    registeredAt = if (success) nowElapsedMs else -1L
    observedAt = -1L
    optionalAttemptedAt = nowElapsedMs
    retryDelayMs = if (success || previousAttempt < 0L) RETRY_MIN_MS else (retryDelayMs * 2L).coerceAtMost(RETRY_MAX_MS)
  }

  fun observed(atElapsedMs: Long) {
    if (atElapsedMs >= registeredAt && atElapsedMs > observedAt) observedAt = atElapsedMs
  }

  fun shouldRetryOptional(nowElapsedMs: Long, registrationMissing: Boolean): Boolean =
    registrationMissing && registeredAt >= 0L && nowElapsedMs >= optionalAttemptedAt &&
      nowElapsedMs - optionalAttemptedAt >= RETRY_MAX_MS

  fun optionalAttempted(nowElapsedMs: Long) {
    optionalAttemptedAt = nowElapsedMs
  }

  fun reset() {
    attemptedAt = -1L
    registeredAt = -1L
    observedAt = -1L
    optionalAttemptedAt = -1L
    retryDelayMs = RETRY_MIN_MS
  }

  companion object {
    const val STALL_MS = 5_000L
    private const val RETRY_MIN_MS = 5_000L
    private const val RETRY_MAX_MS = 30_000L
  }
}

/** Reject an old batch before accuracy handling, which must not reset newer good observations. */
internal class AttentionSensorEventGate {
  private var startedAt = -1L
  private val lastAt = mutableMapOf<Int, Long>()
  private val onChangeReceiptAt = mutableMapOf<Int, Long>()

  fun reset(registrationAtElapsedMs: Long = -1L) {
    startedAt = registrationAtElapsedMs
    lastAt.clear()
    onChangeReceiptAt.clear()
  }

  fun accept(type: Int, atElapsedMs: Long, nowElapsedMs: Long): Boolean {
    if (startedAt < 0L || atElapsedMs < startedAt || atElapsedMs > nowElapsedMs ||
      nowElapsedMs - atElapsedMs > AttentionMotionReducer.FRESHNESS_MS ||
      atElapsedMs <= (lastAt[type] ?: -1L)) return false
    lastAt[type] = atElapsedMs
    return true
  }

  /** Android may deliver an on-change sensor's cached current value on registration.
   * Only that first value may predate registration; its dwell begins at receipt, never capture time.
   */
  fun acceptOnChange(type: Int, atElapsedMs: Long, nowElapsedMs: Long): Long? {
    if (startedAt < 0L || nowElapsedMs < startedAt || atElapsedMs < 0L || atElapsedMs > nowElapsedMs) return null
    val previous = lastAt[type]
    if (previous != null && (atElapsedMs <= previous || atElapsedMs < startedAt ||
      nowElapsedMs - atElapsedMs > AttentionMotionReducer.FRESHNESS_MS ||
      nowElapsedMs < (onChangeReceiptAt[type] ?: startedAt))) return null
    lastAt[type] = atElapsedMs
    onChangeReceiptAt[type] = nowElapsedMs
    return nowElapsedMs
  }
}

/** Low-rate sensors need no CAMERA or ACTIVITY_RECOGNITION permission. Raw vectors stay in RAM. */
class AndroidAttentionSensorSource(private val context: Context) : SensorEventListener {
  private val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
  private val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
  private val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
  private val reducer = AttentionMotionReducer()
  private val registration = AttentionSensorRegistrationGate()
  private val events = AttentionSensorEventGate()
  private val rotationMatrix = FloatArray(9)
  private val handler = Handler(Looper.getMainLooper())
  private var active = false
  private var registered = false
  private var receiverRegistered = false
  private var registrationStartedAt = -1L
  private var lastPublishedAt = -1L
  private val receiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
      if (!active) return
      if (intent?.action == Intent.ACTION_SCREEN_OFF) suspendSensors() else updateRegistration()
      refreshSnapshot()
    }
  }

  fun start(): Boolean {
    if (active) {
      refreshSnapshot()
      return AttentionSensorRuntime.status.running
    }
    val accelerometer = sensor(Sensor.TYPE_ACCELEROMETER)
    val gyroscope = sensor(Sensor.TYPE_GYROSCOPE)
    val proximity = sensor(Sensor.TYPE_PROXIMITY)
    val gravity = sensor(Sensor.TYPE_GRAVITY)
    val gameRotation = sensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    AttentionSensorRuntime.status = AttentionSensorStatus(
      running = false,
      state = if (accelerometer != null || gameRotation != null) "starting" else "unavailable",
      accelerometerAvailable = accelerometer != null,
      gyroscopeAvailable = gyroscope != null,
      proximityAvailable = proximity != null,
      gravityAvailable = gravity != null,
      gameRotationAvailable = gameRotation != null,
      lightAvailable = sensor(Sensor.TYPE_LIGHT) != null,
      error = if (accelerometer == null && gameRotation == null) "accelerometer_unavailable" else null
    )
    // Stay active even without a usable sensor so screen status/accounting can still be refreshed.
    active = true
    return runCatching {
      val filter = IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_SCREEN_OFF)
        addAction(Intent.ACTION_USER_PRESENT)
      }
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
      } else {
        @Suppress("DEPRECATION")
        context.registerReceiver(receiver, filter)
      }
      receiverRegistered = true
      refreshSnapshot()
      AttentionSensorRuntime.status.running
    }.getOrElse {
      stop()
      AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(state = "unavailable", error = "sensor_start_failed")
      false
    }
  }

  fun refreshSnapshot(): AttentionMotionSnapshot {
    val screenOn = screenUsable()
    if (!screenOn && registered) suspendSensors()
    // Recover from missed unlock broadcasts, registration rejection, or a stalled sensor HAL.
    updateRegistration()
    // Refresh lock state even when Android sends no sensor events (for example privacy toggles).
    publishSnapshot(SystemClock.elapsedRealtime(), screenOn)
    return AttentionSensorRuntime.snapshot()
  }

  fun stop() {
    active = false
    suspendSensors()
    if (receiverRegistered) runCatching { context.unregisterReceiver(receiver) }
    receiverRegistered = false
    registration.reset()
    AttentionSensorRuntime.latest = AttentionMotionSnapshot(screenOn = screenUsable())
    AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(running = false, state = "stopped")
  }

  override fun onSensorChanged(event: SensorEvent) {
    if (!active || !registered) return
    val now = SystemClock.elapsedRealtime()
    val at = event.timestamp / 1_000_000L
    // Reject queued pre-registration, stale and future events before they can alter a dwell timer.
    val observedAt = if (event.sensor.type == Sensor.TYPE_PROXIMITY || event.sensor.type == Sensor.TYPE_LIGHT) {
      events.acceptOnChange(event.sensor.type, at, now) ?: return
    } else {
      if (!events.accept(event.sensor.type, at, now)) return
      at
    }
    val values = event.values
    when (event.sensor.type) {
      Sensor.TYPE_ACCELEROMETER -> if (values.size >= 3 && values[0].isFinite() && values[1].isFinite() && values[2].isFinite()) {
        updateAccelerometerAccuracy(event.accuracy)
        if (event.accuracy != SensorManager.SENSOR_STATUS_UNRELIABLE) {
          reducer.accelerometer(at, values[0], values[1], values[2])
          registration.observed(at)
        }
      }
      Sensor.TYPE_GAME_ROTATION_VECTOR -> if (rotationVectorIsValid(values)) {
        // Android's matrix maps device coordinates to world coordinates. Its third row is world up in device coordinates.
        SensorManager.getRotationMatrixFromVector(rotationMatrix, values)
        val g = SensorManager.STANDARD_GRAVITY
        reducer.rotationVectorGravity(at, rotationMatrix[6] * g, rotationMatrix[7] * g, rotationMatrix[8] * g)
        registration.observed(at)
      }
      Sensor.TYPE_GRAVITY -> {
        if (event.accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) reducer.invalidateGravity()
        else if (values.size >= 3) reducer.gravity(at, values[0], values[1], values[2])
      }
      Sensor.TYPE_GYROSCOPE -> {
        if (event.accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) reducer.invalidateGyroscope()
        else if (values.size >= 3) reducer.gyroscope(at, values[0], values[1], values[2])
      }
      Sensor.TYPE_PROXIMITY -> {
        if (event.accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) reducer.invalidateProximity()
        else if (values.isNotEmpty() && values[0].isFinite() && values[0] >= 0f) {
          reducer.proximityReceipt(observedAt, values[0] < event.sensor.maximumRange && values[0] < 5f)
        }
      }
      Sensor.TYPE_LIGHT -> if (values.isNotEmpty()) reducer.ambientLightReceipt(observedAt, values[0])
    }
    // Some HALs ignore the 5 Hz hint. Reduce every event, publish at most 10 Hz on this thread.
    if (lastPublishedAt < 0L || now - lastPublishedAt >= 100L) publishSnapshot(now, screenUsable())
  }

  override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
    if (!active || !registered) return
    if (sensor?.type == Sensor.TYPE_ACCELEROMETER) {
      updateAccelerometerAccuracy(accuracy)
    }
    if (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE) {
      // An optional sensor failure must not repeatedly restart accelerometer warm-up.
      when (sensor?.type) {
        Sensor.TYPE_GRAVITY -> reducer.invalidateGravity()
        Sensor.TYPE_GYROSCOPE -> reducer.invalidateGyroscope()
        Sensor.TYPE_PROXIMITY -> reducer.invalidateProximity()
      }
      publishSnapshot(SystemClock.elapsedRealtime(), screenUsable())
    }
  }

  private fun updateAccelerometerAccuracy(accuracy: Int) {
    val status = AttentionSensorRuntime.status
    if (status.accelerometerAccuracy == accuracy) return
    val unreliable = accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE
    if (unreliable) reducer.invalidateAccelerometer()
    AttentionSensorRuntime.status = status.copy(
      accelerometerAccuracy = accuracy,
      error = if (unreliable) "accelerometer_unreliable" else null
    )
  }

  private fun rotationVectorIsValid(values: FloatArray): Boolean {
    val count = minOf(values.size, 4)
    if (count < 3) return false
    var norm = 0f
    for (index in 0 until count) {
      val value = values[index]
      if (!value.isFinite()) return false
      norm += value * value
    }
    // Android may omit w, in which case only the vector part must fit a unit quaternion.
    return if (count == 4) norm in 0.9f..1.1f else norm <= 1.01f
  }

  private fun publishSnapshot(now: Long, screenOn: Boolean) {
    lastPublishedAt = now
    val snapshot = reducer.snapshot(now, screenOn)
    AttentionSensorRuntime.latest = snapshot
    if (registered && screenOn) AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(
      state = when {
        snapshot.gravitySource == "android_game_rotation" -> "rotation_fallback"
        snapshot.reliable -> "running"
        AttentionSensorRuntime.status.accelerometerAccuracy == SensorManager.SENSOR_STATUS_UNRELIABLE -> "unreliable"
        snapshot.fresh -> "starting"
        now - registrationStartedAt < AttentionSensorRegistrationGate.STALL_MS -> "starting"
        else -> "stale"
      },
      lastSampleAtElapsedMs = snapshot.sampledAtElapsedMs,
      error = if (snapshot.reliable) null else AttentionSensorRuntime.status.error
    )
  }

  private fun screenUsable(): Boolean {
    val observed = SystemClock.elapsedRealtime()
    val usable = power?.isInteractive == true && keyguard?.isKeyguardLocked != true
    AttentionScreenRuntime.publish(usable, observed)
    return usable
  }

  private fun updateRegistration() {
    if (!active || !screenUsable()) {
      suspendSensors()
      return
    }
    val now = SystemClock.elapsedRealtime()
    if (!registration.shouldAttempt(now, screenUsable = true, registered = registered)) {
      if (registered) retryOptionalSensors(now)
      return
    }
    if (registered) suspendSensors(resetRetry = false)
    reducer.reset()
    val sensorManager = manager
    val accelerometer = sensor(Sensor.TYPE_ACCELEROMETER)
    val gameRotation = sensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    if (sensorManager == null || (accelerometer == null && gameRotation == null)) {
      registration.attempted(now, success = false)
      AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(
        running = false, state = "unavailable", accelerometerAvailable = accelerometer != null,
        error = "accelerometer_unavailable"
      )
      return
    }
    registrationStartedAt = now
    events.reset(now)
    val accelerationRegistered = accelerometer?.let { register(sensorManager, it) } == true
    val rotationRegistered = gameRotation?.let { register(sensorManager, it) } == true
    registration.attempted(now, accelerationRegistered || rotationRegistered)
    if (!accelerationRegistered && !rotationRegistered) {
      AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(
        running = false, state = "unavailable", accelerometerRegistered = false, error = "sensor_registration_failed"
      )
      return
    }
    registered = true
    val gyroscope = sensor(Sensor.TYPE_GYROSCOPE)
    val proximity = sensor(Sensor.TYPE_PROXIMITY)
    val light = sensor(Sensor.TYPE_LIGHT)
    val gravity = sensor(Sensor.TYPE_GRAVITY)
    val gyroRegistered = gyroscope?.let {
      register(sensorManager, it)
    } ?: false
    val proximityRegistered = proximity?.let {
      register(sensorManager, it)
    } ?: false
    val gravityRegistered = gravity?.let {
      register(sensorManager, it)
    } ?: false
    AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(
      running = true, state = "starting", error = null,
      accelerometerAvailable = accelerometer != null, gyroscopeAvailable = gyroscope != null,
      proximityAvailable = proximity != null, gravityAvailable = gravity != null,
      accelerometerRegistered = accelerationRegistered, gyroscopeRegistered = gyroRegistered,
      proximityRegistered = proximityRegistered, gravityRegistered = gravityRegistered,
      gameRotationRegistered = rotationRegistered,
      lightAvailable = light != null,
      lightRegistered = light?.let { register(sensorManager, it) } == true,
      accelerometerAccuracy = null, lastSampleAtElapsedMs = 0L
    )
  }

  private fun register(sensorManager: SensorManager, sensor: Sensor): Boolean = runCatching {
    sensorManager.registerListener(this, sensor, SAMPLE_PERIOD_US, handler)
  }.getOrDefault(false)

  private fun retryOptionalSensors(now: Long) {
    val status = AttentionSensorRuntime.status
    val missing = (status.accelerometerAvailable && !status.accelerometerRegistered) ||
      (status.gameRotationAvailable && !status.gameRotationRegistered) ||
      (status.lightAvailable && !status.lightRegistered) ||
      (status.gyroscopeAvailable && !status.gyroscopeRegistered) ||
      (status.proximityAvailable && !status.proximityRegistered) ||
      (status.gravityAvailable && !status.gravityRegistered)
    if (!registration.shouldRetryOptional(now, missing)) return
    registration.optionalAttempted(now)
    val sensorManager = manager ?: return
    // Do not restart the accelerometer warm-up to recover a transient optional registration failure.
    val gyro = status.gyroscopeRegistered || sensor(Sensor.TYPE_GYROSCOPE)?.let { register(sensorManager, it) } == true
    val proximity = status.proximityRegistered || sensor(Sensor.TYPE_PROXIMITY)?.let { register(sensorManager, it) } == true
    val gravity = status.gravityRegistered || sensor(Sensor.TYPE_GRAVITY)?.let { register(sensorManager, it) } == true
    val acceleration = status.accelerometerRegistered || sensor(Sensor.TYPE_ACCELEROMETER)?.let { register(sensorManager, it) } == true
    val rotation = status.gameRotationRegistered || sensor(Sensor.TYPE_GAME_ROTATION_VECTOR)?.let { register(sensorManager, it) } == true
    val light = status.lightRegistered || sensor(Sensor.TYPE_LIGHT)?.let { register(sensorManager, it) } == true
    AttentionSensorRuntime.status = status.copy(
      accelerometerRegistered = acceleration, gyroscopeRegistered = gyro,
      proximityRegistered = proximity, gravityRegistered = gravity, gameRotationRegistered = rotation, lightRegistered = light
    )
  }

  private fun sensor(type: Int): Sensor? = runCatching { manager?.getDefaultSensor(type) }.getOrNull()

  private fun suspendSensors(resetRetry: Boolean = true) {
    if (registered) runCatching { manager?.unregisterListener(this) }
    registered = false
    registrationStartedAt = -1L
    lastPublishedAt = -1L
    events.reset()
    if (resetRetry) registration.reset()
    reducer.reset()
    AttentionSensorRuntime.latest = AttentionMotionSnapshot(screenOn = screenUsable())
    AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(
      running = false, accelerometerRegistered = false, gyroscopeRegistered = false,
      proximityRegistered = false, gravityRegistered = false, gameRotationRegistered = false,
      lightRegistered = false,
      state = if (active && resetRetry) "screen_off" else AttentionSensorRuntime.status.state
    )
  }

  companion object {
    private const val SAMPLE_PERIOD_US = 200_000 // 5 Hz, no high-rate permission or wake lock.
  }
}

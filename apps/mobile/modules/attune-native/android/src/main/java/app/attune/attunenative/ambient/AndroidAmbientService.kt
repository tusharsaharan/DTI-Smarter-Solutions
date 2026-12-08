package app.attune.attunenative.ambient

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import app.attune.attunenative.AttuneEventHub
import app.attune.attunenative.context.AndroidContextSnapshotProvider
import app.attune.attunenative.focus.FocusRuntime
import app.attune.attunenative.history.NativeHistoryStore
import java.time.ZoneId

interface SystemVolumeController {
  fun minRingVolume(): Int = 0
  fun currentRingVolume(): Int
  fun maxRingVolume(): Int
  fun headphonesConnected(): Boolean
  fun ringerMode(): AmbientRingerMode = AmbientRingerMode.UNKNOWN
  fun setRingVolume(volume: Int, respectHeadphones: Boolean = true): Boolean
}

class AndroidSystemVolumeController(private val context: Context) : SystemVolumeController {
  private val audio: AudioManager?
    get() = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

  override fun minRingVolume(): Int {
    val manager = audio ?: return 0
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      manager.getStreamMinVolume(AudioManager.STREAM_RING)
    } else {
      0
    }
  }

  override fun currentRingVolume(): Int = audio?.getStreamVolume(AudioManager.STREAM_RING) ?: 0

  override fun maxRingVolume(): Int = audio?.getStreamMaxVolume(AudioManager.STREAM_RING) ?: 0

  override fun headphonesConnected(): Boolean = AndroidContextSnapshotProvider(context).snapshot().headphonesConnected

  override fun ringerMode(): AmbientRingerMode = when (audio?.ringerMode) {
    AudioManager.RINGER_MODE_NORMAL -> AmbientRingerMode.NORMAL
    AudioManager.RINGER_MODE_SILENT -> AmbientRingerMode.SILENT
    AudioManager.RINGER_MODE_VIBRATE -> AmbientRingerMode.VIBRATE
    else -> AmbientRingerMode.UNKNOWN
  }

  override fun setRingVolume(volume: Int, respectHeadphones: Boolean): Boolean {
    return changeRingVolume(volume, respectHeadphones, 0)
  }

  fun setRingVolumeWithPanel(volume: Int, respectHeadphones: Boolean): Boolean =
    changeRingVolume(volume, respectHeadphones, AudioManager.FLAG_SHOW_UI)

  private fun changeRingVolume(volume: Int, respectHeadphones: Boolean, flags: Int): Boolean {
    val manager = audio ?: return false
    if (manager.ringerMode != AudioManager.RINGER_MODE_NORMAL || (respectHeadphones && headphonesConnected())) return false
    val max = manager.getStreamMaxVolume(AudioManager.STREAM_RING)
    val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      manager.getStreamMinVolume(AudioManager.STREAM_RING)
    } else {
      0
    }
    val bounded = volume.coerceIn(min, max)
    return runCatching {
      manager.setStreamVolume(AudioManager.STREAM_RING, bounded, flags)
      manager.getStreamVolume(AudioManager.STREAM_RING) == bounded
    }.getOrDefault(false)
  }
}

data class AmbientUserSettings(
  val minVolumeFraction: Float = 0.15f,
  val maxVolumeFraction: Float = 0.9f,
  val leaveHeadphonesAlone: Boolean = true
) {
  fun toMap(): Map<String, Any?> = mapOf(
    "minVolumeFraction" to minVolumeFraction,
    "maxVolumeFraction" to maxVolumeFraction,
    "leaveHeadphonesAlone" to leaveHeadphonesAlone
  )
}

class AmbientUserSettingsStore(context: Context) {
  private val preferences = context.getSharedPreferences("attune_ambient_settings", Context.MODE_PRIVATE)

  fun read(): AmbientUserSettings = AmbientUserSettings(
    minVolumeFraction = preferences.getFloat("min_volume_fraction", 0.15f).coerceIn(0f, 1f),
    maxVolumeFraction = preferences.getFloat("max_volume_fraction", 0.9f).coerceIn(0f, 1f),
    leaveHeadphonesAlone = preferences.getBoolean("leave_headphones_alone", true)
  ).let { settings ->
    if (settings.maxVolumeFraction >= settings.minVolumeFraction) settings
    else settings.copy(maxVolumeFraction = (settings.minVolumeFraction + 0.05f).coerceAtMost(1f))
  }

  fun write(settings: AmbientUserSettings): Boolean {
    val min = settings.minVolumeFraction.coerceIn(0f, 0.95f)
    val max = settings.maxVolumeFraction.coerceIn(min + 0.05f, 1f)
    return preferences.edit()
      .putFloat("min_volume_fraction", min)
      .putFloat("max_volume_fraction", max)
      .putBoolean("leave_headphones_alone", settings.leaveHeadphonesAlone)
      .commit()
  }

  fun clear(): Boolean = preferences.edit().clear().commit()

  fun contextEnabled(): Boolean = preferences.getBoolean("context_enabled", false)
  fun setContextEnabled(value: Boolean): Boolean = preferences.edit().putBoolean("context_enabled", value).commit()
  fun allowTimetableOnly(): Boolean = preferences.getBoolean("allow_timetable_only", false)
  fun setAllowTimetableOnly(value: Boolean): Boolean = preferences.edit().putBoolean("allow_timetable_only", value).commit()
  fun handledQuietKeys(): Set<String> = preferences.getStringSet("handled_quiet_keys", emptySet()).orEmpty().toSet()
  fun saveHandledQuietKeys(keys: Set<String>) {
    preferences.edit().putStringSet("handled_quiet_keys", keys.toSet()).apply()
  }
}

object AmbientRuntime {
  @Volatile var running: Boolean = false
  @Volatile var lastSample: Map<String, Any?>? = null
  @Volatile var lastDb: Float? = null
  @Volatile var lastDecision: AmbientVolumeDecision? = null
  @Volatile var environment: String? = null
  @Volatile var source: String? = null
  @Volatile var confidence: Float? = null
  @Volatile var lastReason: String? = null
  @Volatile var speechDetected: Boolean = false
  @Volatile var protectedContext: Boolean = false
  @Volatile var error: String? = null

  fun markUnavailable(reason: String) {
    val status = AmbientStatusFactory.unavailable(reason)
    running = status.running
    lastSample = null
    lastDb = status.db
    lastDecision = null
    environment = status.environment
    source = status.source
    confidence = status.confidence
    lastReason = null
    speechDetected = false
    protectedContext = false
    error = status.error
  }
}

class AmbientSampler(
  private val context: Context,
  private val volumeController: SystemVolumeController = AndroidSystemVolumeController(context),
  private val decisionController: AmbientVolumeController = AmbientVolumeController()
) {
  private val historyStore by lazy { NativeHistoryStore(context.filesDir.resolve("attune_history.json")) }
  private val sampleRate = 16_000
  private val recorderLock = Any()
  private val settingsStore = AmbientUserSettingsStore(context)
  private val profileStore = VolumeProfileStore(context)
  private val contextProvider = AndroidContextSnapshotProvider(context)
  @Volatile private var stopRequested = false
  private var lastSavedAt: Long? = null

  fun hasMicrophonePermission(): Boolean =
    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

  fun shouldStopSampling(): Boolean = stopRequested

  fun sampleOnce(): AmbientVolumeDecision? = synchronized(recorderLock) {
    if (stopRequested) return@synchronized null
    if (!hasMicrophonePermission()) {
      AmbientRuntime.markUnavailable("microphone_permission_required")
      stopRequested = true
      return@synchronized null
    }
    val minBuffer = AudioRecord.getMinBufferSize(
      sampleRate,
      AudioFormat.CHANNEL_IN_MONO,
      AudioFormat.ENCODING_PCM_16BIT
    )
    if (minBuffer <= 0) {
      samplingFailed("audio_record_unavailable")
      stopRequested = minBuffer == AudioRecord.ERROR_BAD_VALUE
      return@synchronized null
    }
    // Keep the one-second privacy boundary explicit. The buffer is released after classification.
    val buffer = ShortArray(sampleRate / 2)
    val localRecorder = runCatching {
      AudioRecord(
        MediaRecorder.AudioSource.MIC,
        sampleRate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        maxOf(buffer.size * 2, minBuffer)
      )
    }.getOrElse {
      samplingFailed("audio_record_create_failed")
      return@synchronized null
    }
    try {
      val read = try {
        localRecorder.startRecording()
        localRecorder.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
      } finally {
        runCatching { localRecorder.stop() }
        runCatching { localRecorder.release() }
      }
      if (stopRequested) return@synchronized null
      if (read < sampleRate / 4) {
        samplingFailed("audio_sample_empty")
        return@synchronized null
      }
      val contextSnapshot = contextProvider.snapshot()
      val focusActive = runCatching {
        FocusRuntime.get(context).status()["ownsDnd"] == true
      }.getOrDefault(false)
      val classification = AmbientAcousticClassifier.classify(
        samples = if (read == buffer.size) buffer else buffer.copyOf(read),
        sampleRate = sampleRate,
        context = AmbientContext(
          calendarBusy = contextSnapshot.calendarBusy,
          focusActive = focusActive,
          foregroundPackage = contextSnapshot.foregroundPackage
        )
      )
      // Scene classification can mistake music for speech. Adapt to the measured floor of the
      // current sound, then let the five-second gate reject brief increases.
      val db = classification.sustainedDb
      if (!db.isFinite()) {
        samplingFailed("audio_signal_unclassifiable")
        return@synchronized null
      }
      val settings = settingsStore.read()
      val deviceMin = volumeController.minRingVolume()
      val deviceMax = volumeController.maxRingVolume()
      val permittedSteps = resolveRingerSteps(deviceMin, deviceMax, settings.minVolumeFraction, settings.maxVolumeFraction)
      val headphonesConnected = volumeController.headphonesConnected()
      val current = volumeController.currentRingVolume()
      val measuredDecision = decisionController.decide(
        db = db,
        currentVolume = current,
        minVolume = permittedSteps.first,
        maxVolume = permittedSteps.last,
        headphonesConnected = headphonesConnected && settings.leaveHeadphonesAlone,
        ringerMode = volumeController.ringerMode()
      )
      // An explicit scheduled profile owns the ring stream while its window is active. The ambient
      // curve still records the sample, but it must not override the user's saved level.
      val profileActive = runCatching {
        VolumeProfileResolver.resolve(profileStore.read(), System.currentTimeMillis(), ZoneId.systemDefault()) != null
      }.getOrDefault(false)
      val allowedDecision = if (profileActive) {
        measuredDecision.copy(targetVolume = current, changed = false, reason = "scheduled_profile_active")
      } else {
        measuredDecision
      }
      if (stopRequested) return@synchronized null
      val finalDecision = AmbientRingerCountdown.live.sample(
        allowedDecision, deviceMax
      ) { from, to, showPanel ->
        !stopRequested && hasMicrophonePermission() && volumeController.currentRingVolume() == from &&
          if (showPanel && volumeController is AndroidSystemVolumeController) {
            volumeController.setRingVolumeWithPanel(to, settings.leaveHeadphonesAlone)
          } else volumeController.setRingVolume(to, settings.leaveHeadphonesAlone)
      }
      val applied = finalDecision.changed
      val displayDb = db.coerceAtLeast(0f)
      AmbientRuntime.running = true
      AmbientRuntime.lastDb = displayDb
      AmbientRuntime.lastDecision = finalDecision
      AmbientRuntime.environment = classification.environment
      AmbientRuntime.source = classification.source
      AmbientRuntime.confidence = classification.confidence
      AmbientRuntime.lastReason = classification.reason
      AmbientRuntime.speechDetected = classification.speechDetected
      AmbientRuntime.protectedContext = classification.protectedContext
      AmbientRuntime.error = null
      val actualVolume = volumeController.currentRingVolume()
      val minVolume = volumeController.minRingVolume()
      val maxVolume = volumeController.maxRingVolume()
      val normalizedVolume = if (maxVolume > minVolume) {
        ((actualVolume - minVolume).toFloat() / (maxVolume - minVolume).toFloat()).coerceIn(0f, 1f)
      } else {
        0f
      }
      val atMs = System.currentTimeMillis()
      val reason = listOf(classification.reason, finalDecision.reason)
        .distinct()
        .joinToString("|")
      val elapsed = SystemClock.elapsedRealtime()
      if (applied || lastSavedAt?.let { elapsed - it >= HISTORY_INTERVAL_MS } != false) {
        val saved = runCatching {
          historyStore.recordAmbient(
            atMs = atMs,
            db = displayDb,
            applied = applied,
            targetVolume = actualVolume,
            ringVolume = normalizedVolume,
            reason = reason,
            environment = classification.environment,
            source = classification.source,
            confidence = classification.confidence
          )
        }.getOrDefault(false)
        if (saved) lastSavedAt = elapsed
      }
      val sample = mapOf(
        "atMs" to atMs,
        "db" to displayDb,
        "applied" to applied,
        "targetVolume" to actualVolume,
        "ringVolume" to normalizedVolume,
        "reason" to reason,
        "environment" to classification.environment,
        "source" to classification.source,
        "confidence" to classification.confidence,
        "speechDetected" to classification.speechDetected,
        "protectedContext" to classification.protectedContext
      )
      if (stopRequested) return@synchronized null
      AmbientRuntime.lastSample = sample
      AttuneEventHub.publish("onAmbientSample", sample)
      finalDecision
    } catch (_: Exception) {
      if (!stopRequested) samplingFailed("audio_sample_failed")
      null
    }
  }

  private fun samplingFailed(reason: String) {
    AmbientRingerCountdown.live.reset()
    AmbientRuntime.markUnavailable(reason)
  }

  fun stop() {
    stopRequested = true
    AmbientRuntime.running = false
    AmbientRuntime.lastSample = null
    AmbientRuntime.speechDetected = false
    AmbientRuntime.protectedContext = false
  }

  private companion object {
    const val HISTORY_INTERVAL_MS = 25_000L
  }

}

class AttuneAmbientAudioService : Service() {
  private var sampler: AmbientSampler? = null
  private var worker: Thread? = null
  private val stopRequested = java.util.concurrent.atomic.AtomicBoolean(false)

  override fun onCreate() {
    super.onCreate()
    createChannel()
    val notification = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Notification.Builder(this, CHANNEL_ID)
    } else {
      @Suppress("DEPRECATION")
      Notification.Builder(this)
    })
      .setContentTitle(getString(app.attune.attunenative.R.string.attune_service_name))
      .setContentText("Ambient volume sensing is on-device")
      .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
      .setOngoing(true)
      .build()
    val foregroundStarted = runCatching {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
      } else {
        startForeground(NOTIFICATION_ID, notification)
      }
    }.isSuccess
    if (!foregroundStarted) {
      AmbientRuntime.markUnavailable("foreground_microphone_start_rejected")
      stopSelf()
      return
    }
    val localSampler = AmbientSampler(this)
    if (!localSampler.hasMicrophonePermission()) {
      AmbientRuntime.markUnavailable("microphone_permission_required")
      stopSelf()
      return
    }
    sampler = localSampler
    stopRequested.set(false)
    AmbientRuntime.running = true
    worker = Thread {
      var failures = 0
      while (!Thread.currentThread().isInterrupted && !stopRequested.get()) {
        val started = SystemClock.elapsedRealtime()
        val result = localSampler.sampleOnce()
        failures = if (result == null) (failures + 1).coerceAtMost(MAX_RETRY_PERIODS) else 0
        if (localSampler.shouldStopSampling()) break
        val elapsed = SystemClock.elapsedRealtime() - started
        val delay = if (failures == 0) (SAMPLE_PERIOD_MS - elapsed).coerceAtLeast(MIN_SAMPLE_GAP_MS)
          else SAMPLE_PERIOD_MS * failures
        try {
          Thread.sleep(delay)
        } catch (_: InterruptedException) {
          break
        }
      }
      if (!stopRequested.get()) {
        AmbientRuntime.running = false
        runCatching { AttuneEventHub.publish("onNativeStatusChanged", mapOf("ambientChanged" to true)) }
        stopSelf()
      }
    }.also {
      it.start()
    }
  }

  override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

  override fun onDestroy() {
    stopRequested.set(true)
    AmbientRingerCountdown.live.reset()
    AmbientRuntime.running = false
    sampler?.stop()
    worker?.interrupt()
    worker = null
    sampler = null
    runCatching { stopForeground(true) }
    super.onDestroy()
  }

  override fun onBind(intent: android.content.Intent?): IBinder? = null

  private fun createChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, getString(app.attune.attunenative.R.string.attune_sensing_channel), NotificationManager.IMPORTANCE_LOW))
    }
  }

  companion object {
    private const val CHANNEL_ID = "attune-sensing"
    private const val NOTIFICATION_ID = 7402
    private const val SAMPLE_PERIOD_MS = 1_000L
    private const val MIN_SAMPLE_GAP_MS = 300L
    private const val MAX_RETRY_PERIODS = 3
  }
}

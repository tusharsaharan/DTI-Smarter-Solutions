package app.attune.attunenative.ambient

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import app.attune.attunenative.context.EvidenceStatus
import app.attune.attunenative.context.FocusPlaceSource
import app.attune.attunenative.focus.FocusRuntime
import app.attune.attunenative.focus.FocusTimetable
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

internal class AndroidAmbientQuiet(
  private val context: Context,
  private val volume: SystemVolumeController,
  private val settingsStore: AmbientUserSettingsStore,
  private val profileStore: VolumeProfileStore
) {
  private val episode = AmbientQuietEpisode(settingsStore::handledQuietKeys, settingsStore::saveHandledQuietKeys)
  private val warning = AmbientQuietWarning(context)

  fun current(): AmbientQuietContext? {
    val now = System.currentTimeMillis()
    val (schedule, anchor, placeRevision) = FocusRuntime.get(context).ambientScheduleAndPlace()
    val classKey = FocusTimetable.current(schedule, now)?.key
    val signal = runCatching { FocusPlaceSource.currentEvidence(context, anchor, now) }.getOrNull()
    val place = if (signal?.status == EvidenceStatus.AVAILABLE && signal.fresh) {
      when (signal.value) {
        "college" -> SavedPlaceMatch.INSIDE
        "outside" -> SavedPlaceMatch.OUTSIDE
        else -> SavedPlaceMatch.UNKNOWN
      }
    } else SavedPlaceMatch.UNKNOWN
    val placeKey = "saved-place"
    if (place == SavedPlaceMatch.OUTSIDE || anchor == null) episode.clearWhenOutside(placeKey)
    return ambientQuietContext(classKey, placeKey, place, settingsStore.allowTimetableOnly())
      ?.let { quiet -> quiet.copy(placeRevision = placeRevision.takeIf { placeKey in quiet.keys }) }
  }

  fun hasActiveVolumeProfile(): Boolean =
    VolumeProfileResolver.resolve(profileStore.read(), System.currentTimeMillis(), ZoneId.systemDefault()) != null

  fun decide(quiet: AmbientQuietContext, before: Int, enabled: () -> Boolean): VolumeApplyDecision {
    val proposal = { target: Int, changed: Boolean, reason: String ->
      VolumeApplyDecision(target, changed, "${quiet.reason}|$reason")
    }
    if (!enabled() || !episode.shouldPrompt(quiet)) return proposal(before, false, "context_ringer_held")
    val target = targetVolume(before) ?: return proposal(before, false, "context_ringer_held")
    val token = warning.post(quiet) ?: return proposal(before, false, "volume_warning_unavailable")
    try {
      // Notification posting is asynchronous. Start the five seconds once it is present.
      Thread.sleep(300L)
      if (!warning.visible(token) || !warning.startCountdown(token, quiet)) {
        val stopped = !warning.isPending(token)
        if (stopped && enabled()) episode.finish(quiet)
        return proposal(before, false, if (stopped) "volume_reduction_stopped" else "volume_warning_unavailable")
      }
      Thread.sleep(5_000L)
      if (Thread.currentThread().isInterrupted || !enabled() || current() != quiet) {
        return proposal(before, false, "volume_reduction_stopped")
      }
      episode.finish(quiet)
      if (!warning.visible(token) || volume.currentRingVolume() != before ||
        targetVolume(before) != target || !warning.consume(token)
      ) return proposal(before, false, "volume_reduction_stopped")

      val applied = volume.setRingVolume(target, settingsStore.read().leaveHeadphonesAlone)
      return if (applied) proposal(target, true, "context_volume_reduced")
      else proposal(before, false, "volume_write_rejected")
    } finally {
      warning.cancel(token)
    }
  }

  private fun targetVolume(before: Int): Int? {
    if (hasActiveVolumeProfile() || volume.ringerMode() != AmbientRingerMode.NORMAL) return null
    val settings = settingsStore.read()
    if (settings.leaveHeadphonesAlone && volume.headphonesConnected()) return null
    val min = volume.minRingVolume()
    val range = (volume.maxRingVolume() - min).coerceAtLeast(0)
    val quieter = (min + (range * settings.minVolumeFraction).roundToInt()).coerceAtLeast(1)
    return quieter.takeIf { it < before }
  }
}

private class AmbientQuietWarning(private val context: Context) {
  private val manager get() = context.getSystemService(NotificationManager::class.java)

  fun post(quiet: AmbientQuietContext): String? {
    val token = UUID.randomUUID().toString()
    if (!activeToken.compareAndSet(null, token)) return null
    if (publish(token, quiet, null)) return token
    cancel(token)
    return null
  }

  fun startCountdown(token: String, quiet: AmbientQuietContext): Boolean =
    isPending(token) && publish(token, quiet, System.currentTimeMillis() + 5_000L)

  fun isPending(token: String): Boolean = activeToken.get() == token

  fun visible(token: String): Boolean = runCatching {
    val notifications = manager ?: return false
    activeToken.get() == token && allowed(notifications) && notifications.activeNotifications.any {
      it.id == ID && it.tag == warningTag(token) && it.notification.extras.getString(TOKEN) == token
    }
  }.getOrDefault(false)

  fun consume(token: String): Boolean = activeToken.compareAndSet(token, null)

  fun cancel(token: String) {
    consume(token)
    runCatching { manager?.cancel(warningTag(token), ID) }
  }

  private fun allowed(notifications: NotificationManager): Boolean {
    if (Build.VERSION.SDK_INT >= 33 &&
      context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
    if (!notifications.areNotificationsEnabled()) return false
    if (Build.VERSION.SDK_INT >= 29 && notifications.areNotificationsPaused()) return false
    return Build.VERSION.SDK_INT < 26 ||
      (notifications.getNotificationChannel(CHANNEL)?.importance ?: 0) >= NotificationManager.IMPORTANCE_DEFAULT
  }

  private fun publish(token: String, quiet: AmbientQuietContext, deadline: Long?): Boolean = runCatching {
    val notifications = manager ?: return false
    if (Build.VERSION.SDK_INT >= 26) {
      notifications.createNotificationChannel(NotificationChannel(CHANNEL, "Ambient Volume warnings", NotificationManager.IMPORTANCE_HIGH))
    }
    if (!allowed(notifications)) return false
    val stop = PendingIntent.getBroadcast(context, ID, Intent(context, AmbientQuietStopReceiver::class.java)
      .setData(Uri.parse("attune-volume://stop/$token")).putExtra(TOKEN, token), PendingIntent.FLAG_IMMUTABLE)
    val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL) else Notification.Builder(context)
    val reason = when (quiet.reason) {
      "class_at_saved_place" -> "Class time at your saved place."
      "class_time_location_unavailable" -> "Your timetable shows class time. Location could not be confirmed."
      else -> "You are near your saved place."
    }
    builder.setSmallIcon(android.R.drawable.ic_lock_silent_mode)
      .setContentTitle("Ringer may lower in 5 seconds")
      .setContentText("$reason Tap Stop to keep the current volume.")
      .setStyle(Notification.BigTextStyle().bigText("$reason Tap Stop to keep the current volume."))
      .setPriority(Notification.PRIORITY_HIGH)
      .setCategory(Notification.CATEGORY_REMINDER)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
      .setOnlyAlertOnce(true)
      .setDeleteIntent(stop)
      .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop).build())
      .setShowWhen(deadline != null)
    if (Build.VERSION.SDK_INT >= 26) builder.setTimeoutAfter(10_000L)
    if (deadline != null) builder.setWhen(deadline).setUsesChronometer(true).setChronometerCountDown(true)
    builder.extras.putString(TOKEN, token)
    notifications.notify(warningTag(token), ID, builder.build())
    true
  }.getOrDefault(false)

  companion object {
    const val TOKEN = "ambient_warning_token"
    private const val CHANNEL = "attune_ambient_quiet_warning"
    private const val ID = 7403
    private val activeToken = AtomicReference<String?>()
    private fun warningTag(token: String) = "$CHANNEL:$token"

    fun stop(context: Context, token: String) {
      val pending = activeToken.get()
      if (pending == token && activeToken.compareAndSet(pending, null)) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(warningTag(token), ID) }
      }
    }
  }
}

class AmbientQuietStopReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    intent.getStringExtra(AmbientQuietWarning.TOKEN)?.let { AmbientQuietWarning.stop(context, it) }
  }
}

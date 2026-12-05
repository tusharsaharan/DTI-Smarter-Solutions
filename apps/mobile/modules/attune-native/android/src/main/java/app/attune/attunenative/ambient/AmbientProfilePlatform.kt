package app.attune.attunenative.ambient

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.Executors

/**
 * Inexact native alarms for scheduled ringer profiles: no exact-alarm permission, no polling
 * loop and no foreground service. The wall-clock boundary is converted to an elapsed-realtime
 * trigger, and the reschedule receiver recovers after boot, clock and timezone changes.
 */
class AmbientProfilePlatform(private val context: Context) {
  private val alarms get() = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

  fun schedule(atMs: Long): Boolean = runCatching {
    val manager = alarms ?: return false
    val operation = alarmIntent()
    // ELAPSED_REALTIME counts sleep; the reschedule receiver separately handles civil time changes.
    val trigger = SystemClock.elapsedRealtime() + (atMs - System.currentTimeMillis()).coerceAtLeast(1_000L)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, operation)
    } else {
      manager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, operation)
    }
    true
  }.getOrDefault(false)

  fun cancel() {
    runCatching { alarms?.cancel(alarmIntent()) }
  }

  private fun alarmIntent(): PendingIntent = PendingIntent.getBroadcast(
    context,
    REQUEST_CODE,
    Intent(context, AmbientProfileAlarmReceiver::class.java)
      .setAction(ACTION_ALARM)
      .setData(Uri.parse("attune-ambient://profile-alarm")),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
  )

  companion object {
    const val ACTION_ALARM = "app.attune.ambient.PROFILE_ALARM"
    private const val REQUEST_CODE = 7211
  }
}

/** Receiver work is bounded on a single local CPU executor; it never starts a background FGS. */
class AmbientProfileAlarmReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != AmbientProfilePlatform.ACTION_ALARM) return
    val result = goAsync()
    AmbientProfileExecutor.executor.execute {
      try {
        AmbientProfileRuntime.get(context).onAlarm()
      } finally {
        result.finish()
      }
    }
  }
}

class AmbientProfileRescheduleReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action !in setOf(
        Intent.ACTION_BOOT_COMPLETED,
        Intent.ACTION_TIME_CHANGED,
        Intent.ACTION_TIMEZONE_CHANGED,
        Intent.ACTION_MY_PACKAGE_REPLACED
      )
    ) return
    val result = goAsync()
    AmbientProfileExecutor.executor.execute {
      try {
        AmbientProfileRuntime.get(context).onClockOrBootChanged()
      } finally {
        result.finish()
      }
    }
  }
}

internal object AmbientProfileExecutor {
  val executor = Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "AttuneAmbientProfile").apply { isDaemon = true }
  }
}

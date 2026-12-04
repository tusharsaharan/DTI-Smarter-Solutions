package app.attune.attunenative.notification

import android.content.ComponentName
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.attune.attunenative.AttuneEventHub
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Invalidate queued decisions on a newer post, removal, disconnect or expiry. */
class AttuneNotificationListenerService : NotificationListenerService() {
  private val engine by lazy { NotificationEngine.get(this) }
  private val main = Handler(Looper.getMainLooper())
  private val pending = ConcurrentHashMap<String, Any>()
  @Volatile private var connection: Any? = null

  override fun onListenerConnected() {
    val token = Any()
    connection = token
    pending.clear()
    NotificationListenerHealth.markConnected(this)
    AttuneNotificationChannels.ensure(this)
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationListenerConnected" to true))
    val active = runCatching { activeNotifications?.toList() }.getOrNull().orEmpty()
    NotificationEngine.post {
      engine.prepareSemanticModel()
      engine.reconcile(active) { connection === token }
    }
  }

  override fun onListenerDisconnected() {
    connection = null
    pending.clear()
    NotificationListenerHealth.markDisconnected(this)
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationListenerConnected" to false))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && NotificationAccessChecker.isEnabled(this)) {
      runCatching { requestRebind(ComponentName(this, AttuneNotificationListenerService::class.java)) }
    }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    val binding = connection ?: return
    if (sbn.packageName == packageName) return
    val key = sbn.key
    val token = Any()
    pending[key] = token
    val arrived = SystemClock.elapsedRealtime()
    fun current() = connection === binding && pending[key] === token &&
      SystemClock.elapsedRealtime() - arrived <= 5_000L
    val queued = NotificationEngine.post {
      try {
        if (current()) engine.onPosted(sbn, SourceController { target ->
          val cancel = FutureTask {
            if (target != key || !current() || !NotificationAdaptationSettings.isEnabled(this) ||
              !NotificationAccessChecker.isEnabled(this)) false
            else runCatching { cancelNotification(target); true }.getOrDefault(false)
          }
          if (!main.post(cancel)) false
          else try { cancel.get(1L, TimeUnit.SECONDS) } catch (_: Exception) { cancel.cancel(false); false }
        }, isCurrent = ::current)
      } finally {
        pending.remove(key, token)
      }
    }
    if (!queued) pending.remove(key, token)
  }

  override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
    if (reason != REASON_LISTENER_CANCEL) pending.remove(sbn.key)
    NotificationEngine.post { engine.onRemoved(sbn, reason) }
  }

  override fun onDestroy() {
    connection = null
    pending.clear()
    super.onDestroy()
  }
}

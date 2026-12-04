package app.attune.attunenative.notification

import android.content.ComponentName
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.attune.attunenative.AttuneEventHub

/**
 * Bound by Android while notification access is granted; it lives independently of the app UI.
 * Every callback is handed to [NotificationEngine]'s single ordered worker thread so the binder
 * thread is never blocked by file I/O and bursts are processed in arrival order.
 */
class AttuneNotificationListenerService : NotificationListenerService(), SourceController {
  private val engine by lazy { NotificationEngine.get(this) }

  override fun onListenerConnected() {
    NotificationListenerHealth.markConnected(this)
    AttuneNotificationChannels.ensure(this)
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationListenerConnected" to true))
    val active = runCatching { activeNotifications?.toList() }.getOrNull().orEmpty()
    NotificationEngine.post { engine.reconcile(active, this) }
  }

  override fun onListenerDisconnected() {
    NotificationListenerHealth.markDisconnected(this)
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationListenerConnected" to false))
    // Ask Android to bind us again (e.g. after an OEM background kill). Harmless if access was revoked.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && NotificationAccessChecker.isEnabled(this)) {
      runCatching { requestRebind(ComponentName(this, AttuneNotificationListenerService::class.java)) }
    }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    NotificationEngine.post { engine.onPosted(sbn, this) }
  }

  override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
    NotificationEngine.post { engine.onRemoved(sbn, reason) }
  }

  override fun cancelSource(key: String) {
    runCatching { cancelNotification(key) }
  }
}

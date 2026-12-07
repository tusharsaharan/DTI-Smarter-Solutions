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

internal class ListenerPostCoordinator(
  private val nowElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
  private val staleAfterMs: Long = 5_000L,
) {
  private val pending = ConcurrentHashMap<String, Any>()
  @Volatile private var connection: Any? = null

  fun onConnected(): Any = Any().also {
    connection = it
    pending.clear()
  }

  fun isConnected(binding: Any): Boolean = connection === binding

  fun onDisconnected() {
    connection = null
    pending.clear()
  }

  fun onRemoved(key: String, reason: Int) {
    if (reason != NotificationListenerService.REASON_LISTENER_CANCEL) pending.remove(key)
  }

  fun enqueue(
    key: String,
    post: (() -> Unit) -> Boolean,
    runTask: (isCurrent: () -> Boolean) -> Unit,
  ): Boolean {
    val binding = connection ?: return false
    val token = Any()
    pending[key] = token
    val arrived = nowElapsedMs()
    fun current() = connection === binding && pending[key] === token &&
      nowElapsedMs() - arrived <= staleAfterMs
    val queued = post {
      try {
        if (current()) runTask(::current)
      } finally {
        pending.remove(key, token)
      }
    }
    if (!queued) pending.remove(key, token)
    return queued
  }

  fun isPending(key: String): Boolean = pending.containsKey(key)
}

/** Invalidate queued decisions on a newer post, removal, disconnect or expiry. */
class AttuneNotificationListenerService : NotificationListenerService() {
  private val engine by lazy { NotificationEngine.get(this) }
  private val main = Handler(Looper.getMainLooper())
  private val coordinator = ListenerPostCoordinator()

  override fun onListenerConnected() {
    val token = coordinator.onConnected()
    NotificationListenerHealth.markConnected(this)
    AttuneNotificationChannels.ensure(this)
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationListenerConnected" to true))
    val active = runCatching { activeNotifications?.toList() }.getOrNull().orEmpty()
    NotificationEngine.post {
      engine.prepareSemanticModel()
      engine.reconcile(active) { coordinator.isConnected(token) }
    }
  }

  override fun onListenerDisconnected() {
    coordinator.onDisconnected()
    NotificationListenerHealth.markDisconnected(this)
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationListenerConnected" to false))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && NotificationAccessChecker.isEnabled(this)) {
      runCatching { requestRebind(ComponentName(this, AttuneNotificationListenerService::class.java)) }
    }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    if (sbn.packageName == packageName) return
    val key = sbn.key
    coordinator.enqueue(key, post = { block -> NotificationEngine.post(block) }) { isCurrent ->
      engine.onPosted(sbn, SourceController { target ->
        val cancel = FutureTask {
          if (target != key || !isCurrent() || !NotificationAdaptationSettings.isEnabled(this) ||
            !NotificationAccessChecker.isEnabled(this)) false
          else runCatching { cancelNotification(target); true }.getOrDefault(false)
        }
        if (!main.post(cancel)) false
        else try { cancel.get(1L, TimeUnit.SECONDS) } catch (_: Exception) { cancel.cancel(false); false }
      }, isCurrent = isCurrent)
    }
  }

  override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
    coordinator.onRemoved(sbn.key, reason)
    NotificationEngine.postAction { engine.onRemoved(sbn, reason) }
  }

  override fun onDestroy() {
    coordinator.onDisconnected()
    super.onDestroy()
  }
}

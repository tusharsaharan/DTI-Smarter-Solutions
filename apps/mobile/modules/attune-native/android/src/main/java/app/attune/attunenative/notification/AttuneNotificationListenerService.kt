package app.attune.attunenative.notification

import android.content.ComponentName
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.attune.attunenative.AttuneEventHub
import java.lang.ref.WeakReference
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
    allowLateReview: Boolean = false,
    runTask: (isCurrent: () -> Boolean) -> Unit,
  ): Boolean {
    val binding = connection ?: return false
    val token = Any()
    pending[key] = token
    val arrived = nowElapsedMs()
    fun current() = connection === binding && pending[key] === token &&
      (allowLateReview || nowElapsedMs() - arrived <= staleAfterMs)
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

  fun cancel(key: String) { pending.remove(key) }

  fun isPending(key: String): Boolean = pending.containsKey(key)
}

/** Invalidate queued decisions on a newer post, removal, disconnect or expiry. */
class AttuneNotificationListenerService : NotificationListenerService() {
  private val engine by lazy { NotificationEngine.get(this) }
  private val main = Handler(Looper.getMainLooper())
  private val coordinator = ListenerPostCoordinator()
  private val reviewing = ConcurrentHashMap<String, Any>()
  private var lastReviewAt = -10_000L
  @Volatile private var connection: Any? = null

  override fun onListenerConnected() {
    val token = coordinator.onConnected()
    connection = token
    currentListener = WeakReference(this)
    reviewing.clear()
    lastReviewAt = -10_000L
    NotificationListenerHealth.markConnected(this)
    AttuneNotificationChannels.ensure(this)
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationListenerConnected" to true))
    val active = activeSnapshot()
    NotificationEngine.post {
      engine.prepareSemanticModel()
      if (active != null) engine.reconcile(active) { connection === token }
    }
    reviewVisibleMessages()
  }

  override fun onListenerDisconnected() {
    connection = null
    coordinator.onDisconnected()
    reviewing.clear()
    NotificationListenerHealth.markDisconnected(this)
    AttuneEventHub.publish("onNativeStatusChanged", mapOf("notificationListenerConnected" to false))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && NotificationAccessChecker.isEnabled(this)) {
      runCatching { requestRebind(ComponentName(this, AttuneNotificationListenerService::class.java)) }
    }
  }

  override fun onNotificationPosted(sbn: StatusBarNotification) {
    if (sbn.packageName == packageName) return
    val key = sbn.key
    reviewing.remove(key)
    val arrived = SystemClock.elapsedRealtime()
    val queued = coordinator.enqueue(key, { block -> NotificationEngine.post(block) }, allowLateReview = true) { isCurrent ->
      fun canRoute() = isCurrent() && SystemClock.elapsedRealtime() - arrived <= 5_000L
      engine.onPosted(sbn, SourceController { target ->
        val cancel = FutureTask {
          if (target != key || !canRoute() || !NotificationAdaptationSettings.isEnabled(this) ||
            !NotificationAccessChecker.isEnabled(this)) false
          else runCatching { cancelNotification(target); true }.getOrDefault(false)
        }
        if (!main.post(cancel)) false
        else try { cancel.get(1L, TimeUnit.SECONDS) } catch (_: Exception) { cancel.cancel(false); false }
      }, canRoute = ::canRoute, isCurrent = isCurrent)
    }
    if (!queued) main.postDelayed({ reviewVisibleMessages() }, 10_000L)
  }

  private fun reviewVisibleMessages() {
    val binding = connection ?: return
    if (!NotificationAccessChecker.isEnabled(this)) return
    val wallNow = System.currentTimeMillis()
    val visible = activeSnapshot() ?: return
    NotificationEngine.post {
      if (connection === binding) engine.reconcileOriginals(visible, wallNow)
    }
    if (!NotificationAdaptationSettings.isEnabled(this)) return
    val now = SystemClock.elapsedRealtime()
    if (now - lastReviewAt < 10_000L || reviewing.isNotEmpty()) return
    val candidates = visible.asSequence()
      .filter { it.packageName != packageName && wallNow - it.postTime in 0..86_400_000L }
      .filter {
        val category = SourceAppCategory.of(it.packageName)
        (category == SourceAppCategory.MESSAGING || category == SourceAppCategory.EMAIL) &&
          it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 && !coordinator.isPending(it.key)
      }
      .sortedByDescending { it.postTime }
      .take(8)
      .toList()
    if (candidates.isEmpty()) return
    lastReviewAt = now
    val token = Any()
    candidates.forEach { reviewing[it.key] = token }
    if (!NotificationEngine.post {
      try {
        for (item in candidates) {
          fun current() = connection === binding && reviewing[item.key] === token && !coordinator.isPending(item.key)
          if (current()) engine.onPosted(item, SourceController { false }, recovery = true, isCurrent = ::current)
        }
      } finally {
        candidates.forEach { reviewing.remove(it.key, token) }
      }
    }) candidates.forEach { reviewing.remove(it.key, token) }
  }

  override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
    reviewing.remove(sbn.key)
    coordinator.onRemoved(sbn.key, reason)
    if (!NotificationEngine.post { engine.onRemoved(sbn, reason) }) {
      main.postDelayed({ reviewVisibleMessages() }, 1_000L)
    }
  }

  private fun activeSnapshot(): List<StatusBarNotification>? =
    runCatching { activeNotifications?.toList() }.getOrNull()

  private fun dismissOriginal(id: String, postedAt: Long, complete: (Boolean) -> Unit) {
    val binding = connection
    if (binding == null || !NotificationAccessChecker.isEnabled(this)) return complete(false)
    val active = activeSnapshot() ?: return complete(false)
    val target = active.firstOrNull { it.packageName != packageName && stableNotificationId(it.key) == id }
    if (target != null) {
      if (target.postTime != postedAt || !target.isClearable) return complete(false)
      coordinator.cancel(target.key)
      reviewing.remove(target.key)
      if (runCatching { cancelNotification(target.key) }.isFailure) return complete(false)
    }

    fun verify(attemptsLeft: Int) {
      if (connection !== binding || !NotificationAccessChecker.isEnabled(this)) return complete(false)
      val sampledAt = System.currentTimeMillis()
      val visible = activeSnapshot()
      if (visible != null && visible.none { stableNotificationId(it.key) == id }) {
        if (NotificationEngine.post {
          val connected = connection === binding
          if (connected) engine.reconcileOriginals(visible, sampledAt)
          complete(connected)
        }) return
      }
      if (attemptsLeft == 0) complete(false)
      else main.postDelayed({ verify(attemptsLeft - 1) }, 150L)
    }
    verify(8)
  }

  override fun onDestroy() {
    connection = null
    coordinator.onDisconnected()
    reviewing.clear()
    super.onDestroy()
  }

  companion object {
    @Volatile private var currentListener = WeakReference<AttuneNotificationListenerService>(null)

    fun reviewCurrentNotifications() {
      val listener = currentListener.get() ?: return
      listener.main.post { listener.reviewVisibleMessages() }
    }

    fun dismissCurrentOriginal(id: String, postedAt: Long, complete: (Boolean) -> Unit) {
      val listener = currentListener.get() ?: return complete(false)
      if (!listener.main.post { listener.dismissOriginal(id, postedAt, complete) }) complete(false)
    }
  }
}

package app.attune.attunenative.notification

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles the Reply / Mark as read / Not important buttons on Attune's priority notifications. */
class NotificationActionReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val notificationId = intent.getStringExtra(NotificationEngine.EXTRA_NOTIFICATION_ID) ?: return
    val entryId = intent.getStringExtra(NotificationEngine.EXTRA_ENTRY_ID) ?: notificationId
    val action = intent.action ?: return
    val replyText = if (action == ACTION_REPLY) {
      RemoteInput.getResultsFromIntent(intent)?.getCharSequence(NotificationEngine.KEY_REPLY)?.toString()
    } else {
      null
    }
    val pending = goAsync()
    val engine = NotificationEngine.get(context)
    val queued = NotificationEngine.postAction {
      try {
        when (action) {
          ACTION_REPLY -> {
            val result = if (replyText.isNullOrBlank()) "empty" else engine.reply(entryId, replyText)
            // Android shows a spinner until the notification is updated; never leave it hanging.
            if (result != "sent") engine.showReplyFallback(notificationId)
          }
          ACTION_MARK_READ -> engine.markRead(entryId)
          ACTION_NOT_IMPORTANT -> engine.feedback(entryId, FeedbackKind.MARKED_NOT_IMPORTANT)
        }
      } finally {
        pending.finish()
      }
    }
    if (!queued) {
      if (action == ACTION_REPLY) engine.showReplyFallback(notificationId)
      pending.finish()
    }
  }

  companion object {
    const val ACTION_REPLY = "app.attune.attunenative.notification.REPLY"
    const val ACTION_MARK_READ = "app.attune.attunenative.notification.MARK_READ"
    const val ACTION_NOT_IMPORTANT = "app.attune.attunenative.notification.NOT_IMPORTANT"
  }
}

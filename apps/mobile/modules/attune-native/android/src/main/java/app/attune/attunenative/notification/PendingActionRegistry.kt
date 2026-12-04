package app.attune.attunenative.notification

import android.app.Notification
import android.app.PendingIntent
import android.os.Build
import java.util.Locale

/**
 * The source app's own PendingIntents for one notification: open the chat, reply, mark as read.
 *
 * PendingIntents cannot be persisted, so these live only in this process. After Android kills
 * the process, the inbox text survives (encrypted on disk) but these handles are gone: Attune
 * then falls back to launching the source app, and says so, instead of pretending a reply works.
 */
data class SourceActions(
  val packageName: String,
  val contentIntent: PendingIntent?,
  val reply: Notification.Action?,
  val markRead: Notification.Action?
) {
  companion object {
    private val markReadTitle = Regex("\\bmark( as)? read\\b|^read$|^seen$|^mark seen$")

    fun from(notification: Notification, packageName: String): SourceActions {
      val actions = notification.actions.orEmpty().toList()
      val reply = actions.firstOrNull { action ->
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && action.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY) ||
          action.remoteInputs?.any { it.allowFreeFormInput } == true
      }
      val markRead = actions.firstOrNull { action ->
        action !== reply && action.remoteInputs.isNullOrEmpty() && (
          (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && action.semanticAction == Notification.Action.SEMANTIC_ACTION_MARK_AS_READ) ||
            markReadTitle.containsMatchIn(action.title?.toString()?.lowercase(Locale.ROOT).orEmpty())
          )
      }
      return SourceActions(packageName, notification.contentIntent, reply, markRead)
    }
  }
}

object PendingActionRegistry {
  private const val MAX_ENTRIES = 150
  private val entries = object : LinkedHashMap<String, SourceActions>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SourceActions>?): Boolean = size > MAX_ENTRIES
  }

  @Synchronized fun put(notificationId: String, actions: SourceActions) {
    entries[notificationId] = actions
  }

  @Synchronized fun get(notificationId: String): SourceActions? = entries[notificationId]

  @Synchronized fun remove(notificationId: String) {
    entries.remove(notificationId)
  }

  @Synchronized fun clear() {
    entries.clear()
  }
}

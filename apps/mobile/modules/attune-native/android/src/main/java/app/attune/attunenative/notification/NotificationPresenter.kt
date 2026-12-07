package app.attune.attunenative.notification

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import app.attune.attunenative.R

/**
 * Renders and cancels Attune's OS priority, quiet-cooldown, reply-fallback, and digest
 * notifications while forwarding source PendingIntents safely without broadcast trampolines.
 */
internal class NotificationPresenter(
  private val context: Context,
  private val managerProvider: () -> NotificationManager?,
  private val actionsFor: (notificationId: String, entry: InboxEntry) -> SourceActions?
) {
  fun postPriority(
    entry: InboxEntry,
    contentIntent: PendingIntent?,
    alert: Boolean,
    sourceVisibility: Int
  ): Boolean {
    if (contentIntent == null || !AttuneNotificationChannels.canPost(context)) return false
    AttuneNotificationChannels.ensure(context)
    val channel = if (alert) AttuneNotificationChannels.PRIORITY else AttuneNotificationChannels.PRIORITY_QUIET
    if (!AttuneNotificationChannels.isEnabled(context, channel)) return false
    val app = entry.appLabel ?: entry.packageName
    val title = entry.chatName ?: entry.sender ?: app
    val body = if (entry.isGroup && !entry.sender.isNullOrBlank()) "${entry.sender}: ${entry.text}" else entry.text
    val builder = builder(channel)
      .setContentTitle(title)
      .setContentText(body)
      .setStyle(Notification.BigTextStyle().bigText(body))
      .setSubText(app)
      .setContentIntent(contentIntent)
      .setAutoCancel(true)
      .setOnlyAlertOnce(!alert)
      .setWhen(entry.messageAtMs ?: entry.postedAtMs)
      .setShowWhen(true)
      .setCategory(Notification.CATEGORY_MESSAGE)
      .setVisibility(if (sourceVisibility == Notification.VISIBILITY_SECRET) Notification.VISIBILITY_SECRET else Notification.VISIBILITY_PRIVATE)
      .setPublicVersion(publicVersion(channel, "Priority message", "From $app"))
      .addExtras(Bundle().apply {
        putBoolean(NotificationEngine.EXTRA_MARKER, true)
        putString(NotificationEngine.EXTRA_ENTRY_ID, entry.id)
      })

    val actions = actionsFor(entry.notificationId, entry)
    if (actions?.reply != null) {
      val remoteInput = RemoteInput.Builder(NotificationEngine.KEY_REPLY).setLabel("Reply to ${entry.chatName ?: app}").build()
      val replyAction = Notification.Action.Builder(
        Icon.createWithResource(context, android.R.drawable.ic_menu_send),
        "Reply",
        actionIntent(NotificationActionReceiver.ACTION_REPLY, entry, mutable = true)
      ).addRemoteInput(remoteInput).setAllowGeneratedReplies(false)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) replyAction.setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
      builder.addAction(replyAction.build())
    }
    if (actions?.markRead != null) {
      val markRead = Notification.Action.Builder(
        Icon.createWithResource(context, android.R.drawable.ic_menu_view),
        "Mark as read",
        actionIntent(NotificationActionReceiver.ACTION_MARK_READ, entry, mutable = false)
      )
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) markRead.setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
      builder.addAction(markRead.build())
    }
    builder.addAction(
      Notification.Action.Builder(
        Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
        "Not important",
        actionIntent(NotificationActionReceiver.ACTION_NOT_IMPORTANT, entry, mutable = false)
      ).build()
    )
    return runCatching {
      managerProvider()?.notify(NotificationEngine.TAG_PRIORITY_PREFIX + entry.notificationId, NotificationEngine.NOTIFY_ID, builder.build()) ?: return false
      true
    }.getOrDefault(false)
  }

  /** One quiet, always-current summary of everything held - instead of one notification each. */
  fun refreshDigestSummary(held: List<InboxEntry>, requiredEntryId: String? = null): Boolean {
    val manager = managerProvider() ?: return false
    if (requiredEntryId != null && held.none { it.id == requiredEntryId }) return false
    if (held.isEmpty()) {
      runCatching { manager.cancel(NotificationEngine.TAG_DIGEST, NotificationEngine.DIGEST_ID) }
      return true
    }
    if (!AttuneNotificationChannels.canPost(context) ||
      !AttuneNotificationChannels.isEnabled(context, AttuneNotificationChannels.DIGEST)
    ) {
      return false
    }
    val style = Notification.InboxStyle()
    held.take(5).forEach { entry ->
      val from = entry.chatName ?: entry.appLabel ?: entry.packageName
      style.addLine("$from: ${entry.text.lineSequence().firstOrNull().orEmpty()}")
    }
    if (held.size > 5) style.setSummaryText("+${held.size - 5} more in Attune")
    val apps = held.mapNotNull { it.appLabel ?: it.packageName }.distinct().take(3).joinToString(", ")
    val title = if (held.size == 1) "1 notification held for later" else "${held.size} notifications held for later"
    val notification = builder(AttuneNotificationChannels.DIGEST)
      .setContentTitle(title)
      .setContentText(apps)
      .setStyle(style)
      .setNumber(held.size)
      .setContentIntent(openInboxIntent())
      .setOnlyAlertOnce(true)
      .setShowWhen(true)
      .setWhen(held.first().postedAtMs)
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .setPublicVersion(publicVersion(AttuneNotificationChannels.DIGEST, title, "Open Attune to read them"))
      .addExtras(Bundle().apply { putBoolean(NotificationEngine.EXTRA_MARKER, true) })
      .build()
    return runCatching { manager.notify(NotificationEngine.TAG_DIGEST, NotificationEngine.DIGEST_ID, notification); true }.getOrDefault(false)
  }

  /** Called when an in-notification reply could not be forwarded (e.g. after a process restart). */
  fun showReplyFallback(notificationId: String, entry: InboxEntry) {
    if (!AttuneNotificationChannels.canPost(context)) return
    val launch = context.packageManager.getLaunchIntentForPackage(entry.packageName)
      ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return
    val app = entry.appLabel ?: entry.packageName
    val notification = builder(AttuneNotificationChannels.PRIORITY_QUIET)
      .setContentTitle(entry.chatName ?: app)
      .setContentText("Couldn't send from here. Tap to reply in $app.")
      .setContentIntent(PendingIntent.getActivity(context, requestCode("fallback", notificationId), launch, immutable()))
      .setAutoCancel(true)
      .setOnlyAlertOnce(true)
      .setVisibility(Notification.VISIBILITY_PRIVATE)
      .addExtras(Bundle().apply { putBoolean(NotificationEngine.EXTRA_MARKER, true) })
      .build()
    runCatching { managerProvider()?.notify(NotificationEngine.TAG_PRIORITY_PREFIX + notificationId, NotificationEngine.NOTIFY_ID, notification) }
  }

  fun cancelPriority(notificationId: String) {
    runCatching { managerProvider()?.cancel(NotificationEngine.TAG_PRIORITY_PREFIX + notificationId, NotificationEngine.NOTIFY_ID) }
  }

  fun cancelAllOwn() {
    val manager = managerProvider() ?: return
    runCatching {
      manager.activeNotifications.filter {
        it.tag == NotificationEngine.TAG_DIGEST || it.tag?.startsWith(NotificationEngine.TAG_PRIORITY_PREFIX) == true
      }.forEach { manager.cancel(it.tag, it.id) }
    }
  }

  fun sendActivityIntent(intent: PendingIntent, target: Context): Boolean = runCatching {
    val options = if (Build.VERSION.SDK_INT >= 34) {
      @Suppress("DEPRECATION")
      ActivityOptions.makeBasic()
        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
        .toBundle()
    } else {
      null
    }
    intent.send(target, 0, null, null, null, null, options)
    true
  }.getOrDefault(false)

  fun launchApp(packageName: String, target: Context): Boolean = runCatching {
    val launch = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    target.startActivity(launch)
    true
  }.getOrDefault(false)

  private fun builder(channel: String): Notification.Builder {
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      Notification.Builder(context, channel)
    } else {
      @Suppress("DEPRECATION")
      Notification.Builder(context)
    }
    return builder.setSmallIcon(R.drawable.ic_attune_notification)
  }

  private fun publicVersion(channel: String, title: String, text: String): Notification =
    builder(channel).setContentTitle(title).setContentText(text).build()

  private fun actionIntent(action: String, entry: InboxEntry, mutable: Boolean): PendingIntent {
    val intent = Intent(context, NotificationActionReceiver::class.java)
      .setAction(action)
      .setPackage(context.packageName)
      .putExtra(NotificationEngine.EXTRA_NOTIFICATION_ID, entry.notificationId)
      .putExtra(NotificationEngine.EXTRA_ENTRY_ID, entry.id)
    val flags = PendingIntent.FLAG_UPDATE_CURRENT or when {
      !mutable -> PendingIntent.FLAG_IMMUTABLE
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> PendingIntent.FLAG_MUTABLE
      else -> 0 // RemoteInput needs the platform's mutable default before Android 12.
    }
    return PendingIntent.getBroadcast(context, requestCode(action, entry.notificationId), intent, flags)
  }

  private fun openInboxIntent(): PendingIntent {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("attune://feature/notify"))
      .setPackage(context.packageName)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    return PendingIntent.getActivity(context, requestCode("open-inbox", ""), intent, immutable())
  }

  private fun immutable(): Int = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

  private fun requestCode(action: String, notificationId: String): Int = "$action|$notificationId".hashCode()
}

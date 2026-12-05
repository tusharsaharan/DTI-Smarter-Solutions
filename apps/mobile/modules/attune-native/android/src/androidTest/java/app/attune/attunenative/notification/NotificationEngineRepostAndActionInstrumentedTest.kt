package app.attune.attunenative.notification

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies REPOST_ATTUNE priority notification posting, source cancellation, and
 * RemoteInput / Mark-as-read / Not-important action forwarding on Android 15.
 */
@RunWith(AndroidJUnit4::class)
class NotificationEngineRepostAndActionInstrumentedTest {
  private fun grantListenerAndPostPermission(context: Context): () -> Unit {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val ui = instrumentation.uiAutomation
    val pkg = context.packageName
    val component = "$pkg/${AttuneNotificationListenerService::class.java.name}"
    fun shell(cmd: String): String =
      android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use {
        it.readBytes().toString(Charsets.UTF_8)
      }
    shell("pm grant $pkg android.permission.POST_NOTIFICATIONS")
    val allowOut = shell("cmd notification allow_listener $component")
    val deadline = System.currentTimeMillis() + 3_000L
    while (!NotificationAccessChecker.isEnabled(context) && System.currentTimeMillis() < deadline) {
      Thread.sleep(100)
    }
    val secureValue = android.provider.Settings.Secure.getString(
      context.contentResolver, "enabled_notification_listeners"
    )
    assertTrue("Expected POST_NOTIFICATIONS granted for $pkg", AttuneNotificationChannels.canPost(context))
    assertTrue(
      "Expected listener enabled for $component (allow_listener='$allowOut', secure='$secureValue')",
      NotificationAccessChecker.isEnabled(context)
    )
    return {
      runCatching { shell("cmd notification disallow_listener $component") }
    }
  }
  private fun postPriorityWithActions(
    context: Context,
    manager: NotificationManager,
    engine: NotificationEngine,
    tag: String,
    text: String,
    replyActionName: String? = null,
    markReadActionName: String? = null
  ): Pair<String, String> {
    val now = System.currentTimeMillis()
    val contentIntent = PendingIntent.getActivity(
      context,
      tag.hashCode(),
      Intent(Intent.ACTION_MAIN).setPackage(context.packageName),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val builder = Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setContentIntent(contentIntent)

    if (replyActionName != null) {
      val replyFlags = PendingIntent.FLAG_UPDATE_CURRENT or
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
      val replyPending = PendingIntent.getBroadcast(
        context, (tag + "reply").hashCode(),
        Intent(replyActionName).setPackage(context.packageName), replyFlags
      )
      val replyAction = Notification.Action.Builder(
        Icon.createWithResource(context, android.R.drawable.ic_menu_send), "Reply", replyPending
      ).addRemoteInput(RemoteInput.Builder("reply_key").setLabel("Reply").build()).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
      }.build()
      builder.addAction(replyAction)
    }

    if (markReadActionName != null) {
      val readPending = PendingIntent.getBroadcast(
        context, (tag + "read").hashCode(),
        Intent(markReadActionName).setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
      val readAction = Notification.Action.Builder(
        Icon.createWithResource(context, android.R.drawable.ic_menu_view), "Mark as read", readPending
      ).apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
      }.build()
      builder.addAction(readAction)
    }

    val prof = Person.Builder().setName("Prof").setKey("prof-$tag").build()
    val me = Person.Builder().setName("Aman").setKey("me-$tag").build()
    val notification = builder
      .setStyle(
        Notification.MessagingStyle(me)
          .setConversationTitle("CSE-A $tag")
          .setGroupConversation(true)
          .addMessage(text, now, prof)
      )
      .build()

    @Suppress("DEPRECATION")
    val sbn = StatusBarNotification(
      "com.whatsapp", "com.whatsapp", tag.hashCode(), tag,
      Process.myUid(), Process.myPid(), 0, notification, Process.myUserHandle(), now
    )
    val notifId = stableNotificationId(sbn.key)
    var sourceCancelled = false
    NotificationEngine.serial {
      engine.onPosted(
        sbn = sbn,
        source = SourceController { key ->
          sourceCancelled = (key == sbn.key)
          sourceCancelled
        },
        allowAlert = true
      )
    }
    assertTrue("Expected source notification to be cancelled on REPOST_ATTUNE", sourceCancelled)
    val expectedTag = NotificationEngine.TAG_PRIORITY_PREFIX + notifId
    val posted = manager.activeNotifications.firstOrNull { it.tag == expectedTag }
    assertNotNull("Expected Attune priority notification $expectedTag to be active", posted)
    val entryId = posted!!.notification.extras.getString(NotificationEngine.EXTRA_ENTRY_ID)
    assertNotNull(entryId)
    return notifId to entryId!!
  }

  @Test
  fun priorityMessageWithContentIntentRepostsAndNotImportantActionHoldsIt() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val restore = grantListenerAndPostPermission(context)
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val previousEnabled = NotificationAdaptationSettings.isEnabled(context)
    NotificationAdaptationSettings.setEnabled(context, true)
    AttuneNotificationChannels.ensure(context)

    val engine = NotificationEngine.get(context)
    var notifId: String? = null
    try {
      val (id, entryId) = postPriorityWithActions(
        context, manager, engine,
        tag = "test-repost-${System.nanoTime()}",
        text = "Exam hall changed to B-204 tomorrow"
      )
      notifId = id

      val notImportant = NotificationEngine.serial {
        engine.feedback(entryId, FeedbackKind.MARKED_NOT_IMPORTANT)
      }
      assertNotNull(notImportant)
      assertEquals("HELD", notImportant!!["verdict"])

      val expectedTag = NotificationEngine.TAG_PRIORITY_PREFIX + id
      assertFalse(
        "Priority notification should be cancelled after MARKED_NOT_IMPORTANT",
        manager.activeNotifications.any { it.tag == expectedTag }
      )
    } finally {
      notifId?.let { id -> NotificationEngine.serial { engine.delete(id) } }
      NotificationAdaptationSettings.setEnabled(context, previousEnabled)
      restore()
    }
  }

  @Test
  fun replyAndMarkAsReadForwardThroughSourcePendingIntents() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val restore = grantListenerAndPostPermission(context)
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    val previousEnabled = NotificationAdaptationSettings.isEnabled(context)
    NotificationAdaptationSettings.setEnabled(context, true)
    AttuneNotificationChannels.ensure(context)

    val replyActionName = "app.attune.test.REMOTE_REPLY"
    val markReadActionName = "app.attune.test.MARK_READ"
    val replyLatch = CountDownLatch(1)
    val readLatch = CountDownLatch(1)
    var receivedReply: String? = null

    val receiver = object : BroadcastReceiver() {
      override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
          replyActionName -> {
            receivedReply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("reply_key")?.toString()
            replyLatch.countDown()
          }
          markReadActionName -> readLatch.countDown()
        }
      }
    }
    val filter = IntentFilter().apply {
      addAction(replyActionName)
      addAction(markReadActionName)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
    } else {
      @Suppress("DEPRECATION")
      context.registerReceiver(receiver, filter)
    }

    val engine = NotificationEngine.get(context)
    val createdIds = mutableListOf<String>()
    try {
      val (notif1, entry1) = postPriorityWithActions(
        context, manager, engine,
        tag = "act-reply-${System.nanoTime()}",
        text = "Exam hall changed to B-204 tomorrow",
        replyActionName = replyActionName,
        markReadActionName = markReadActionName
      )
      createdIds.add(notif1)
      val replyResult = NotificationEngine.serial { engine.reply(entry1, "On my way") }
      assertEquals("sent", replyResult)
      assertTrue("Expected RemoteInput broadcast to receive reply", replyLatch.await(3, TimeUnit.SECONDS))
      assertEquals("On my way", receivedReply)
      val repliedEntry = NotificationEngine.serial { engine.inboxList(50).firstOrNull { it["id"] == entry1 } }
      assertEquals("REPLIED", repliedEntry?.get("state"))
      assertFalse(manager.activeNotifications.any { it.tag == NotificationEngine.TAG_PRIORITY_PREFIX + notif1 })

      val (notif2, entry2) = postPriorityWithActions(
        context, manager, engine,
        tag = "act-read-${System.nanoTime()}",
        text = "Lab shifted to room 305 today",
        replyActionName = replyActionName,
        markReadActionName = markReadActionName
      )
      createdIds.add(notif2)
      val readResult = NotificationEngine.serial { engine.markRead(entry2) }
      assertTrue("Expected markRead to succeed", readResult)
      assertTrue("Expected Mark-as-read broadcast to fire", readLatch.await(3, TimeUnit.SECONDS))
      val readEntry = NotificationEngine.serial { engine.inboxList(50).firstOrNull { it["id"] == entry2 } }
      assertEquals("OPENED", readEntry?.get("state"))
      assertFalse(manager.activeNotifications.any { it.tag == NotificationEngine.TAG_PRIORITY_PREFIX + notif2 })
    } finally {
      runCatching { context.unregisterReceiver(receiver) }
      createdIds.forEach { id -> NotificationEngine.serial { engine.delete(id) } }
      NotificationAdaptationSettings.setEnabled(context, previousEnabled)
      restore()
    }
  }
}

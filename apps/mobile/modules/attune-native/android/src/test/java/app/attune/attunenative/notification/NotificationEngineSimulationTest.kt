package app.attune.attunenative.notification

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Process
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import java.io.File
import javax.crypto.KeyGenerator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Full-orchestration JVM tests for [NotificationEngine] using Robolectric's NotificationManager
 * and a JVM AES-256-GCM cipher: covers repost/digest/keep routing, rollback on cancelSource
 * failure, 60s burst cooldown, user-answered detection, removal sync, and process-restart fallback.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationEngineSimulationTest {
  private lateinit var app: Application
  private lateinit var context: Context
  private lateinit var manager: NotificationManager
  private lateinit var storageDir: File
  private lateinit var historyFile: File
  private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private val cipher = AesGcmPayloadCipher { key }
  private var now = 1_800_000_000_000L

  @Before
  fun setUp() {
    app = ApplicationProvider.getApplicationContext()
    context = app
    manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    storageDir = File.createTempFile("attune-engine-sim", "").apply { delete(); mkdirs() }
    historyFile = File(storageDir, "attune_history.json")
    PendingActionRegistry.clear()

    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val component = ComponentName(context, AttuneNotificationListenerService::class.java).flattenToString()
    Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", component)
    NotificationAdaptationSettings.setEnabled(context, true)
    AttuneNotificationChannels.ensure(context)
  }

  @After
  fun tearDown() {
    PendingActionRegistry.clear()
    NotificationAdaptationSettings.setEnabled(context, false)
    Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
    storageDir.deleteRecursively()
  }

  private fun newEngine(): NotificationEngine = NotificationEngine(
    context = context,
    cipher = cipher,
    storageDir = storageDir,
    historyFile = historyFile,
    nowMs = { now },
    contextSignalProvider = { NotificationContextSignal() }
  )

  private fun messagingSbn(
    pkg: String = "com.whatsapp",
    tag: String = "chat-1",
    conversation: String = "CSE-A",
    sender: String = "Prof. Mehta",
    messages: List<Pair<String, Boolean>> = listOf("Exam hall changed to B-204 tomorrow" to false),
    withContentIntent: Boolean = true,
    withActions: Boolean = false
  ): StatusBarNotification {
    val me = Person.Builder().setName("Aman").setKey("self-1").build()
    val other = Person.Builder().setName(sender).setKey("sender-$sender").build()
    val style = Notification.MessagingStyle(me)
      .setConversationTitle(conversation)
      .setGroupConversation(true)
    messages.forEachIndexed { idx, (text, isSelf) ->
      style.addMessage(text, now + idx * 100L, if (isSelf) me else other)
    }

    val builder = Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setStyle(style)
    if (withContentIntent) {
      builder.setContentIntent(
        PendingIntent.getActivity(
          context, tag.hashCode(),
          Intent(Intent.ACTION_MAIN).setPackage(pkg),
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
      )
    }
    if (withActions) {
      val replyPending = PendingIntent.getBroadcast(
        context, (tag + "reply").hashCode(),
        Intent("app.attune.sim.REPLY").setPackage(context.packageName),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
      )
      builder.addAction(
        Notification.Action.Builder(
          Icon.createWithResource(context, android.R.drawable.ic_menu_send),
          "Reply",
          replyPending
        ).addRemoteInput(RemoteInput.Builder("reply").setAllowFreeFormInput(true).build()).build()
      )
    }
    @Suppress("DEPRECATION")
    return StatusBarNotification(
      pkg, pkg, tag.hashCode(), tag,
      Process.myUid(), Process.myPid(), 0, builder.build(), Process.myUserHandle(), now
    )
  }

  @Test
  fun priorityMessageRepostsAndEnforcesMinuteCooldownThenQuietChannel() {
    val engine = newEngine()
    val sbn1 = messagingSbn(tag = "chat-prio", messages = listOf("Exam hall changed to B-204 tomorrow" to false))
    var cancelled1 = false
    engine.onPosted(sbn1, SourceController { cancelled1 = true; true })
    assertTrue(cancelled1)

    val id = stableNotificationId(sbn1.key)
    val expectedTag = NotificationEngine.TAG_PRIORITY_PREFIX + id
    val posted1 = manager.activeNotifications.firstOrNull { it.tag == expectedTag }
    assertNotNull(posted1)
    assertEquals(AttuneNotificationChannels.PRIORITY, posted1!!.notification.channelId)

    // Identical repost is dropped as duplicate.
    var cancelledDup = false
    engine.onPosted(sbn1, SourceController { cancelledDup = true; true })
    assertFalse(cancelledDup)

    // New urgent message in same chat within 60s uses silent PRIORITY_QUIET channel.
    now += 20_000L
    val sbn2 = messagingSbn(tag = "chat-prio", messages = listOf("Viva moved to 3 pm today" to false))
    var cancelled2 = false
    engine.onPosted(sbn2, SourceController { cancelled2 = true; true })
    assertTrue(cancelled2)
    val posted2 = manager.activeNotifications.firstOrNull { it.tag == expectedTag }
    assertEquals(AttuneNotificationChannels.PRIORITY_QUIET, posted2?.notification?.channelId)
    assertEquals(2, engine.inboxList(50).size)
  }

  @Test
  fun repostRollsBackCleanlyWhenSourceCancellationFails() {
    val engine = newEngine()
    val sbn = messagingSbn(tag = "chat-rollback")
    engine.onPosted(sbn, SourceController { false })

    val id = stableNotificationId(sbn.key)
    assertNull(manager.activeNotifications.firstOrNull { it.tag == NotificationEngine.TAG_PRIORITY_PREFIX + id })
    assertTrue(engine.inboxList(50).isEmpty())
    val record = engine.getRecords(10).single()
    assertEquals("KEEP_ORIGINAL", record["adaptation"])
    assertEquals("source_changed", record["adaptationReason"])
  }

  @Test
  fun lowPriorityPromoCancelsToDigestAndBundledMessagesStayOriginal() {
    val engine = newEngine()
    val promo = messagingSbn(
      pkg = "com.myntra.android",
      tag = "promo-1",
      conversation = "Deals",
      sender = "Shop",
      messages = listOf("FLAT 60% OFF flash sale ends tonight, buy now" to false)
    )
    var promoCancelled = false
    engine.onPosted(promo, SourceController { promoCancelled = true; true })
    assertTrue(promoCancelled)
    assertNotNull(manager.activeNotifications.firstOrNull { it.tag == NotificationEngine.TAG_DIGEST })
    assertEquals("HELD", engine.inboxList(50).single()["verdict"])

    // Multiple unread messages from others in a bundle must be kept in original app.
    val bundled = messagingSbn(
      tag = "bundle-1",
      messages = listOf(
        "Exam hall changed to B-204" to false,
        "lol" to false
      )
    )
    var bundleCancelled = false
    engine.onPosted(bundled, SourceController { bundleCancelled = true; true })
    assertFalse(bundleCancelled)
    val bundleRecord = engine.getRecords(10).first { it["id"] == stableNotificationId(bundled.key) }
    assertEquals("KEEP_ORIGINAL", bundleRecord["adaptation"])
    assertEquals("bundled_original", bundleRecord["adaptationReason"])

    // Unconfirmed questions must stay in original app even with schedule keywords.
    val question = messagingSbn(
      tag = "question-1",
      messages = listOf("Is tomorrow's interview at 3 pm or 4 pm?" to false)
    )
    var questionCancelled = false
    engine.onPosted(question, SourceController { questionCancelled = true; true })
    assertFalse(questionCancelled)
    val questionRecord = engine.getRecords(10).first { it["id"] == stableNotificationId(question.key) }
    assertEquals("KEEP_ORIGINAL", questionRecord["adaptation"])
  }

  @Test
  fun userAnsweredAndSourceRemovalSyncInboxAndCancelPriorityAlert() {
    val engine = newEngine()
    val sbn = messagingSbn(tag = "chat-sync")
    engine.onPosted(sbn, SourceController { true })
    val id = stableNotificationId(sbn.key)
    assertNotNull(manager.activeNotifications.firstOrNull { it.tag == NotificationEngine.TAG_PRIORITY_PREFIX + id })

    // Owner replies in source chat -> active entry marked REPLIED, alert cancelled.
    now += 5_000L
    val answered = messagingSbn(
      tag = "chat-sync",
      messages = listOf("Exam hall changed to B-204 tomorrow" to false, "Got it" to true)
    )
    engine.onPosted(answered, SourceController { true })
    assertNull(manager.activeNotifications.firstOrNull { it.tag == NotificationEngine.TAG_PRIORITY_PREFIX + id })
    assertEquals("REPLIED", engine.inboxList(50).single()["state"])

    // Next priority message followed by source app withdrawal -> READ_ELSEWHERE.
    now += 70_000L
    val next = messagingSbn(tag = "chat-sync", messages = listOf("Lab shifted to room 305 today" to false))
    engine.onPosted(next, SourceController { true })
    assertNotNull(manager.activeNotifications.firstOrNull { it.tag == NotificationEngine.TAG_PRIORITY_PREFIX + id })
    engine.onRemoved(next, NotificationListenerService.REASON_APP_CANCEL)
    assertNull(manager.activeNotifications.firstOrNull { it.tag == NotificationEngine.TAG_PRIORITY_PREFIX + id })
    assertEquals("READ_ELSEWHERE", engine.inboxList(50).first()["state"])
  }

  @Test
  fun processRestartPreservesEncryptedInboxAndFallsBackHonestlyForActions() {
    val engine1 = newEngine()
    val sbn = messagingSbn(
      tag = "chat-restart",
      messages = listOf("Exam hall changed to B-204 tomorrow" to false),
      withActions = true
    )
    engine1.onPosted(sbn, SourceController { true })
    val entryId = engine1.inboxList(50).single()["id"] as String
    assertEquals(true, engine1.inboxList(50).single()["canReply"])

    // Simulate process death: PendingIntent handles are lost, encrypted files remain.
    PendingActionRegistry.clear()
    val engine2 = newEngine()
    val restored = engine2.inboxList(50).single()
    assertEquals(entryId, restored["id"])
    assertEquals(false, restored["canReply"])
    assertEquals(false, restored["canOpenOriginal"])
    assertEquals("unavailable", engine2.reply(entryId, "On my way"))
    assertFalse(engine2.markRead(entryId))

    // Delete & clearAll remove everything cleanly.
    assertTrue(engine2.delete(entryId))
    assertTrue(engine2.inboxList(50).isEmpty())
    assertTrue(engine2.clearAll())
    assertFalse(File(storageDir, "attune_notification_inbox.bin").exists())
  }

  @Test
  fun attuneHistoryNeverPersistsRawMessageTextSenderOrConversationTitle() {
    val engine = newEngine()
    val secretMsg = "Secret viva PIN 99412 at Room Z-99"
    val secretSender = "Dr. Ananya SecretSender"
    val secretChat = "Confidential Group Chat 42"
    val secretLow = "Private coupon code ATTUNE777"

    engine.onPosted(
      messagingSbn(
        tag = "priv-high",
        sender = secretSender,
        conversation = secretChat,
        messages = listOf(secretMsg to false)
      ),
      SourceController { true }
    )
    engine.onPosted(
      messagingSbn(
        tag = "priv-low",
        sender = secretSender,
        conversation = secretChat,
        messages = listOf(secretLow to false)
      ),
      SourceController { true }
    )

    val historyJson = File(storageDir, "attune_history.json").readText()
    assertTrue(historyJson.contains("\"notifications\""))
    assertEquals(2, engine.getRecords(10).size)
    assertFalse(historyJson.contains(secretMsg))
    assertFalse(historyJson.contains(secretLow))
    assertFalse(historyJson.contains(secretSender))
    assertFalse(historyJson.contains(secretChat))
  }

  @Test
  fun gmailInterviewEmailWithSubjectAndBigTextIsElevatedToPriorityInbox() {
    val engine = newEngine()
    val openIntent = android.app.PendingIntent.getActivity(
      context, 99, android.content.Intent(android.content.Intent.ACTION_MAIN).setPackage(context.packageName),
      android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
    )
    val notification = android.app.Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setContentTitle("TUSHAR SAHARAN")
      .setContentText("IMPORTANT INTERVIEW DETAIL")
      .setStyle(android.app.Notification.BigTextStyle().bigText("IMPORTANT INTERVIEW DETAIL\nyour interview scheduled tomorrow at 4 pm"))
      .setContentIntent(openIntent)
      .build()
    val sbn = android.service.notification.StatusBarNotification(
      "com.google.android.gm", "com.google.android.gm", 404, "gmail-interview",
      0, 0, 0, notification, android.os.Process.myUserHandle(), now
    )
    var cancelledSource = false
    engine.onPosted(sbn, SourceController { cancelledSource = true; true })

    assertTrue(cancelledSource)
    val entry = engine.inboxList(10).single()
    assertEquals("PRIORITY", entry["verdict"])
    assertTrue((entry["score"] as Int) >= NotificationAdaptationPolicy.HIGH_SCORE_THRESHOLD)
    val record = engine.getRecords(10).single()
    assertEquals("REPOST_ATTUNE", record["adaptation"])
    assertEquals("TIME_SENSITIVE", record["semanticIntent"])
  }

  private fun NotificationEngine.getRecords(limit: Int): List<Map<String, Any?>> =
    NotificationEngine::class.java.getDeclaredField("history").let { field ->
      field.isAccessible = true
      val store = field.get(this) as app.attune.attunenative.history.NativeHistoryStore
      store.notificationRecords(limit).map { it.toMap() }
    }
}

package app.attune.attunenative.notification

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import java.io.File
import javax.crypto.KeyGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Verifies Android API-level compatibility across minSdk 24..35 branches and enforces
 * static + runtime logcat zero-leakage guarantees across Kotlin and JS notification files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 28, 33, 34, 35])
class NotificationLogcatAndApiMatrixTest {
  @Test
  fun notificationParserAndHealthRespectApiBranchBehaviorAcrossSdk24To35() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val context: Context = app

    @Suppress("DEPRECATION")
    val legacyBuilder = Notification.Builder(context)
      .setSmallIcon(android.R.drawable.ic_dialog_info)

    val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      val me = Person.Builder().setName("Aman").setKey("self-1").build()
      val prof = Person.Builder().setName("Prof").setKey("prof-1").build()
      legacyBuilder.setStyle(
        Notification.MessagingStyle(me)
          .setConversationTitle("CSE-A")
          .setGroupConversation(true)
          .addMessage("Exam hall changed to B-204 tomorrow", 1_000L, prof)
      ).build()
    } else {
      legacyBuilder.setContentTitle("CSE-A")
        .setContentText("Exam hall changed to B-204 tomorrow")
        .build()
    }

    val parsed = AndroidNotificationParser.parse(notification, "com.whatsapp", 2_000L)
    assertEquals("Exam hall changed to B-204 tomorrow", parsed.latestTextForScoring)
    assertFalse(parsed.latestIsFromUser)

    val before = NotificationListenerHealth.snapshot(context)
    @Suppress("UNCHECKED_CAST")
    val beforeIssues = before["issues"] as List<String>
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      assertFalse(before["postPermission"] as Boolean)
      assertTrue("post_permission_missing" in beforeIssues)
      shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
      val after = NotificationListenerHealth.snapshot(context)
      assertTrue(after["postPermission"] as Boolean)
    } else {
      assertTrue(before["postPermission"] as Boolean)
      assertFalse("post_permission_missing" in beforeIssues)
    }
  }

  @Test
  @Config(sdk = [35])
  fun sourceAuditAndShadowLogEnforceZeroLogcatLeakageAcrossNativeAndJsBridge() {
    val root = generateSequence(File(System.getProperty("user.dir") ?: ".").canonicalFile) { it.parentFile }
      .firstOrNull { File(it, "apps/mobile/modules/attune-native/android").isDirectory }
      ?: error("Repo root not found")

    // 1. Static source audit across Kotlin notification package + RN bridge + JS notification layer.
    val kotlinNotifDir = File(
      root,
      "apps/mobile/modules/attune-native/android/src/main/java/app/attune/attunenative/notification"
    )
    val loggerPattern = Regex("""\bLog\.[vdiew]|println\(""")
    val allowedKotlinLogger = setOf("AndroidNotificationSemanticModel.kt")
    val unexpectedKotlinLogs = kotlinNotifDir.listFiles { f -> f.extension == "kt" }!!.flatMap { file ->
      file.readLines().mapIndexedNotNull { idx, line ->
        if (loggerPattern.containsMatchIn(line) && file.name !in allowedKotlinLogger) {
          "${file.name}:${idx + 1}: $line"
        } else {
          null
        }
      }
    }
    assertTrue("Unexpected logger calls in notification package: $unexpectedKotlinLogs", unexpectedKotlinLogs.isEmpty())

    val bridgeFile = File(root, "apps/mobile/modules/attune-native/android/src/main/java/app/attune/attunenative/AttuneNativeModule.kt")
    val bridgeLogs = bridgeFile.readLines().mapIndexedNotNull { idx, line ->
      if (loggerPattern.containsMatchIn(line)) "AttuneNativeModule.kt:${idx + 1}: $line" else null
    }
    assertTrue("Unexpected logger calls in AttuneNativeModule: $bridgeLogs", bridgeLogs.isEmpty())

    val consolePattern = Regex("""\bconsole\.(log|warn|error|info|debug)\b""")
    val jsFiles = listOf(
      "apps/mobile/src/app/feature/notify.tsx",
      "apps/mobile/src/components/NotifyCards.tsx",
      "apps/mobile/src/components/FeatureMenu.tsx",
      "apps/mobile/src/components/FeaturePanelButtons.tsx",
      "apps/mobile/src/state/notifyMapping.ts",
      "apps/mobile/src/state/nativeHydration.ts"
    )
    val unexpectedJsLogs = jsFiles.flatMap { rel ->
      File(root, rel).readLines().mapIndexedNotNull { idx, line ->
        if (consolePattern.containsMatchIn(line)) "$rel:${idx + 1}: $line" else null
      }
    }
    assertTrue("Unexpected console logging in JS notification layer: $unexpectedJsLogs", unexpectedJsLogs.isEmpty())

    // 1b. Static no-network / no-upload gate across native notification package + notification JS files.
    val networkPattern = Regex(
      """\b(java\.net\.|javax\.net\.|HttpURLConnection|okhttp3?|retrofit2|io\.ktor|Socket\(|fetch\(|XMLHttpRequest|WebSocket|axios)\b"""
    )
    val unexpectedNetworkCalls = (
      kotlinNotifDir.listFiles { f -> f.extension == "kt" }!!.map { "notification/${it.name}" to it } +
        jsFiles.map { it to File(root, it) }
      ).flatMap { (label, file) ->
      file.readLines().mapIndexedNotNull { idx, line ->
        if (networkPattern.containsMatchIn(line)) "$label:${idx + 1}: $line" else null
      }
    }
    assertTrue("Unexpected network/upload references in notification stack: $unexpectedNetworkCalls", unexpectedNetworkCalls.isEmpty())

    // 2. Runtime ShadowLog verification during NotificationEngine execution with sensitive payloads.
    ShadowLog.clear()
    val app = ApplicationProvider.getApplicationContext<Application>()
    val storageDir = File.createTempFile("attune-logcat", "").apply { delete(); mkdirs() }
    val historyFile = File(storageDir, "attune_history.json")
    try {
      val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
      val cipher = AesGcmPayloadCipher { key }
      val engine = NotificationEngine(
        context = app,
        cipher = cipher,
        storageDir = storageDir,
        historyFile = historyFile,
        nowMs = { 1_700_000_000_000L },
        contextSignalProvider = { NotificationContextSignal() }
      )
      NotificationAdaptationSettings.setEnabled(app, true)
      AttuneNotificationChannels.ensure(app)

      val secretText = "Confidential Viva Token 88321 in Room Z1"
      val secretSender = "Prof. Confidential"
      val secretChat = "Secret Thesis Chat"
      val me = Person.Builder().setName("Aman").setKey("self").build()
      val other = Person.Builder().setName(secretSender).setKey("other").build()
      val notif = Notification.Builder(app, AttuneNotificationChannels.PRIORITY)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setStyle(
          Notification.MessagingStyle(me)
            .setConversationTitle(secretChat)
            .setGroupConversation(true)
            .addMessage(secretText, 1_700_000_000_000L, other)
        ).build()
      @Suppress("DEPRECATION")
      val sbn = StatusBarNotification(
        "com.whatsapp", "com.whatsapp", 99, "log-audit",
        Process.myUid(), Process.myPid(), 0, notif, Process.myUserHandle(), 1_700_000_000_000L
      )
      engine.onPosted(sbn, SourceController { true })

      val logs = ShadowLog.getLogs().joinToString("\n") { "${it.tag}:${it.msg}:${it.throwable?.message}" }
      assertFalse("Logcat leaked message text", logs.contains(secretText))
      assertFalse("Logcat leaked sender name", logs.contains(secretSender))
      assertFalse("Logcat leaked conversation title", logs.contains(secretChat))
    } finally {
      NotificationAdaptationSettings.setEnabled(app, false)
      storageDir.deleteRecursively()
    }
  }

  @Test
  @Config(sdk = [24, 26, 31, 35])
  fun engineRepostDigestAndClearAllWorkAcrossSdk24To35IncludingPreChannelAndReplyMutability() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val context: Context = app
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
    val storageDir = File.createTempFile("attune-engine-sdk", "").apply { delete(); mkdirs() }
    val historyFile = File(storageDir, "attune_history.json")
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
      }
      val component = android.content.ComponentName(context, AttuneNotificationListenerService::class.java).flattenToString()
      android.provider.Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", component)
      NotificationAdaptationSettings.setEnabled(context, true)
      AttuneNotificationChannels.ensure(context)
      assertTrue(AttuneNotificationChannels.isEnabled(context, AttuneNotificationChannels.PRIORITY))
      assertTrue(AttuneNotificationChannels.isEnabled(context, AttuneNotificationChannels.DIGEST))

      val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
      val engine = NotificationEngine(
        context = context,
        cipher = AesGcmPayloadCipher { key },
        storageDir = storageDir,
        historyFile = historyFile,
        nowMs = { 1_700_000_000_000L },
        contextSignalProvider = { NotificationContextSignal() }
      )

      val contentIntent = android.app.PendingIntent.getActivity(
        context, 10, android.content.Intent(android.content.Intent.ACTION_MAIN).setPackage(context.packageName),
        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
      )
      val replyPending = android.app.PendingIntent.getBroadcast(
        context, 11, android.content.Intent("test.REPLY").setPackage(context.packageName),
        android.app.PendingIntent.FLAG_UPDATE_CURRENT or
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) android.app.PendingIntent.FLAG_MUTABLE else 0
      )
      val replyAction = Notification.Action.Builder(
        android.graphics.drawable.Icon.createWithResource(context, android.R.drawable.ic_menu_send),
        "Reply",
        replyPending
      ).addRemoteInput(android.app.RemoteInput.Builder("k").build()).build()

      @Suppress("DEPRECATION")
      val prioBuilder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      } else {
        Notification.Builder(context)
      }
      @Suppress("DEPRECATION")
      val prioNotif = prioBuilder
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("CSE-A")
        .setContentText("Exam hall changed to B-204 tomorrow")
        .setContentIntent(contentIntent)
        .addAction(replyAction)
        .build()
      @Suppress("DEPRECATION")
      val prioSbn = StatusBarNotification(
        "com.whatsapp", "com.whatsapp", 1, "sdk-prio",
        Process.myUid(), Process.myPid(), 0, prioNotif, Process.myUserHandle(), 1_700_000_000_000L
      )
      engine.onPosted(prioSbn, SourceController { true })
      val reposted = manager.activeNotifications.firstOrNull {
        it.tag == NotificationEngine.TAG_PRIORITY_PREFIX + stableNotificationId(prioSbn.key)
      }
      assertTrue("Priority notification must be posted cleanly on SDK ${Build.VERSION.SDK_INT}", reposted != null)
      assertTrue(
        "Reply action must be attached on SDK ${Build.VERSION.SDK_INT}",
        reposted!!.notification.actions?.any { it.title == "Reply" } == true
      )

      assertTrue("clearAll must clean inbox, people, history, and own notifications", engine.clearAll())
      assertTrue(engine.inboxList(50).isEmpty())
      assertTrue(engine.peopleList().isEmpty())
      assertTrue(manager.activeNotifications.isEmpty())
      assertFalse(File(storageDir, "attune_notification_people.bin").exists())
      assertFalse(File(storageDir, "attune_notification_inbox.bin").exists())
      assertTrue(org.json.JSONObject(historyFile.readText()).getJSONArray("notifications").length() == 0)
    } finally {
      android.provider.Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
      NotificationAdaptationSettings.setEnabled(context, false)
      storageDir.deleteRecursively()
    }
  }
}

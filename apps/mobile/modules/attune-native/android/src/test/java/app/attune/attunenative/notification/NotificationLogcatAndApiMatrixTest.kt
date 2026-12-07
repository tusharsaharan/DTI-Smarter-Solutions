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
      "apps/mobile/src/state/notifyMapping.ts",
      "apps/mobile/src/state/nativeHydration.ts"
    )
    val unexpectedJsLogs = jsFiles.flatMap { rel ->
      File(root, rel).readLines().mapIndexedNotNull { idx, line ->
        if (consolePattern.containsMatchIn(line)) "$rel:${idx + 1}: $line" else null
      }
    }
    assertTrue("Unexpected console logging in JS notification layer: $unexpectedJsLogs", unexpectedJsLogs.isEmpty())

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
}

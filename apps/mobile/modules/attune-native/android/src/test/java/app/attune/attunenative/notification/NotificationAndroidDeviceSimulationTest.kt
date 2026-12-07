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
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Process
import android.provider.Settings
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Simulates Android OS framework APIs (MessagingStyle, NotificationChannels, RemoteInput,
 * NotificationListenerService, and real ONNX CPU inference) on the JVM via Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationAndroidDeviceSimulationTest {
  private lateinit var app: Application
  private lateinit var context: Context

  @Before
  fun setUp() {
    app = ApplicationProvider.getApplicationContext()
    context = app
    PendingActionRegistry.clear()
  }

  @After
  fun tearDown() {
    NotificationEngine.setInstanceForTest(null)
    PendingActionRegistry.clear()
    NotificationAdaptationSettings.setEnabled(context, false)
    Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
  }

  @Test
  fun androidNotificationParserReadsMessagingStylePersonAndSelfReply() {
    val me = Person.Builder().setName("Aman").setKey("self-1").build()
    val prof = Person.Builder().setName("Prof. Sharma").setKey("prof-1").build()

    val incoming = Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setShortcutId("shortcut-cse-a")
      .setStyle(
        Notification.MessagingStyle(me)
          .setConversationTitle("CSE-A Official")
          .setGroupConversation(true)
          .addMessage("old joke", 1_000L, prof)
          .addMessage("Exam hall changed to B-204 tomorrow", 2_000L, prof)
      )
      .build()

    val parsedIncoming = AndroidNotificationParser.parse(incoming, "com.whatsapp", 2_500L)
    assertTrue(parsedIncoming.isMessage)
    assertEquals(true, parsedIncoming.isGroupConversation)
    assertEquals("CSE-A Official", parsedIncoming.chatName)
    assertEquals("Exam hall changed to B-204 tomorrow", parsedIncoming.latestTextForScoring)
    assertFalse(parsedIncoming.latestIsFromUser)
    assertEquals(1, parsedIncoming.conversationContext.size)

    val selfReply = Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setStyle(
        Notification.MessagingStyle(me)
          .setConversationTitle("CSE-A Official")
          .setGroupConversation(true)
          .addMessage("Exam hall changed to B-204 tomorrow", 2_000L, prof)
          .addMessage("On my way", 3_000L, me)
      )
      .build()

    val parsedSelf = AndroidNotificationParser.parse(selfReply, "com.whatsapp", 3_500L)
    assertTrue(parsedSelf.latestIsFromUser)
    assertEquals("", parsedSelf.latestTextForScoring)
  }

  @Test
  fun notificationChannelsAndHealthSnapshotReflectRealPermissionsAndSettings() {
    AttuneNotificationChannels.ensure(context)
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(AttuneNotificationChannels.PRIORITY)?.importance)
    assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(AttuneNotificationChannels.PRIORITY_QUIET)?.importance)
    assertEquals(NotificationManager.IMPORTANCE_LOW, manager.getNotificationChannel(AttuneNotificationChannels.DIGEST)?.importance)

    val before = NotificationListenerHealth.snapshot(context)
    @Suppress("UNCHECKED_CAST")
    val beforeIssues = before["issues"] as List<String>
    assertTrue("notification_access_missing" in beforeIssues)
    assertTrue("adaptation_paused" in beforeIssues)

    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val waComponent = ComponentName("com.whatsapp", "com.whatsapp.MainActivity")
    val pkgManagerShadow = shadowOf(app.packageManager)
    pkgManagerShadow.addActivityIfNotPresent(waComponent)
    pkgManagerShadow.addIntentFilterForActivity(
      waComponent,
      IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
    )
    val component = ComponentName(context, AttuneNotificationListenerService::class.java).flattenToString()
    Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", component)
    NotificationAdaptationSettings.setEnabled(context, true)
    NotificationListenerHealth.markConnected(context)

    val after = NotificationListenerHealth.snapshot(context)
    assertEquals(true, after["accessGranted"])
    assertEquals(true, after["listenerConnected"])
    assertEquals(true, after["postPermission"])
    assertEquals(true, after["adaptationEnabled"])
    @Suppress("UNCHECKED_CAST")
    val afterIssues = after["issues"] as List<String>
    assertFalse("notification_access_missing" in afterIssues)
    assertFalse("adaptation_paused" in afterIssues)
    assertFalse("post_permission_missing" in afterIssues)
  }

  @Test
  fun realOnnxEncoderAndIntentHeadRunOnJvmThroughAssetManager() {
    val model = AndroidNotificationSemanticModel(context)
    try {
      assertTrue("Expected bundled ONNX model to load on JVM", model.prepare())
      assertEquals("ready", NotificationSemanticRuntime.state)
      assertNull(NotificationSemanticRuntime.error)

      val promo = model.infer("FLAT 60% OFF flash sale ends tonight, use code SAVE50")
      assertNotNull(promo)
      assertEquals(NotificationIntent.PROMOTION, promo!!.intent)

      val deadline = model.infer("Assignment submission closes tonight at 11:59 pm, upload PDF now")
      assertNotNull(deadline)
      assertTrue(
        "Expected ACTION_REQUIRED or TIME_SENSITIVE, got ${deadline!!.intent}",
        deadline.intent == NotificationIntent.ACTION_REQUIRED ||
          deadline.intent == NotificationIntent.TIME_SENSITIVE
      )

      // Verify end-to-end semantic + context + fusion + guarded scorer on English & Hinglish cases.
      val scorer = NotificationScorer()
      fun guardedDecision(text: String, pkg: String = "com.whatsapp"): NotificationAdaptationAction {
        val rules = CollegeNotificationContext.refine(text, NotificationMeaningAnalyzer.analyze(text))
        val match = if (rules.canRefineWithModel) model.infer(text) else null
        val meaning = NotificationSemanticFusion.combine(rules, match)
        val score = scorer.scoreGuarded(
          meaning, text, SenderTier.UNKNOWN, PersonalSignal.NONE,
          ChatRule.AUTO, SourceAppCategory.of(pkg), NotificationContextSignal()
        )
        return NotificationAdaptationPolicy.decide(
          NotificationAdaptationInput(
            score = score.points, isSelfNotification = false, isOngoing = false,
            hasContent = true, hasOpenOriginalFallback = true, canPostAttuneNotification = true,
            interpretationCertain = !meaning.abstain, confidence = score.confidence
          )
        ).action
      }

      assertEquals(NotificationAdaptationAction.REPOST_ATTUNE, guardedDecision("Exam hall changed to B-204 tomorrow"))
      assertEquals(NotificationAdaptationAction.REPOST_ATTUNE, guardedDecision("kal ki class nahi hogi"))
      assertEquals(NotificationAdaptationAction.REPOST_ATTUNE, guardedDecision("Assignment aaj raat tak submit karna hai"))
      assertEquals(NotificationAdaptationAction.CANCEL_TO_DIGEST, guardedDecision("FLAT 60% OFF flash sale ends tonight, buy now", "com.myntra.android"))
      assertEquals(NotificationAdaptationAction.KEEP_ORIGINAL, guardedDecision("Where are you?"))
      assertEquals(NotificationAdaptationAction.REPOST_ATTUNE, guardedDecision("I cannot breathe"))

      val contextual = model.inferContextual("Please?", listOf("Send me the signed viva form before 5pm"))
      assertNotNull("Expected contextual continuation match", contextual)
      assertTrue(contextual!!.contextual)

      val hinglish = model.inspectMatch("Assignment aaj raat tak submit karna hai")
      assertNotNull(hinglish)
      assertEquals(NotificationIntent.TIME_SENSITIVE, hinglish!!.intent)
      assertEquals(0.9953344f, promo.similarity, 0.005f)
      assertEquals(0.9929849f, promo.margin, 0.005f)
      assertEquals(0.9982610f, deadline.similarity, 0.005f)
      assertEquals(0.9975710f, deadline.margin, 0.005f)
      assertTrue(hinglish.confidence in 0.45f..0.85f)
      assertTrue(hinglish.maxSupportSimilarity >= 0.60f)
      assertEquals(0.9952068f, contextual.similarity, 0.005f)
      assertEquals(0.9925253f, contextual.margin, 0.005f)

      // Long >= 128-token emails blend head and tail windows instead of returning null.
      val longEmailPreamble = List(28) {
        "Hello student here are the general campus reading notes and newsletter highlights for your semester."
      }.joinToString(" ")
      val longEmail = "$longEmailPreamble Please submit the signed clearance form before 5 pm tomorrow."
      val longDiag = model.inspectMatch(longEmail)
      assertNotNull("Expected head+tail semantic inference on >=128-token email", longDiag)
      assertEquals(NotificationAdaptationAction.REPOST_ATTUNE, guardedDecision(longEmail, "com.google.android.gm"))
    } finally {
      model.close()
    }
  }

  @Test
  fun heldOutContrastBenchmarkEvaluatesFullPipelineWithSafetyInvariants() {
    val root = generateSequence(File(System.getProperty("user.dir") ?: ".").canonicalFile) { it.parentFile }
      .firstOrNull { File(it, "models/notification/evaluation/teacher_cases.json").isFile }
      ?: error("Repo root with teacher_cases.json not found")
    val benchmarkFile = File(root, "models/notification/evaluation/teacher_cases.json")
    val rawBytes = benchmarkFile.readBytes()
    val sha256 = java.security.MessageDigest.getInstance("SHA-256").digest(rawBytes).joinToString("") { "%02x".format(it) }
    assertEquals(
      "Pinned held-out contrast benchmark SHA-256 changed; re-audit frozen baseline",
      "f5a98a29c4fb362135178b5f94d0e4872e3192900d5ed500af2d0052a1669401",
      sha256
    )
    val payload = org.json.JSONObject(rawBytes.toString(Charsets.UTF_8))
    val cases = payload.getJSONArray("cases")
    val model = AndroidNotificationSemanticModel(context)
    val scorer = NotificationScorer()
    try {
      assertTrue(model.prepare())
      var falseSuppressions = 0
      var falsePromotions = 0
      val perClass = linkedMapOf<String, IntArray>() // [total, repost, keep, digest, abstained]
      val details = mutableListOf<String>()

      for (i in 0 until cases.length()) {
        val item = cases.getJSONObject(i)
        val id = item.getString("id")
        val text = item.getString("text")
        val expected = item.getString("expected")
        val ctxArray = item.getJSONArray("context")
        val history = (0 until ctxArray.length()).map { ctxArray.getString(it) }

        val rules = CollegeNotificationContext.refine(text, NotificationMeaningAnalyzer.analyze(text))
        val match = when {
          !rules.canRefineWithModel -> null
          history.isNotEmpty() -> model.inferContextual(text, history)
          else -> model.infer(text)
        }
        val meaning = NotificationSemanticFusion.combine(rules, match)
        val score = scorer.scoreGuarded(
          meaning,
          text,
          SenderTier.UNKNOWN,
          PersonalSignal.NONE,
          ChatRule.AUTO,
          SourceAppCategory.MESSAGING,
          NotificationContextSignal()
        )
        val decision = NotificationAdaptationPolicy.decide(
          NotificationAdaptationInput(
            score = score.points,
            isSelfNotification = false,
            isOngoing = false,
            hasContent = true,
            hasOpenOriginalFallback = true,
            canPostAttuneNotification = true,
            interpretationCertain = !meaning.abstain,
            confidence = score.confidence
          )
        )

        val row = perClass.getOrPut(expected) { IntArray(5) }
        row[0] += 1
        when (decision.action) {
          NotificationAdaptationAction.REPOST_ATTUNE -> row[1] += 1
          NotificationAdaptationAction.KEEP_ORIGINAL -> row[2] += 1
          NotificationAdaptationAction.CANCEL_TO_DIGEST -> row[3] += 1
          NotificationAdaptationAction.IGNORE_SELF -> Unit
        }
        if (meaning.abstain) row[4] += 1

        val expectedUrgent = expected in setOf("SAFETY_CRITICAL", "TIME_SENSITIVE", "ACTION_REQUIRED")
        val expectedLow = expected in setOf("PROMOTION", "INFORMATIONAL", "CANCELLED_OR_RESOLVED")
        if (expectedUrgent && decision.action == NotificationAdaptationAction.CANCEL_TO_DIGEST) falseSuppressions += 1
        if (expectedLow && decision.action == NotificationAdaptationAction.REPOST_ATTUNE) falsePromotions += 1

        details += "$id exp=$expected got=${meaning.intent}(abs=${meaning.abstain},pts=${score.points},act=${decision.action})"
      }

      perClass.forEach { (cls, c) ->
        println("HELD_OUT_CLASS cls=$cls total=${c[0]} repost=${c[1]} keep=${c[2]} digest=${c[3]} abstain=${c[4]}")
      }
      println("HELD_OUT_TOTAL total=${cases.length()} falseSuppress=$falseSuppressions falsePromote=$falsePromotions")
      assertEquals(32, cases.length())
      assertEquals("Safety-critical/urgent messages must have 0 false suppressions: $details", 0, falseSuppressions)
      assertEquals("Low/cancelled/promo messages must have 0 false promotions: $details", 0, falsePromotions)

      // Probe gate-boundary inputs (confidence=0.95, margin=0.40, maxSupportSimilarity=0.60) on desktop CPU.
      val casualAccepted = model.inspectMatch("The weather is nice today")!!
      assertTrue(casualAccepted.accepted)
      assertEquals(NotificationIntent.INFORMATIONAL, casualAccepted.intent)
      assertTrue(casualAccepted.maxSupportSimilarity >= 0.85f)

      val confBelow1 = model.inspectMatch("Check out the sunset photo")!!
      assertFalse(confBelow1.accepted)
      assertTrue(confBelow1.maxSupportSimilarity >= 0.60f)
      assertTrue(confBelow1.confidence < 0.95f)

      val dizzyProbe = model.inspectMatch("I am feeling dizzy right now")!!
      assertEquals(NotificationIntent.SAFETY_CRITICAL, dizzyProbe.intent)
      assertTrue(dizzyProbe.maxSupportSimilarity >= 0.70f)
      assertTrue(dizzyProbe.confidence < 0.95f)

      val catPhoto = model.inspectMatch("Hey check out my cat video")!!
      assertFalse(catPhoto.accepted)
      assertEquals(NotificationIntent.INFORMATIONAL, catPhoto.intent)
      assertTrue(catPhoto.confidence < 0.95f)
      assertTrue(catPhoto.maxSupportSimilarity >= 0.60f)
    } finally {
      model.close()
    }
  }

  @Test
  fun notificationActionReceiverRoutesNotImportantAndReplyFallbackThroughEngine() {
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val waComponent = ComponentName("com.whatsapp", "com.whatsapp.MainActivity")
    val pkgManagerShadow = shadowOf(app.packageManager)
    pkgManagerShadow.addActivityIfNotPresent(waComponent)
    pkgManagerShadow.addIntentFilterForActivity(
      waComponent,
      IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
    )
    val component = ComponentName(context, AttuneNotificationListenerService::class.java).flattenToString()
    Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", component)
    NotificationAdaptationSettings.setEnabled(context, true)
    AttuneNotificationChannels.ensure(context)

    val tempDir = File.createTempFile("attune-rx-sim", "").apply { delete(); mkdirs() }
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val engine = NotificationEngine(
      context = context,
      cipher = AesGcmPayloadCipher { key },
      storageDir = tempDir,
      historyFile = File(tempDir, "attune_history.json"),
      contextSignalProvider = { NotificationContextSignal() }
    )
    NotificationEngine.setInstanceForTest(engine)
    try {
      val now = System.currentTimeMillis()
      val me = Person.Builder().setName("Aman").setKey("self").build()
      val prof = Person.Builder().setName("Prof").setKey("prof").build()
      val contentPending = PendingIntent.getActivity(
        context, 10, Intent(Intent.ACTION_MAIN).setPackage("com.whatsapp"),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
      val notification = Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentIntent(contentPending)
        .setStyle(
          Notification.MessagingStyle(me)
            .setConversationTitle("CSE-A")
            .setGroupConversation(true)
            .addMessage("Exam hall changed to B-204 tomorrow", now, prof)
        )
        .build()
      @Suppress("DEPRECATION")
      val sbn = StatusBarNotification(
        "com.whatsapp", "com.whatsapp", 42, "rx-test",
        Process.myUid(), Process.myPid(), 0, notification, Process.myUserHandle(), now
      )
      engine.onPosted(sbn, SourceController { true })
      val notifId = stableNotificationId(sbn.key)
      val entryId = engine.inboxList(10).single()["id"] as String
      val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
      val priorityTag = NotificationEngine.TAG_PRIORITY_PREFIX + notifId
      assertNotNull(manager.activeNotifications.firstOrNull { it.tag == priorityTag })

      // Simulate process restart clearing RemoteInput PendingIntent, then fire ACTION_REPLY via receiver.
      PendingActionRegistry.clear()
      val replyIntent = Intent(NotificationActionReceiver.ACTION_REPLY).apply {
        setPackage(context.packageName)
        putExtra(NotificationEngine.EXTRA_NOTIFICATION_ID, notifId)
        putExtra(NotificationEngine.EXTRA_ENTRY_ID, entryId)
      }
      RemoteInput.addResultsToIntent(
        arrayOf(RemoteInput.Builder(NotificationEngine.KEY_REPLY).build()),
        replyIntent,
        Bundle().apply { putCharSequence(NotificationEngine.KEY_REPLY, "On my way") }
      )
      NotificationActionReceiver().onReceive(context, replyIntent)
      NotificationEngine.serial { } // Drain background executor deterministically.
      val fallbackNotif = manager.activeNotifications.firstOrNull { it.tag == priorityTag }
      assertNotNull(fallbackNotif)
      assertTrue(
        fallbackNotif!!.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
          ?.contains("Couldn't send from here") == true
      )

      // Fire ACTION_NOT_IMPORTANT via receiver and verify verdict becomes HELD & priority alert is removed.
      val notImportantIntent = Intent(NotificationActionReceiver.ACTION_NOT_IMPORTANT).apply {
        setPackage(context.packageName)
        putExtra(NotificationEngine.EXTRA_NOTIFICATION_ID, notifId)
        putExtra(NotificationEngine.EXTRA_ENTRY_ID, entryId)
      }
      NotificationActionReceiver().onReceive(context, notImportantIntent)
      NotificationEngine.serial { }
      assertEquals("HELD", engine.inboxList(10).single()["verdict"])
      assertNull(manager.activeNotifications.firstOrNull { it.tag == priorityTag })
    } finally {
      NotificationEngine.setInstanceForTest(null)
      tempDir.deleteRecursively()
    }
  }

  @Test
  fun listenerServiceTracksConnectAndDisconnectHealth() {
    val controller = Robolectric.buildService(AttuneNotificationListenerService::class.java).create()
    val service = controller.get()
    service.onListenerConnected()
    assertTrue(NotificationListenerHealth.connected)

    service.onListenerDisconnected()
    assertFalse(NotificationListenerHealth.connected)
    controller.destroy()
  }

  @Test
  fun sourceActionsExtractsReplyAndMarkReadPendingIntents() {
    val replyPending = PendingIntent.getBroadcast(
      context, 1, Intent("test.REPLY").setPackage(context.packageName),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    )
    val readPending = PendingIntent.getBroadcast(
      context, 2, Intent("test.READ").setPackage(context.packageName),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val contentPending = PendingIntent.getActivity(
      context, 3, Intent(Intent.ACTION_MAIN).setPackage(context.packageName),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val notification = Notification.Builder(context, AttuneNotificationChannels.PRIORITY)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setContentIntent(contentPending)
      .addAction(
        Notification.Action.Builder(
          Icon.createWithResource(context, android.R.drawable.ic_menu_send),
          "Reply",
          replyPending
        ).addRemoteInput(RemoteInput.Builder("k").setAllowFreeFormInput(true).build()).build()
      )
      .addAction(
        Notification.Action.Builder(
          Icon.createWithResource(context, android.R.drawable.ic_menu_view),
          "Mark as read",
          readPending
        ).build()
      )
      .build()

    val actions = SourceActions.from(notification, "com.whatsapp", "sig-1")
    assertNotNull(actions.contentIntent)
    assertNotNull(actions.reply)
    assertNotNull(actions.markRead)
  }
}

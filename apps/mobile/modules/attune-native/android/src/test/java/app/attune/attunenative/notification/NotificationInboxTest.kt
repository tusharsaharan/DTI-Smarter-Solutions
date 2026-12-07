package app.attune.attunenative.notification

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NotificationInboxTest {
  private lateinit var dir: File
  private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private val cipher = AesGcmPayloadCipher { key }
  private var now = 1_000_000_000L

  @Before
  fun setUp() {
    dir = File.createTempFile("attune-inbox", "").apply { delete(); mkdirs() }
  }

  @After
  fun tearDown() {
    dir.deleteRecursively()
  }

  private fun inboxFile() = File(dir, "inbox.bin")
  // The JVM tests also run on Windows, where File.renameTo cannot replace a destination.
  private fun encryptedFile(file: File = inboxFile(), payloadCipher: PayloadCipher = cipher) =
    EncryptedJsonFile(file, payloadCipher) { temporary, destination ->
      Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
      true
    }

  private fun store() = NotificationInboxStore(encryptedFile(), nowMs = { now })

  private fun entry(
    id: String,
    notificationId: String = "chat-1",
    verdict: InboxVerdict = InboxVerdict.HELD,
    text: String = "Exam hall changed to B-204",
    postedAtMs: Long = now,
    messageAtMs: Long? = postedAtMs,
    conversationKey: String? = "conv-1"
  ) = InboxEntry(
    id = id,
    notificationId = notificationId,
    packageName = "com.whatsapp",
    appLabel = "WhatsApp",
    postedAtMs = postedAtMs,
    messageAtMs = messageAtMs,
    chatName = "CSE-A",
    sender = "Prof. Mehta",
    isGroup = true,
    text = text,
    verdict = verdict,
    state = InboxState.ACTIVE,
    score = 90,
    confidence = 0.8,
    reasonCodes = listOf("sender_unknown", "exam"),
    explanation = listOf(ExplanationLine("exam", "Exam, test or viva", 14)),
    components = ScoreComponents(0, 34, 0, 0, 0),
    senderKey = "sender-1",
    conversationKey = conversationKey,
    signature = "sig-$id",
    updatedAtMs = now
  )

  // ── Held messages stay readable after a restart, and only encrypted ──

  @Test
  fun androidClearingOnlyArchivesMatchingRetainedPreviews() {
    val inbox = store()
    assertTrue(inbox.upsert(entry("routed", verdict = InboxVerdict.PRIORITY)))
    assertTrue(inbox.upsert(entry("preview", verdict = InboxVerdict.PRIORITY).copy(sourceRetained = true)))
    assertTrue(inbox.upsert(entry("other", notificationId = "chat-2").copy(sourceRetained = true)))
    assertFalse(inbox.reconcileRetainedSources(now - 1L) { false })
    assertTrue(inbox.reconcileRetainedSources(now) { it == "chat-2" })
    assertEquals(InboxState.READ_ELSEWHERE, inbox.find("preview")?.state)
    assertEquals(InboxState.ACTIVE, inbox.find("routed")?.state)
    assertEquals(InboxState.ACTIVE, inbox.find("other")?.state)
  }

  @Test
  fun legacyDigestImportsIntoEncryptedInboxWithoutResettingExistingEntryState() {
    val json = """{"version":1,"entries":[{"id":"old-source","packageName":"com.whatsapp",
      "postedAtMs":$now,"title":"Class","text":"Previous held text","score":21}]}"""
    val entries = LegacyNotificationDigest.parse(json, now)
    val imported = entries.single()
    assertEquals("old-source", imported.notificationId)
    assertEquals(InboxVerdict.HELD, imported.verdict)
    assertTrue(store().upsert(entry("current")))
    assertTrue(store().importLegacy(entries))
    assertEquals("Previous held text", store().find(imported.id)?.text)
    assertFalse(inboxFile().readBytes().toString(Charsets.ISO_8859_1).contains("Previous held text"))
    assertNotNull(store().setState(imported.id, InboxState.OPENED))
    assertTrue(store().importLegacy(entries))
    assertEquals(InboxState.OPENED, store().find(imported.id)?.state)
    assertEquals(2, store().all().size)
  }

  @Test
  fun heldMessagesSurviveANewProcessAndAreEncryptedOnDisk() {
    assertTrue(store().upsert(entry("a")))
    // A brand-new store instance is what a restarted app process sees.
    val restored = store().all()
    assertEquals(1, restored.size)
    assertEquals("Exam hall changed to B-204", restored.single().text)
    assertEquals(listOf(ExplanationLine("exam", "Exam, test or viva", 14)), restored.single().explanation)
    val raw = inboxFile().readBytes().toString(Charsets.ISO_8859_1)
    assertFalse("plaintext found on disk", raw.contains("B-204"))
    assertFalse(raw.contains("Prof. Mehta"))
  }

  @Test
  fun failedDecryptionPreservesExistingInboxAndRejectsAnOtherwiseWritableUpdate() {
    assertTrue(store().upsert(entry("existing")))
    val saved = inboxFile().readBytes()
    var fail = true
    val intermittent = object : PayloadCipher by cipher {
      override fun decrypt(data: ByteArray): ByteArray {
        check(!fail) { "keystore unavailable" }
        return cipher.decrypt(data)
      }
    }
    val inbox = NotificationInboxStore(encryptedFile(payloadCipher = intermittent), nowMs = { now })
    assertTrue(inbox.all().isEmpty())
    assertFalse(inbox.upsert(entry("new")))
    assertTrue(saved.contentEquals(inboxFile().readBytes()))

    fail = false
    assertEquals("existing", inbox.all().single().id)
    assertTrue(inbox.upsert(entry("new")))
    assertEquals(setOf("existing", "new"), store().all().map { it.id }.toSet())
  }

  @Test
  fun corruptOrUnsupportedInboxCanBeClearedButIsNotSilentlyReplaced() {
    for (raw in listOf(byteArrayOf(1, 2, 3), cipher.encrypt("""{"version":2,"entries":[]}""".toByteArray()))) {
      inboxFile().writeBytes(raw)
      val inbox = store()
      assertTrue(inbox.all().isEmpty())
      assertFalse(inbox.upsert(entry("new")))
      assertTrue(raw.contentEquals(inboxFile().readBytes()))
      assertTrue(inbox.clear())
      assertTrue(inbox.upsert(entry("new")))
    }
  }

  @Test
  fun failedAtomicReplacementPreservesPreviouslyWrittenCiphertext() {
    assertTrue(store().upsert(entry("existing")))
    val saved = inboxFile().readBytes()
    val failingStorage = EncryptedJsonFile(inboxFile(), cipher) { _, _ -> false }
    val inbox = NotificationInboxStore(failingStorage, nowMs = { now })
    assertFalse(inbox.upsert(entry("new")))
    assertTrue(saved.contentEquals(inboxFile().readBytes()))
    assertFalse(File(dir, "inbox.bin.tmp").exists())
  }

  @Test
  fun encryptionFailureNeverFallsBackToPlaintext() {
    val broken = object : PayloadCipher {
      override fun encrypt(plain: ByteArray): ByteArray = throw IllegalStateException("keystore unavailable")
      override fun decrypt(data: ByteArray): ByteArray = throw IllegalStateException("keystore unavailable")
    }
    val failing = NotificationInboxStore(encryptedFile(payloadCipher = broken), nowMs = { now })
    assertFalse(failing.upsert(entry("a")))
    assertFalse(inboxFile().exists())
  }

  // ── Deletion and retention ──

  @Test
  fun deleteAndClearRemoveMessages() {
    val inbox = store()
    inbox.upsert(entry("a"))
    inbox.upsert(entry("b", text = "second"))
    assertTrue(inbox.remove("a"))
    assertNull(store().find("a"))
    assertNotNull(store().find("b"))
    assertTrue(inbox.clear())
    assertFalse(inboxFile().exists())
    assertTrue(store().all().isEmpty())
  }

  @Test
  fun messagesExpireAfterSevenDays() {
    store().upsert(entry("old", postedAtMs = now))
    now += 8L * 24 * 60 * 60 * 1000
    assertTrue(store().all().isEmpty())
  }

  @Test
  fun expiredCandidateDoesNotReportSuccessfulStorage() {
    val inbox = NotificationInboxStore(encryptedFile(), nowMs = { now }, retentionMs = 1_000L)
    assertFalse(inbox.upsert(entry("expired", postedAtMs = now - 1_001L)))
    assertTrue(inbox.all().isEmpty())
    assertFalse(inboxFile().exists())
  }

  @Test
  fun fullInboxPreservesActiveCopiesAndOnlyEvictsInactiveHistory() {
    val inbox = NotificationInboxStore(encryptedFile(), nowMs = { now }, maxEntries = 1)
    assertTrue(inbox.upsert(entry("active", postedAtMs = now - 1L)))
    assertFalse(inbox.upsert(entry("new")))
    assertEquals("active", inbox.all().single().id)
    assertNotNull(inbox.setState("active", InboxState.OPENED))
    assertTrue(inbox.upsert(entry("new")))
    assertEquals("new", inbox.all().single().id)
  }

  // ── Duplicates, updates and state ──

  @Test
  fun sameMessageUpdatedInPlaceButNewMessagesInTheSameChatAreKeptApart() {
    val inbox = store()
    inbox.upsert(entry("m1", verdict = InboxVerdict.PRIORITY, text = "Exam cancelled"))
    inbox.upsert(entry("m1", verdict = InboxVerdict.PRIORITY, text = "Exam cancelled"))
    // A meme later in the same chat must not overwrite the important message.
    inbox.upsert(entry("m2", verdict = InboxVerdict.HELD, text = "lol", postedAtMs = now + 10))
    val all = store().all()
    assertEquals(2, all.size)
    assertEquals("m1", store().activePriorityFor("chat-1")?.id)
    assertEquals(listOf("m2"), store().activeHeld().map { it.id })
  }

  @Test
  fun stateChangesAreRecordedPerNotification() {
    val inbox = store()
    inbox.upsert(entry("m1", verdict = InboxVerdict.PRIORITY))
    inbox.upsert(entry("m2", postedAtMs = now + 1))
    inbox.upsert(entry("x", notificationId = "chat-2", conversationKey = "conv-2"))
    val changed = inbox.setStateForNotification("chat-1", setOf(InboxState.ACTIVE), InboxState.OPENED)
    assertEquals(setOf("m1", "m2"), changed.map { it.id }.toSet())
    assertNull(store().activePriorityFor("chat-1"))
    assertEquals(InboxState.ACTIVE, store().find("x")?.state)
  }

  @Test
  fun entryIdsAreStablePerNotificationAndContent() {
    assertEquals(InboxEntry.idFor("n", "s"), InboxEntry.idFor("n", "s"))
    assertFalse(InboxEntry.idFor("n", "s") == InboxEntry.idFor("n", "t"))
  }

  // ── Bursts and re-alerts ──

  @Test
  fun identicalRepostsAreDuplicatesAndNeverAlert() {
    val decision = DeliveryPolicy.decide("sig", "sig", now, lastAlertAtMs = null)
    assertTrue(decision.isDuplicate)
    assertFalse(decision.alert)
  }

  @Test
  fun aBurstAlertsOnceThenStaysQuietForAMinute() {
    var lastAlert: Long? = null
    val alerts = (0 until 20).map { index ->
      val at = now + index * 1_000L
      val decision = DeliveryPolicy.decide("sig-${index - 1}", "sig-$index", at, lastAlert)
      if (decision.alert) lastAlert = at
      decision.alert
    }
    assertEquals(1, alerts.count { it })
    assertTrue(DeliveryPolicy.decide("a", "b", now + DeliveryPolicy.ALERT_COOLDOWN_MS + 1, now).alert)
  }

  // ── Read elsewhere ──

  @Test
  fun heldMessagesMissingFromTheUnreadListAreReadElsewhere() {
    val held = listOf(entry("old", messageAtMs = 100L), entry("still-unread", messageAtMs = 300L))
    val current = listOf(
      ParsedNotificationMessage("still unread", "A", "a", 300L),
      ParsedNotificationMessage("new", "A", "a", 400L)
    )
    assertEquals(listOf("old"), StaleDetector.readElsewhere(held, current).map { it.id })
    // A long unread list may be truncated by the app, so nothing is assumed then.
    val long = (1..6).map { ParsedNotificationMessage("m$it", "A", "a", 1_000L + it) }
    assertTrue(StaleDetector.readElsewhere(held, long).isEmpty())
  }

  @Test
  fun failedDecryptionCannotEraseLearnedPreferences() {
    val file = File(dir, "people.bin")
    val healthy = PersonalizationStore(encryptedFile(file))
    val original = healthy.update { state ->
      val known = PersonalizationModel.touchProfile(state, "known", "sender", "com.whatsapp", null, "Known", now)
      PersonalizationModel.setTier(known, "known", SenderTier.FAMILY)
    }
    assertEquals(SenderTier.FAMILY, original.profiles.getValue("known").tier)
    val unreadable = object : PayloadCipher by cipher {
      override fun decrypt(data: ByteArray): ByteArray = error("keystore unavailable")
    }
    PersonalizationStore(encryptedFile(file, unreadable)).update {
      PersonalizationModel.touchProfile(it, "different", "sender", "com.whatsapp", null, "Different", now)
    }
    assertEquals(original, healthy.read())
  }

}

class PersonalizationTest {
  private fun encryptedFile(file: File, cipher: PayloadCipher) =
    EncryptedJsonFile(file, cipher) { temporary, destination ->
      Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
      true
    }

  private val now = 10_000_000_000L

  private fun record(state: PersonalizationState, id: String, kind: FeedbackKind, at: Long = now) =
    PersonalizationModel.recordFeedback(state, id, "sender-1", "conv-1", kind, at)

  @Test
  fun repeatedTapsCountOnce() {
    var state = PersonalizationState()
    repeat(5) { state = record(state, "m1", FeedbackKind.MARKED_IMPORTANT) }
    assertEquals(1, state.events.size)
    val once = PersonalizationModel.signalFor(record(PersonalizationState(), "m1", FeedbackKind.MARKED_IMPORTANT), "sender-1", "conv-1", now)
    assertEquals(once, PersonalizationModel.signalFor(state, "sender-1", "conv-1", now))
  }

  @Test
  fun changingYourMindReplacesTheEarlierAnswer() {
    var state = record(PersonalizationState(), "m1", FeedbackKind.MARKED_IMPORTANT)
    state = record(state, "m1", FeedbackKind.MARKED_NOT_IMPORTANT)
    assertEquals(-1, state.events.getValue("m1").explicit)
    assertTrue(PersonalizationModel.signalFor(state, "sender-1", "conv-1", now).points < 0)
  }

  @Test
  fun implicitResponsesOnlyUpgradeAndExplicitWins() {
    var state = record(PersonalizationState(), "m1", FeedbackKind.REPLIED)
    state = record(state, "m1", FeedbackKind.DISMISSED) // a later swipe does not undo a reply
    assertEquals(FeedbackKind.REPLIED, state.events.getValue("m1").implicit)
    state = record(state, "m1", FeedbackKind.MARKED_NOT_IMPORTANT)
    assertEquals(-2.0, PersonalizationModel.weight(state.events.getValue("m1")), 0.0)
  }

  @Test
  fun consistentRepliesRaiseAndDismissalsLowerTheChat() {
    var engaged = PersonalizationState()
    (1..6).forEach { engaged = record(engaged, "r$it", FeedbackKind.REPLIED) }
    val up = PersonalizationModel.signalFor(engaged, "sender-1", "conv-1", now)
    assertTrue(up.points >= 10)
    assertEquals("history_engaged", up.reasonCode)

    var ignored = PersonalizationState()
    (1..6).forEach { ignored = record(ignored, "d$it", FeedbackKind.DISMISSED) }
    val down = PersonalizationModel.signalFor(ignored, "sender-1", "conv-1", now)
    assertTrue(down.points <= -5)
    assertEquals("history_ignored", down.reasonCode)
    assertTrue(kotlin.math.abs(down.points) <= NotificationScorer.MAX_HISTORY)
  }

  @Test
  fun oldResponsesDecay() {
    var state = PersonalizationState()
    (1..6).forEach { state = record(state, "r$it", FeedbackKind.REPLIED, at = now) }
    val fresh = PersonalizationModel.signalFor(state, "sender-1", "conv-1", now).points
    val later = PersonalizationModel.signalFor(state, "sender-1", "conv-1", now + 4 * PersonalizationModel.HALF_LIFE_MS).points
    assertTrue(later < fresh)
  }

  @Test
  fun otherChatsAreUnaffectedAndUnknownStaysNeutral() {
    val state = record(PersonalizationState(), "m1", FeedbackKind.MARKED_IMPORTANT)
    assertEquals(PersonalSignal.NONE, PersonalizationModel.signalFor(state, "someone-else", "other-chat", now))
  }

  @Test
  fun tagsAndRulesAreExplicitAndConversationWins() {
    var state = PersonalizationModel.touchProfile(PersonalizationState(), "conv-1", "conversation", "com.whatsapp", "WhatsApp", "CSE-A", now)
    state = PersonalizationModel.touchProfile(state, "sender-1", "sender", "com.whatsapp", "WhatsApp", "Asha", now)
    assertEquals(SenderTier.UNKNOWN, PersonalizationModel.tierFor(state, "sender-1", "conv-1"))
    state = PersonalizationModel.setTier(state, "sender-1", SenderTier.CLOSE)
    assertEquals(SenderTier.CLOSE, PersonalizationModel.tierFor(state, "sender-1", "conv-1"))
    state = PersonalizationModel.setTier(state, "conv-1", SenderTier.CLASS)
    assertEquals(SenderTier.CLASS, PersonalizationModel.tierFor(state, "sender-1", "conv-1"))
    state = PersonalizationModel.setRule(state, "conv-1", ChatRule.QUIET)
    assertEquals(ChatRule.QUIET, PersonalizationModel.ruleFor(state, "sender-1", "conv-1"))
    state = PersonalizationModel.setRule(state, "conv-1", ChatRule.AUTO)
    assertEquals(ChatRule.AUTO, PersonalizationModel.ruleFor(state, "sender-1", "conv-1"))
    // A later sighting keeps the user's choices.
    state = PersonalizationModel.touchProfile(state, "conv-1", "conversation", "com.whatsapp", "WhatsApp", "CSE-A 2026", now + 1)
    assertEquals(SenderTier.CLASS, state.profiles.getValue("conv-1").tier)
    assertEquals("CSE-A 2026", state.profiles.getValue("conv-1").displayName)
  }

  @Test
  fun deletingAMessageRemovesWhatWasLearnedFromIt() {
    val state = PersonalizationModel.removeEntry(record(PersonalizationState(), "m1", FeedbackKind.MARKED_IMPORTANT), "m1")
    assertTrue(state.events.isEmpty())
  }

  @Test
  fun learningPersistsEncryptedAcrossInstances() {
    val dir = File.createTempFile("attune-people", "").apply { delete(); mkdirs() }
    try {
      val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
      val file = File(dir, "people.bin")
      fun store() = PersonalizationStore(encryptedFile(file, AesGcmPayloadCipher { key }))
      store().update { state ->
        val touched = PersonalizationModel.touchProfile(state, "conv-1", "conversation", "com.whatsapp", "WhatsApp", "Didi", now)
        PersonalizationModel.setTier(record(touched, "m1", FeedbackKind.REPLIED), "conv-1", SenderTier.FAMILY)
      }
      val restored = store().read()
      assertEquals(SenderTier.FAMILY, restored.profiles.getValue("conv-1").tier)
      assertEquals(FeedbackKind.REPLIED, restored.events.getValue("m1").implicit)
      assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("Didi"))
      assertTrue(store().clear())
      assertTrue(store().read().profiles.isEmpty())
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun feedbackWireNamesAreParsed() {
    assertEquals(FeedbackKind.MARKED_IMPORTANT, FeedbackKind.fromWire("important"))
    assertEquals(FeedbackKind.MARKED_NOT_IMPORTANT, FeedbackKind.fromWire("not-important"))
    assertEquals(FeedbackKind.REPLIED, FeedbackKind.fromWire("REPLIED"))
    assertNull(FeedbackKind.fromWire("family"))
    assertEquals(ChatRule.ALWAYS_PRIORITY, ChatRule.fromWire("always-priority"))
    assertEquals(SenderTier.FAMILY, SenderTier.fromWire("family"))
  }

  @Test
  fun repeatedNegativeFeedbackSaturatesAtMinusTwentyDecaysAndCannotSuppressStrongDeadline() {
    var state = PersonalizationState()
    repeat(30) { index ->
      state = PersonalizationModel.recordFeedback(
        state,
        "msg-$index",
        "sender-1",
        "conv-1",
        FeedbackKind.MARKED_NOT_IMPORTANT,
        now + index * 1_000L
      )
    }
    val saturated = PersonalizationModel.signalFor(state, "sender-1", "conv-1", now + 30_000L)
    assertTrue(
      "Repeated negative feedback must stay bounded inside [-20, -18], got ${saturated.points}",
      saturated.points in -20..-18
    )

    // Half-life decay restores the negative penalty cleanly even without new exposure.
    val decayed = PersonalizationModel.signalFor(
      state,
      "sender-1",
      "conv-1",
      now + 30_000L + 4 * PersonalizationModel.HALF_LIFE_MS
    )
    assertTrue(
      "Expected half-life decay from ${saturated.points} toward 0, got ${decayed.points}",
      decayed.points > saturated.points && decayed.points <= 0
    )

    // Even at -20 saturation, a strong college deadline still clears the priority floor (65).
    val deadlineText = "Exam room shifted to LT-2 at 10am tomorrow"
    val meaning = CollegeNotificationContext.refine(
      deadlineText,
      NotificationMeaningAnalyzer.analyze(deadlineText)
    )
    val score = NotificationScorer().scoreGuarded(
      meaning,
      deadlineText,
      SenderTier.CLASS,
      saturated,
      ChatRule.AUTO,
      SourceAppCategory.MESSAGING,
      NotificationContextSignal(calendarBusy = true)
    )
    assertTrue("Strong deadline must still bypass -20 drift penalty, got ${score.points}", score.points >= 65)
  }
}

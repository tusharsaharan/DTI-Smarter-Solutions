package app.attune.attunenative.notification

import java.io.File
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
  private fun store() = NotificationInboxStore(EncryptedJsonFile(inboxFile(), cipher), nowMs = { now })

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
  fun wrongKeyOrCorruptFileIsDeletedNotCrashed() {
    store().upsert(entry("a"))
    val otherKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val foreign = NotificationInboxStore(EncryptedJsonFile(inboxFile(), AesGcmPayloadCipher { otherKey }), nowMs = { now })
    assertTrue(foreign.all().isEmpty())
    assertFalse(inboxFile().exists())

    inboxFile().writeBytes(byteArrayOf(1, 2, 3))
    assertTrue(store().all().isEmpty())
  }

  @Test
  fun encryptionFailureNeverFallsBackToPlaintext() {
    val broken = object : PayloadCipher {
      override fun encrypt(plain: ByteArray): ByteArray = throw IllegalStateException("keystore unavailable")
      override fun decrypt(data: ByteArray): ByteArray = throw IllegalStateException("keystore unavailable")
    }
    val failing = NotificationInboxStore(EncryptedJsonFile(inboxFile(), broken), nowMs = { now })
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
}

class PersonalizationTest {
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
      fun store() = PersonalizationStore(EncryptedJsonFile(file, AesGcmPayloadCipher { key }))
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
}

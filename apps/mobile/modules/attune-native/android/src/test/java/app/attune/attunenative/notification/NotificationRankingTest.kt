package app.attune.attunenative.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRankingTest {
  private val scorer = NotificationScorer()

  private fun signals(text: String) = MessageAnalyzer.analyze(text).signals

  // ── Validation of the student-critical categories (English + Hinglish) ──

  @Test
  fun detectsExamsAndTests() {
    listOf("Exam tomorrow at 10", "viva kal hai", "mid-sem syllabus updated", "CT-2 on Monday", "Unit test postponed")
      .forEach { assertTrue(it, MessageSignal.EXAM in signals(it)) }
    // Word boundaries: "testing" and "contest" are not exams.
    assertFalse(MessageSignal.EXAM in signals("testing the new phone"))
    assertFalse(MessageSignal.EXAM in signals("coding contest results"))
  }

  @Test
  fun detectsDeadlines() {
    listOf("Assignment due Friday", "submit by 5 pm", "last date for fees is today", "kal tak bhej dena", "lab record submission")
      .forEach { assertTrue(it, MessageSignal.DEADLINE in signals(it)) }
  }

  @Test
  fun detectsCancellationsInEnglishAndHinglish() {
    listOf(
      "Class cancelled today",
      "today's lecture has been canceled",
      "kal ki class nahi hogi",
      "lab off hai aaj",
      "match called off due to rain",
      "aaj tuition cancel ho gayi",
      "College closed tomorrow"
    ).forEach { assertTrue(it, MessageSignal.CANCELLATION in signals(it)) }
    // "nahi hoga" without an event is everyday speech, not a cancellation.
    assertFalse(MessageSignal.CANCELLATION in signals("mujhse ye nahi hoga yaar"))
  }

  @Test
  fun detectsTimingAndVenueChanges() {
    listOf("Lecture preponed to 9 am", "meeting shifted to 4:30", "class moved to tomorrow", "viva rescheduled")
      .forEach { assertTrue(it, MessageSignal.SCHEDULE_CHANGE in signals(it)) }
    listOf("Exam hall changed to B-204", "lab shifted to room 305", "venue badal gaya, audi mein aa jao", "now in seminar hall")
      .forEach { assertTrue(it, MessageSignal.VENUE_CHANGE in signals(it)) }
    // A change with no time/event context is not a schedule change.
    assertFalse(MessageSignal.SCHEDULE_CHANGE in signals("I changed my DP today"))
  }

  @Test
  fun hinglishSpellingVariantsAndStretchedLettersAreUnderstood() {
    listOf("zaruri hai", "jaruri baat", "jldi aao", "urgenttttt", "pleeease call me asap")
      .forEach { assertTrue(it, MessageSignal.EXPLICIT_URGENCY in signals(it)) }
  }

  @Test
  fun negationRemovesUrgencyAndPromotionsCannotFakeIt() {
    val relaxed = signals("not urgent, reply whenever you're free")
    assertFalse(MessageSignal.EXPLICIT_URGENCY in relaxed)
    assertTrue(MessageSignal.NO_RUSH in relaxed)
    val promo = signals("URGENT: 70% off ends tonight, last date to grab!")
    assertEquals(setOf(MessageSignal.PROMOTION), promo)
    // An offer letter is not a promotion.
    assertFalse(MessageSignal.PROMOTION in signals("your internship offer letter is attached"))
  }

  @Test
  fun strongSignalOverridesSmallTalk() {
    val result = signals("hi all, exam postponed to Monday")
    assertFalse(MessageSignal.GREETING in result)
    assertTrue(MessageSignal.SCHEDULE_CHANGE in result)
  }

  // ── Ranking follows the newest message, not old messages or the group name ──

  @Test
  fun rankingUsesOnlyTheNewestMessageFromSomeoneElse() {
    val parsed = NotificationParser.parseSnapshot(
      NotificationExtrasSnapshot(
        title = "Exam Prep Group",
        conversationTitle = "Exam Prep Group",
        isGroupConversation = true,
        template = "android.app.Notification\$MessagingStyle",
        messages = listOf(
          ParsedNotificationMessage("Exam cancelled tomorrow!", "Asha", "asha", 1_000L),
          ParsedNotificationMessage("lol", "Rohit", "rohit", 2_000L)
        )
      ),
      packageName = "com.whatsapp",
      shortcutId = "group-7"
    )
    assertEquals("lol", parsed.textForScoring)
    assertFalse("group name must not be scored", parsed.textForScoring.contains("Exam"))
    assertEquals("Rohit", parsed.latestFromOthers?.senderName)
    val score = scorer.score(RankingInput(MessageAnalyzer.analyze(parsed.textForScoring)))
    assertTrue(score.points <= NotificationAdaptationPolicy.LOW_SCORE_THRESHOLD)
  }

  @Test
  fun ownReplyIsNeverRankedAndIsDetected() {
    val parsed = NotificationParser.parseSnapshot(
      NotificationExtrasSnapshot(
        conversationTitle = "Didi",
        template = "android.app.Notification\$MessagingStyle",
        messages = listOf(
          ParsedNotificationMessage("call me urgently", "Didi", "didi", 1_000L),
          ParsedNotificationMessage("calling in 5", null, null, 2_000L, isFromUser = true)
        )
      ),
      packageName = "com.whatsapp"
    )
    assertTrue(parsed.latestIsFromUser)
    assertEquals("call me urgently", parsed.textForScoring)
    assertEquals("Didi", parsed.latestFromOthers?.senderName)
  }

  @Test
  fun onlyMessagesNewerThanTheLastRankedOneAreSelected() {
    val messages = listOf(
      ParsedNotificationMessage("old 1", "A", "a", 100L),
      ParsedNotificationMessage("old 2", "B", "b", 200L),
      ParsedNotificationMessage("new 1", "A", "a", 300L),
      ParsedNotificationMessage("mine", null, null, 350L, isFromUser = true),
      ParsedNotificationMessage("new 2", "B", "b", 400L)
    )
    assertEquals(listOf("new 1", "new 2"), MessageSelection.newMessagesFromOthers(messages, 200L).map { it.text })
    assertEquals(listOf("new 2"), MessageSelection.newMessagesFromOthers(messages, null).map { it.text })
    // Nothing newer (identical re-post): fall back to the newest one only.
    assertEquals(listOf("new 2"), MessageSelection.newMessagesFromOthers(messages, 400L).map { it.text })
  }

  @Test
  fun legacyGroupPrefixIsStrippedForNonMessagingStyle() {
    val parsed = NotificationParser.parseSnapshot(
      NotificationExtrasSnapshot(title = "Exam Prep", conversationTitle = "Exam Prep", text = "Rohit: haha", isGroupConversation = true),
      packageName = "com.legacy.chat"
    )
    assertEquals("haha", parsed.textForScoring)
  }

  @Test
  fun parsesMessagingStyleMetadataAndKeys() {
    val parsed = NotificationParser.parseSnapshot(
      NotificationExtrasSnapshot(
        title = "WhatsApp",
        conversationTitle = "Weekend plans",
        isGroupConversation = true,
        template = "android.app.Notification\$MessagingStyle",
        messages = listOf(ParsedNotificationMessage("Urgent: call me now", "Asha", "Asha", 123L))
      ),
      packageName = "com.whatsapp",
      shortcutId = "chat-7"
    )
    assertTrue(parsed.isMessage)
    assertEquals("Weekend plans", parsed.chatName)
    assertNotNull(parsed.senderKey)
    assertNotNull(parsed.conversationKey)
    assertEquals("Urgent: call me now", parsed.displayText)
  }

  @Test
  fun contentSignatureChangesOnlyWhenContentChanges() {
    val message = ParsedNotificationMessage("hello", "A", "a", 5L)
    val first = ContentSignature.of("com.whatsapp", "key", message, "hello")
    assertEquals(first, ContentSignature.of("com.whatsapp", "key", message, "hello"))
    assertFalse(first == ContentSignature.of("com.whatsapp", "key", message.copy(timestampMs = 6L), "hello"))
  }

  // ── Scoring, rules and explanations ──

  @Test
  fun scoreExplainsEveryPointAndNeverContainsMessageText() {
    val text = "Exam hall changed to B-204"
    val score = scorer.score(RankingInput(MessageAnalyzer.analyze(text), senderTier = SenderTier.CLASS))
    assertEquals(score.points, NotificationScorer.NEUTRAL + score.explanation.sumOf { it.points })
    assertTrue(score.explanation.none { it.label.contains("B-204") })
    assertTrue("sender_class" in score.reasonCodes)
    assertTrue("venue_change" in score.reasonCodes)
  }

  @Test
  fun quietRuleHoldsChatterButLetsImportantThrough() {
    val chatter = scorer.score(RankingInput(MessageAnalyzer.analyze("kal milte hain"), rule = ChatRule.QUIET))
    val important = scorer.score(RankingInput(MessageAnalyzer.analyze("kal ki class cancel"), rule = ChatRule.QUIET))
    assertTrue(chatter.points <= NotificationScorer.QUIET_CEILING)
    assertFalse(chatter.uncertain)
    assertTrue(important.points >= NotificationAdaptationPolicy.HIGH_SCORE_THRESHOLD)
    assertTrue("rule_quiet_breakthrough" in important.reasonCodes)
  }

  @Test
  fun alwaysPriorityRuleAndHistoryAreApplied() {
    val always = scorer.score(RankingInput(MessageAnalyzer.analyze("ok"), rule = ChatRule.ALWAYS_PRIORITY))
    assertTrue(always.points >= NotificationScorer.ALWAYS_PRIORITY_FLOOR)
    val engaged = scorer.score(
      RankingInput(MessageAnalyzer.analyze("bhai sun"), personal = PersonalSignal(15, 0.8, "history_engaged", "You usually reply"))
    )
    assertEquals(65, engaged.points)
    assertTrue("history_engaged" in engaged.reasonCodes)
  }

  @Test
  fun appPriorNeverBuriesAStrongMessage() {
    val shopping = scorer.score(
      RankingInput(MessageAnalyzer.analyze("Your exam kit delivery rescheduled to 5 pm"), appCategory = SourceAppCategory.SHOPPING)
    )
    assertEquals(0, shopping.components.app)
  }

  @Test
  fun rebuildingFromStoredCodesGivesTheSameScore() {
    val original = scorer.score(RankingInput(MessageAnalyzer.analyze("Lecture preponed to 9 am, urgent")))
    val rebuilt = scorer.score(RankingInput(MessageUnderstanding.fromCodes(original.explanation.map { it.code })))
    assertEquals(original.points, rebuilt.points)
    assertEquals(original.confidence, rebuilt.confidence, 1e-9)
  }

  // ── Adaptation policy ──

  private fun decide(score: Int, confidence: Double = 1.0, open: Boolean = true, canPost: Boolean = true, protected: Boolean = false) =
    NotificationAdaptationPolicy.decide(
      NotificationAdaptationInput(
        score = score,
        isSelfNotification = false,
        isOngoing = false,
        hasContent = true,
        hasOpenOriginalFallback = open,
        canPostAttuneNotification = canPost,
        confidence = confidence,
        isProtectedCategory = protected
      )
    )

  @Test
  fun uncertainLowScoresAreLeftInPlace() {
    assertEquals(NotificationAdaptationAction.KEEP_ORIGINAL, decide(20, confidence = 0.2).action)
    assertEquals("uncertain_left_in_place", decide(20, confidence = 0.2).reasonCode)
    assertEquals(NotificationAdaptationAction.CANCEL_TO_DIGEST, decide(20, confidence = 0.6).action)
  }

  @Test
  fun repostsOnlyWithAnOpenOriginalFallbackAndPermission() {
    assertEquals(NotificationAdaptationAction.REPOST_ATTUNE, decide(80).action)
    assertEquals("missing_open_original_fallback", decide(80, open = false).reasonCode)
    assertEquals("attune_post_permission_unavailable", decide(80, canPost = false).reasonCode)
    // Holding also needs a way to tell the user (the digest summary).
    assertEquals(NotificationAdaptationAction.KEEP_ORIGINAL, decide(10, canPost = false).action)
  }

  @Test
  fun protectedAndSelfNotificationsAreNeverAdapted() {
    assertEquals(NotificationAdaptationAction.KEEP_ORIGINAL, decide(5, protected = true).action)
    val self = NotificationAdaptationPolicy.decide(
      NotificationAdaptationInput(90, isSelfNotification = true, isOngoing = false, hasContent = true, hasOpenOriginalFallback = true, canPostAttuneNotification = true)
    )
    assertEquals(NotificationAdaptationAction.IGNORE_SELF, self.action)
  }

  @Test
  fun appCategoriesAreRecognised() {
    assertEquals(SourceAppCategory.MESSAGING, SourceAppCategory.of("com.whatsapp"))
    assertEquals(SourceAppCategory.MESSAGING, SourceAppCategory.of("org.telegram.messenger"))
    assertEquals(SourceAppCategory.SOCIAL, SourceAppCategory.of("com.instagram.android"))
    assertEquals(SourceAppCategory.SHOPPING, SourceAppCategory.of("com.myntra.android"))
    assertEquals(SourceAppCategory.OTHER, SourceAppCategory.of("com.example.college"))
  }
}

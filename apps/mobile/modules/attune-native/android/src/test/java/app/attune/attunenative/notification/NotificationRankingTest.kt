package app.attune.attunenative.notification

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationRankingTest {
  private val scorer = NotificationScorer()

  @Test
  fun urgentFamilyMessageOutranksUnknownMessage() {
    val family = scorer.score(
      NotificationSignal(
        senderTier = SenderTier.FAMILY,
        urgency = UrgencyDetector.detect("Urgent, call me now")
      )
    )
    val unknown = scorer.score(
      NotificationSignal(
        senderTier = SenderTier.UNKNOWN,
        urgency = UrgencyDetector.detect("photo shared")
      )
    )

    assertTrue(family.points > unknown.points)
    assertTrue("explicit_urgency" in family.reasonCodes)
    assertTrue("callback_request" in family.reasonCodes)
  }

  @Test
  fun currentFocusContextLowersRoutineMeaningButCannotLowerADeadlineFloor() {
    val routine = scorer.score(
      NotificationSignal(
        senderTier = SenderTier.UNKNOWN,
        urgency = UrgencySignals(),
        meaning = NotificationMeaningEvidence(
          intent = NotificationIntent.INFORMATIONAL,
          urgency = UrgencySignals(),
          confidence = .8f,
          abstain = false,
          reasonCodes = listOf("routine_acknowledgment")
        ),
        context = NotificationContextSignal(interruptibilityScore = 20, calendarBusy = true)
      )
    )
    val deadline = scorer.score(
      NotificationSignal(
        senderTier = SenderTier.UNKNOWN,
        urgency = UrgencySignals(deadline = true),
        meaning = NotificationMeaningEvidence(
          intent = NotificationIntent.ACTION_REQUIRED,
          urgency = UrgencySignals(deadline = true),
          confidence = .8f,
          abstain = false,
          reasonCodes = listOf("current_action_with_time_constraint")
        ),
        context = NotificationContextSignal(interruptibilityScore = 20, calendarBusy = true)
      )
    )

    assertTrue(routine.points < SenderTier.UNKNOWN.baseScore)
    assertEquals(65, deadline.points)
    assertTrue("current_context_protects_attention" in routine.reasonCodes)
    assertFalse("current_context_protects_attention" in deadline.reasonCodes)
  }

  @Test
  fun explicitNegativeFeedbackLowersScoreWithoutChangingBase() {
    val signal = NotificationSignal(
      senderTier = SenderTier.CLOSE,
      urgency = UrgencySignals(directMention = true),
      feedback = NotificationFeedback.MARKED_NOT_IMPORTANT
    )
    val score = scorer.score(signal)

    assertEquals(44, score.basePoints)
    assertEquals(20, score.points)
    assertTrue("marked_not_important" in score.reasonCodes)
  }

  @Test
  fun feedbackRoundTripUpdatesDerivedRecordOnly() {
    val record = NotificationRecord("id", "com.chat", 10L, SenderTier.WORK, 0, 25, 25, emptyList())
    val updated = record.withFeedback(NotificationFeedback.REPLIED)

    assertEquals(37, updated.score)
    assertEquals("com.chat", updated.packageName)
    assertEquals(NotificationFeedback.REPLIED, updated.feedback)
  }

  @Test
  fun parsesMessagingStyleSenderAndConversationMetadata() {
    val parsed = NotificationParser.parseSnapshot(
      NotificationExtrasSnapshot(
        title = "WhatsApp",
        conversationTitle = "Weekend plans",
        isGroupConversation = true,
        template = "android.app.Notification\$MessagingStyle",
        messages = listOf(
          ParsedNotificationMessage(
            text = "Urgent: call me now",
            senderName = "Asha",
            senderIdentity = "Asha",
            timestampMs = 123L
          )
        )
      ),
      packageName = "com.whatsapp",
      shortcutId = "chat-7"
    )

    assertTrue(parsed.isMessage)
    assertEquals("Weekend plans", parsed.conversationTitle)
    assertEquals(true, parsed.isGroupConversation)
    assertEquals("Asha", parsed.latestMessage?.senderName)
    assertEquals("Urgent: call me now", parsed.displayText)
    assertEquals("Weekend plans", parsed.displayTitle)
    assertNotNull(parsed.senderKey)
    assertNotNull(parsed.conversationKey)
    assertTrue("Urgent: call me now" in parsed.textForScoring)
  }

  @Test
  fun nonMessageNotificationIsSafeAndHasNoSenderTier() {
    val parsed = NotificationParser.parseSnapshot(
      NotificationExtrasSnapshot(title = "System update", text = "Download complete"),
      packageName = "android"
    )

    assertFalse(parsed.isMessage)
    assertEquals(null, parsed.senderKey)
    assertEquals(SenderTier.UNKNOWN, LocalSenderTierResolver.resolve(emptyList(), null, null))
  }

  @Test
  fun upsertReplacesNotificationUpdateInsteadOfDuplicating() {
    val store = InMemoryNotificationRecordStore()
    val first = NotificationRecord("same", "com.chat", 10L, SenderTier.UNKNOWN, 0, 14, 14, emptyList())
    store.upsert(first)
    store.upsert(first.copy(postedAtMs = 20L, score = 72))

    assertEquals(1, store.all().size)
    assertEquals(20L, store.all().single().postedAtMs)
    assertEquals(72, store.all().single().score)
  }

  @Test
  fun persistedConversationFeedbackCanSetTierAndUnknownStaysHonest() {
    val store = InMemoryNotificationRecordStore()
    val first = NotificationRecord(
      id = "message-1",
      packageName = "com.chat",
      postedAtMs = 10L,
      senderTier = SenderTier.UNKNOWN,
      urgencyScore = 0,
      baseScore = SenderTier.UNKNOWN.baseScore,
      score = SenderTier.UNKNOWN.baseScore,
      reasonCodes = emptyList(),
      senderKey = "sender-hash",
      conversationKey = "conversation-hash",
      isMessage = true
    )
    store.upsert(first)
    store.updateFeedback("message-1", NotificationFeedback.fromWire("family")!!)

    assertEquals(
      SenderTier.FAMILY,
      LocalSenderTierResolver.resolve(store.all(), "sender-hash", "conversation-hash")
    )
    assertEquals(
      SenderTier.UNKNOWN,
      LocalSenderTierResolver.resolve(store.all(), "unseen-sender", "unseen-conversation")
    )
  }

  @Test
  fun persistedResponseFeedbackInfluencesTheNextNotificationInThatConversation() {
    val store = InMemoryNotificationRecordStore()
    store.upsert(
      NotificationRecord(
        id = "old-message",
        packageName = "com.chat",
        postedAtMs = 10L,
        senderTier = SenderTier.UNKNOWN,
        urgencyScore = 0,
        baseScore = SenderTier.UNKNOWN.baseScore,
        score = SenderTier.UNKNOWN.baseScore,
        reasonCodes = emptyList(),
        feedback = NotificationFeedback.REPLIED,
        conversationKey = "conversation-hash"
      )
    )

    assertEquals(
      NotificationFeedback.REPLIED,
      LocalNotificationFeedbackResolver.resolve(store.all(), null, "conversation-hash")
    )
  }

  @Test
  fun fileStorePersistsFeedbackAndUpsertAcrossInstances() {
    val file = File.createTempFile("attune-notifications", ".json")
    file.delete()
    try {
      val testClock = { 20L }
      val firstStore = FileNotificationRecordStore(file, nowMs = testClock)
      firstStore.upsert(
        NotificationRecord(
          id = "persistent-id",
          packageName = "com.chat",
          postedAtMs = 10L,
          senderTier = SenderTier.UNKNOWN,
          urgencyScore = 0,
          baseScore = SenderTier.UNKNOWN.baseScore,
          score = SenderTier.UNKNOWN.baseScore,
          reasonCodes = emptyList(),
          senderKey = "sender-hash",
          conversationKey = "conversation-hash"
        )
      )
      firstStore.updateFeedback("persistent-id", NotificationFeedback.REPLIED)

      val secondStore = FileNotificationRecordStore(file, nowMs = testClock)
      assertEquals(NotificationFeedback.REPLIED, secondStore.find("persistent-id")?.feedback)
      assertEquals(1, secondStore.all().size)
    } finally {
      file.delete()
    }
  }

  @Test
  fun adaptationNeverCancelsWithoutDigestAndNeverRepostsWithoutOpenOriginalFallback() {
    val low = NotificationAdaptationPolicy.decide(
      NotificationAdaptationInput(
        score = 20,
        isSelfNotification = false,
        isOngoing = false,
        hasContent = true,
        hasOpenOriginalFallback = false,
        canPostAttuneNotification = true
      )
    )
    val highWithoutFallback = NotificationAdaptationPolicy.decide(
      NotificationAdaptationInput(
        score = 90,
        isSelfNotification = false,
        isOngoing = false,
        hasContent = true,
        hasOpenOriginalFallback = false,
        canPostAttuneNotification = true
      )
    )

    assertEquals(NotificationAdaptationAction.CANCEL_TO_DIGEST, low.action)
    assertEquals(NotificationAdaptationAction.KEEP_ORIGINAL, highWithoutFallback.action)
    assertEquals("missing_open_original_fallback", highWithoutFallback.reasonCode)
  }

  @Test
  fun guardedRankingNeverPromotesPastKeywordOrQuietsCurrentVivaChange() {
    val scorer = NotificationScorer()
    fun ranked(text: String, rule: ChatRule): NotificationScore {
      val meaning = CollegeNotificationContext.refine(text, NotificationMeaningAnalyzer.analyze(text))
      return scorer.scoreGuarded(meaning, text, SenderTier.UNKNOWN, PersonalSignal.NONE, rule,
        SourceAppCategory.OTHER, NotificationContextSignal(calendarBusy = true))
    }

    assertTrue(ranked("Yesterday's exam finished at 3pm", ChatRule.AUTO).points < NotificationAdaptationPolicy.HIGH_SCORE_THRESHOLD)
    assertTrue(ranked("Tomorrow's viva moved to Room 205 at 2pm", ChatRule.QUIET).points >= 65)
  }

  @Test
  fun highScoreUsesAttuneRepostOnlyWhenTheOriginalCanBeOpened() {
    val decision = NotificationAdaptationPolicy.decide(
      NotificationAdaptationInput(
        score = 80,
        isSelfNotification = false,
        isOngoing = false,
        hasContent = true,
        hasOpenOriginalFallback = true,
        canPostAttuneNotification = true
      )
    )

    assertEquals(NotificationAdaptationAction.REPOST_ATTUNE, decision.action)
  }

  @Test
  fun selfAndProtectedNotificationsAreNeverAdapted() {
    val self = NotificationAdaptationPolicy.decide(
      NotificationAdaptationInput(
        score = 90,
        isSelfNotification = true,
        isOngoing = false,
        hasContent = true,
        hasOpenOriginalFallback = true,
        canPostAttuneNotification = true
      )
    )
    val ongoing = NotificationAdaptationPolicy.decide(
      NotificationAdaptationInput(
        score = 10,
        isSelfNotification = false,
        isOngoing = true,
        hasContent = true,
        hasOpenOriginalFallback = false,
        canPostAttuneNotification = true
      )
    )

    assertEquals(NotificationAdaptationAction.IGNORE_SELF, self.action)
    assertEquals(NotificationAdaptationAction.KEEP_ORIGINAL, ongoing.action)
  }

  @Test
  fun scorePrecedenceOrderHandlesCollidingRulesContextAndFloors() {
    val scorer = NotificationScorer()
    val emergencyText = "Lab closed immediately due to fire alarm, evacuate now"
    val emergencyMeaning = CollegeNotificationContext.refine(
      emergencyText,
      NotificationMeaningAnalyzer.analyze(emergencyText)
    )
    // Quiet rule + suppressing busy context still cannot push SAFETY_CRITICAL below floor 90.
    val safetyUnderQuietAndBusy = scorer.scoreGuarded(
      emergencyMeaning,
      emergencyText,
      SenderTier.UNKNOWN,
      PersonalSignal.NONE,
      ChatRule.QUIET,
      SourceAppCategory.OTHER,
      NotificationContextSignal(calendarBusy = true)
    )
    assertEquals(90, safetyUnderQuietAndBusy.points)

    // Strong TIME_SENSITIVE overrides ChatRule.QUIET and skips the -10 busy penalty, respecting floor 65.
    val deadlineText = "Tomorrow's viva moved to Room 205 at 2pm"
    val deadlineMeaning = CollegeNotificationContext.refine(
      deadlineText,
      NotificationMeaningAnalyzer.analyze(deadlineText)
    )
    val deadlineUnderQuietAndBusy = scorer.scoreGuarded(
      deadlineMeaning,
      deadlineText,
      SenderTier.UNKNOWN,
      PersonalSignal(-20, 1.0, "negative", "Usually skipped"),
      ChatRule.QUIET,
      SourceAppCategory.OTHER,
      NotificationContextSignal(calendarBusy = true)
    )
    assertTrue(
      "Strong time-sensitive must bypass QUIET ceiling and busy penalty, got ${deadlineUnderQuietAndBusy.points}",
      deadlineUnderQuietAndBusy.points >= 65
    )

    // Moderate ACTION_REQUIRED without strong urgency: QUIET caps at 20, suppressing context adjusts to 10,
    // and withGuardedFloor applies floor 42 LAST (max(42, adjusted)) so busy never pushes it into digest.
    val moderateText = "Please fill the feedback form when free"
    val moderateMeaning = NotificationMeaningEvidence(
      intent = NotificationIntent.ACTION_REQUIRED,
      urgency = UrgencySignals(),
      confidence = 0.7f,
      abstain = false,
      reasonCodes = listOf("action_required"),
      source = "fused"
    )
    val quietModerateClear = scorer.scoreGuarded(
      moderateMeaning,
      moderateText,
      SenderTier.UNKNOWN,
      PersonalSignal.NONE,
      ChatRule.QUIET,
      SourceAppCategory.OTHER,
      NotificationContextSignal(calendarBusy = false)
    )
    assertEquals("QUIET + floor 42 + 0 adjustment should settle at 42", 42, quietModerateClear.points)

    val quietModerateBusy = scorer.scoreGuarded(
      moderateMeaning,
      moderateText,
      SenderTier.UNKNOWN,
      PersonalSignal.NONE,
      ChatRule.QUIET,
      SourceAppCategory.OTHER,
      NotificationContextSignal(calendarBusy = true)
    )
    assertEquals("Floor 42 is applied after -10 suppressing context adjustment", 42, quietModerateBusy.points)

    // ALWAYS_PRIORITY floors base score at 90; suppressing busy context without strong signal subtracts 10 -> 80.
    val casualMeaning = NotificationMeaningEvidence(
      intent = NotificationIntent.INFORMATIONAL,
      urgency = UrgencySignals(),
      confidence = 0.6f,
      abstain = false,
      reasonCodes = emptyList(),
      source = "fused"
    )
    val alwaysPriorityBusy = scorer.scoreGuarded(
      casualMeaning,
      "Hey check this meme",
      SenderTier.UNKNOWN,
      PersonalSignal.NONE,
      ChatRule.ALWAYS_PRIORITY,
      SourceAppCategory.MESSAGING,
      NotificationContextSignal(calendarBusy = true)
    )
    assertEquals(80, alwaysPriorityBusy.points)
  }
}

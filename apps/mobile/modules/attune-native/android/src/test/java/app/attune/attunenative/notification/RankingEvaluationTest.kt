package app.attune.attunenative.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Labelled English + Hinglish messages, run through the real analyzer -> scorer -> policy.
 *
 * MUST_ALERT     a student must not miss it (exam, deadline, cancellation, timing/venue change...)
 * MUST_NOT_ALERT noise (memes, promotions, likes, greetings)
 * AMBIGUOUS      cannot be judged from the text alone; Attune must leave these where they are
 *
 * Metrics (printed on every run, asserted below):
 *  - important-message recall      MUST_ALERT that became a priority alert          >= 0.95
 *  - false suppression             MUST_ALERT that were hidden in the digest         == 0
 *  - false alerts                  MUST_NOT_ALERT that became a priority alert       == 0
 *  - noise held                    MUST_NOT_ALERT taken out of the shade             >= 0.9
 *  - uncertainty respected         AMBIGUOUS that were hidden                        == 0
 */
class RankingEvaluationTest {
  private enum class Label { MUST_ALERT, MUST_NOT_ALERT, AMBIGUOUS }

  private data class Case(
    val text: String,
    val label: Label,
    val tier: SenderTier = SenderTier.UNKNOWN,
    val packageName: String = "com.whatsapp"
  )

  private val corpus = listOf(
    // ── Must alert ──
    Case("Exam hall changed to B-204, reporting 9:45 sharp.", Label.MUST_ALERT),
    Case("Tomorrow's DBMS class is cancelled", Label.MUST_ALERT),
    Case("kal ki class nahi hogi, sir ne bola", Label.MUST_ALERT),
    Case("Lab shifted to room 305 today", Label.MUST_ALERT),
    Case("Lecture preponed to 9 am tomorrow", Label.MUST_ALERT),
    Case("Assignment submit by 11:59 pm tonight", Label.MUST_ALERT),
    Case("Urgent: call me now", Label.MUST_ALERT),
    Case("Viva postponed to Monday", Label.MUST_ALERT),
    Case("mid sem ka venue badal gaya, ab audi mein hai", Label.MUST_ALERT),
    Case("Deadline extended till Friday 5 pm", Label.MUST_ALERT),
    Case("jaldi call karo, zaroori hai", Label.MUST_ALERT),
    Case("Today's lab is off, sir is on leave", Label.MUST_ALERT),
    Case("Quiz at 2 pm in seminar hall, don't be late", Label.MUST_ALERT),
    Case("Practical exam timing changed to 11:30", Label.MUST_ALERT),
    Case("@Prince please send the report asap", Label.MUST_ALERT),
    Case("Beta ghar kab aaoge?", Label.MUST_ALERT, tier = SenderTier.FAMILY),
    Case("Meeting moved to 4 pm today", Label.MUST_ALERT),
    Case("Bus will not come tomorrow, college closed", Label.MUST_ALERT),
    Case("Submit lab record before 10 am", Label.MUST_ALERT),
    Case("Placement drive: last date to register is today", Label.MUST_ALERT, packageName = "com.google.android.gm"),
    Case("Internship offer letter attached, reply by tomorrow", Label.MUST_ALERT, packageName = "com.google.android.gm"),
    Case("Class test kal 10 baje", Label.MUST_ALERT),
    Case("URGENTTT pls pick up the phone", Label.MUST_ALERT),
    Case("aaj ka lecture cancel ho gaya", Label.MUST_ALERT),
    Case("Hi all, exam postponed to next week", Label.MUST_ALERT),

    // ── Must not alert ──
    Case("\ud83d\ude02\ud83d\ude02 this meme is literally us", Label.MUST_NOT_ALERT),
    Case("karan.03 and 4 others liked your reel", Label.MUST_NOT_ALERT, packageName = "com.instagram.android"),
    Case("FLAT 60% OFF ends tonight \ud83d\udd25", Label.MUST_NOT_ALERT, packageName = "com.myntra.android"),
    Case("Good morning everyone \ud83c\udf38", Label.MUST_NOT_ALERT),
    Case("hahaha", Label.MUST_NOT_ALERT),
    Case("Sticker", Label.MUST_NOT_ALERT),
    Case("Hungry? Get 50% off on your first order, use code TASTY", Label.MUST_NOT_ALERT, packageName = "in.swiggy.android"),
    Case("Happy birthday bhai \ud83c\udf89\ud83c\udf89", Label.MUST_NOT_ALERT),
    Case("rahul_22 started following you", Label.MUST_NOT_ALERT, packageName = "com.instagram.android"),
    Case("Big sale is live! Shop now", Label.MUST_NOT_ALERT, packageName = "com.flipkart.android"),
    Case("lol same", Label.MUST_NOT_ALERT),
    Case("\ud83d\udc4d", Label.MUST_NOT_ALERT),
    Case("New post from IIT memes", Label.MUST_NOT_ALERT, packageName = "com.facebook.katana"),
    Case("gn all", Label.MUST_NOT_ALERT),
    Case("Price drop on items in your cart", Label.MUST_NOT_ALERT, packageName = "in.amazon.mShop.android.shopping"),
    Case("thanks bro", Label.MUST_NOT_ALERT),
    Case("Hurry! Last day of the mega sale, urgent deals inside", Label.MUST_NOT_ALERT, packageName = "com.meesho.supply"),

    // ── Ambiguous: leave in place ──
    Case("anyone have notes for unit 3?", Label.AMBIGUOUS),
    Case("photo shared", Label.AMBIGUOUS),
    Case("kal milte hain", Label.AMBIGUOUS),
    Case("Where are you?", Label.AMBIGUOUS),
    Case("Can you send me the file", Label.AMBIGUOUS),
    Case("bhai sun", Label.AMBIGUOUS),
    Case("I'll be there in 10", Label.AMBIGUOUS),
    Case("Did anyone understand today's lecture?", Label.AMBIGUOUS),
    Case("\ud83c\udfa4 Voice message (0:12)", Label.AMBIGUOUS)
  )

  private val scorer = NotificationScorer()

  private fun route(case: Case): NotificationAdaptationAction {
    val score = scorer.score(
      RankingInput(
        understanding = MessageAnalyzer.analyze(case.text),
        senderTier = case.tier,
        appCategory = SourceAppCategory.of(case.packageName)
      )
    )
    return NotificationAdaptationPolicy.decide(
      NotificationAdaptationInput(
        score = score.points,
        isSelfNotification = false,
        isOngoing = false,
        hasContent = true,
        hasOpenOriginalFallback = true,
        canPostAttuneNotification = true,
        confidence = score.confidence
      )
    ).action
  }

  @Test
  fun rankingMeetsRecallSuppressionAndUncertaintyTargets() {
    val results = corpus.map { it to route(it) }
    val important = results.filter { it.first.label == Label.MUST_ALERT }
    val noise = results.filter { it.first.label == Label.MUST_NOT_ALERT }
    val ambiguous = results.filter { it.first.label == Label.AMBIGUOUS }

    val recall = important.count { it.second == NotificationAdaptationAction.REPOST_ATTUNE }.toDouble() / important.size
    val falseSuppressed = important.filter { it.second == NotificationAdaptationAction.CANCEL_TO_DIGEST }
    val falseAlerts = noise.filter { it.second == NotificationAdaptationAction.REPOST_ATTUNE }
    val noiseHeld = noise.count { it.second == NotificationAdaptationAction.CANCEL_TO_DIGEST }.toDouble() / noise.size
    val ambiguousHidden = ambiguous.filter { it.second == NotificationAdaptationAction.CANCEL_TO_DIGEST }

    println(
      "Ranking evaluation over ${corpus.size} labelled messages: recall=%.2f falseSuppression=%d falseAlerts=%d noiseHeld=%.2f ambiguousHidden=%d"
        .format(recall, falseSuppressed.size, falseAlerts.size, noiseHeld, ambiguousHidden.size)
    )
    results.filter { (case, action) ->
      (case.label == Label.MUST_ALERT && action != NotificationAdaptationAction.REPOST_ATTUNE) ||
        (case.label == Label.MUST_NOT_ALERT && action != NotificationAdaptationAction.CANCEL_TO_DIGEST) ||
        (case.label == Label.AMBIGUOUS && action == NotificationAdaptationAction.CANCEL_TO_DIGEST)
    }.forEach { (case, action) -> println("  miss: [${case.label}] '${case.text}' -> $action") }

    assertEquals("important messages hidden: ${falseSuppressed.map { it.first.text }}", 0, falseSuppressed.size)
    assertEquals("noise that alerted: ${falseAlerts.map { it.first.text }}", 0, falseAlerts.size)
    assertEquals("ambiguous messages hidden: ${ambiguousHidden.map { it.first.text }}", 0, ambiguousHidden.size)
    assertTrue("recall $recall below target", recall >= 0.95)
    assertTrue("noise held $noiseHeld below target", noiseHeld >= 0.9)
  }

  @Test
  fun guardedPipelineNeverSuppressesImportantOrAmbiguousMessages() {
    val guardedResults = corpus.map { case ->
      val rules = CollegeNotificationContext.refine(case.text, NotificationMeaningAnalyzer.analyze(case.text))
      val meaning = NotificationSemanticFusion.combine(rules, null)
      val score = scorer.scoreGuarded(
        meaning = meaning,
        text = case.text,
        tier = case.tier,
        personal = PersonalSignal.NONE,
        rule = ChatRule.AUTO,
        app = SourceAppCategory.of(case.packageName),
        context = NotificationContextSignal()
      )
      val action = NotificationAdaptationPolicy.decide(
        NotificationAdaptationInput(
          score = score.points,
          isSelfNotification = false,
          isOngoing = false,
          hasContent = true,
          hasOpenOriginalFallback = true,
          canPostAttuneNotification = true,
          interpretationCertain = !meaning.abstain && case.text.isNotBlank(),
          confidence = score.confidence
        )
      ).action
      case to action
    }
    val falseSuppressed = guardedResults.filter { it.first.label == Label.MUST_ALERT && it.second == NotificationAdaptationAction.CANCEL_TO_DIGEST }
    val falseAlerts = guardedResults.filter { it.first.label == Label.MUST_NOT_ALERT && it.second == NotificationAdaptationAction.REPOST_ATTUNE }
    val ambiguousHidden = guardedResults.filter { it.first.label == Label.AMBIGUOUS && it.second == NotificationAdaptationAction.CANCEL_TO_DIGEST }
    val important = guardedResults.filter { it.first.label == Label.MUST_ALERT }
    val noise = guardedResults.filter { it.first.label == Label.MUST_NOT_ALERT }
    val recall = important.count { it.second == NotificationAdaptationAction.REPOST_ATTUNE }.toDouble() / important.size
    val noiseHeld = noise.count { it.second == NotificationAdaptationAction.CANCEL_TO_DIGEST }.toDouble() / noise.size
    println("Guarded rule-only evaluation: recall=%.2f noiseHeld=%.2f".format(recall, noiseHeld))

    assertEquals("guarded pipeline hid important messages: ${falseSuppressed.map { it.first.text }}", 0, falseSuppressed.size)
    assertEquals("guarded pipeline alerted on noise: ${falseAlerts.map { it.first.text }}", 0, falseAlerts.size)
    assertEquals("guarded pipeline hid ambiguous messages: ${ambiguousHidden.map { it.first.text }}", 0, ambiguousHidden.size)
    // Without the ONNX semantic model, promotions/greetings with canRefineWithModel=true abstain (noiseHeld=0),
    // while anchored college schedules and explicit urgent requests still alert without a model.
    assertTrue("guarded rule-only recall $recall below baseline 0.24", recall >= 0.24)
  }

  @Test
  fun everyAmbiguousMessageIsMarkedUncertainOrMidBand() {
    corpus.filter { it.label == Label.AMBIGUOUS }.forEach { case ->
      val score = scorer.score(RankingInput(MessageAnalyzer.analyze(case.text), appCategory = SourceAppCategory.of(case.packageName)))
      assertTrue(
        "'${case.text}' scored ${score.points} with confidence ${score.confidence}",
        score.points > NotificationAdaptationPolicy.LOW_SCORE_THRESHOLD || score.uncertain
      )
    }
  }
}

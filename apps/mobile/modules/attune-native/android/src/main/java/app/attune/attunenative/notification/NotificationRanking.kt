package app.attune.attunenative.notification

import java.util.Locale

enum class SenderTier(val baseScore: Int, val points: Int, val label: String) {
  FAMILY(42, 18, "Tagged as family"),
  CLOSE(34, 12, "Tagged as close friend"),
  CLASS(27, 8, "Tagged as class"),
  WORK(25, 8, "Tagged as work"),
  UNKNOWN(14, 0, "Sender not tagged");

  companion object {
    fun fromWire(value: String?): SenderTier? {
      val normalized = value?.trim()?.uppercase(Locale.ROOT) ?: return null
      return values().firstOrNull { it.name == normalized }
    }
  }
}

enum class NotificationFeedback(val adjustment: Int) {
  NONE(0),
  OPENED(5),
  REPLIED(12),
  DISMISSED(-8),
  MARKED_IMPORTANT(22),
  MARKED_NOT_IMPORTANT(-24),
  FAMILY(0),
  CLOSE(0),
  CLASS(0),
  WORK(0);

  companion object {
    fun fromWire(value: String): NotificationFeedback? {
      val normalized = value.trim().replace('-', '_').replace(' ', '_')
      return values().firstOrNull { it.name.equals(normalized, ignoreCase = true) }
        ?: when (normalized.lowercase(Locale.ROOT)) {
          "important" -> MARKED_IMPORTANT
          "not_important", "notimportant" -> MARKED_NOT_IMPORTANT
          "family_contact" -> FAMILY
          "close_contact" -> CLOSE
          "classmate" -> CLASS
          "coworker" -> WORK
          else -> null
        }
    }
  }

  fun senderTierOverride(): SenderTier? = when (this) {
    FAMILY -> SenderTier.FAMILY
    CLOSE -> SenderTier.CLOSE
    CLASS -> SenderTier.CLASS
    WORK -> SenderTier.WORK
    else -> null
  }
}

data class UrgencySignals(
  val explicitUrgency: Boolean = false,
  val deadline: Boolean = false,
  val directMention: Boolean = false,
  val callbackRequest: Boolean = false,
  val timeSensitive: Boolean = false
) {
  val score: Int
    get() = listOf(
      explicitUrgency to 24,
      deadline to 18,
      directMention to 10,
      callbackRequest to 12,
      timeSensitive to 10
    ).filter { it.first }.sumOf { it.second }.coerceAtMost(50)

  val reasonCodes: List<String>
    get() = buildList {
      if (explicitUrgency) add("explicit_urgency")
      if (deadline) add("deadline")
      if (directMention) add("direct_mention")
      if (callbackRequest) add("callback_request")
      if (timeSensitive) add("time_sensitive")
    }
}

data class NotificationSignal(
  val senderTier: SenderTier,
  val urgency: UrgencySignals,
  val feedback: NotificationFeedback = NotificationFeedback.NONE,
  val meaning: NotificationMeaningEvidence? = null,
  val context: NotificationContextSignal = NotificationContextSignal()
)

/** Live context reduced to interruption evidence before it reaches ranking. */
data class NotificationContextSignal(
  val interruptibilityScore: Int? = null,
  val calendarBusy: Boolean = false,
  val reasonCodes: List<String> = emptyList()
) {
  val suppressing: Boolean
    get() = calendarBusy || (interruptibilityScore != null && interruptibilityScore <= 45)
}

data class NotificationScore(
  val points: Int,
  val basePoints: Int,
  val urgencyScore: Int,
  val reasonCodes: List<String>,
  val confidence: Double = 1.0,
  val components: ScoreComponents = ScoreComponents(0, 0, 0, 0, 0),
  val explanation: List<ExplanationLine> = emptyList()
) {
  val uncertain: Boolean get() = confidence < NotificationScorer.MIN_CONFIDENCE_TO_HOLD
}

class NotificationScorer {
  fun score(signal: NotificationSignal): NotificationScore {
    val senderTier = signal.feedback.senderTierOverride() ?: signal.senderTier
    val base = (senderTier.baseScore + signal.urgency.score).coerceIn(0, 100)
    val reasons = buildList {
      add("sender_${senderTier.name.lowercase(Locale.ROOT)}")
      addAll(signal.urgency.reasonCodes)
      when (signal.feedback) {
        NotificationFeedback.NONE -> Unit
        NotificationFeedback.OPENED -> add("previously_opened")
        NotificationFeedback.REPLIED -> add("previously_replied")
        NotificationFeedback.DISMISSED -> add("previously_dismissed")
        NotificationFeedback.MARKED_IMPORTANT -> add("marked_important")
        NotificationFeedback.MARKED_NOT_IMPORTANT -> add("marked_not_important")
        NotificationFeedback.FAMILY,
        NotificationFeedback.CLOSE,
        NotificationFeedback.CLASS,
        NotificationFeedback.WORK -> add("sender_tag_${signal.feedback.name.lowercase(Locale.ROOT)}")
      }
    }
    val meaning = signal.meaning
    val floor = if (meaning != null && !meaning.abstain) when (meaning.intent) {
      NotificationIntent.SAFETY_CRITICAL -> 90
      NotificationIntent.TIME_SENSITIVE -> 65
      NotificationIntent.ACTION_REQUIRED -> if (meaning.urgency.deadline || meaning.urgency.timeSensitive) 65 else 42
      else -> 0
    } else 0
    val semanticBase = maxOf(floor, base)
    val contextProtected = meaning != null && !meaning.abstain && when (meaning.intent) {
      NotificationIntent.SAFETY_CRITICAL,
      NotificationIntent.TIME_SENSITIVE -> true
      NotificationIntent.ACTION_REQUIRED -> meaning.urgency.deadline || meaning.urgency.timeSensitive
      else -> false
    }
    val contextAdjustment = when {
      contextProtected -> 0
      signal.context.suppressing -> -10
      signal.context.interruptibilityScore != null && signal.context.interruptibilityScore >= 75 -> 4
      else -> 0
    }
    val contextReasons = when {
      contextAdjustment < 0 -> listOf("current_context_protects_attention") + signal.context.reasonCodes.filter {
        it in setOf("calendar_busy", "foreground_meeting", "in_vehicle", "foreground_navigation", "headphones_connected")
      }
      contextAdjustment > 0 -> listOf("current_context_is_available")
      else -> emptyList()
    }
    val contextBase = (semanticBase + contextAdjustment).coerceIn(0, 100)
    return NotificationScore(
      points = maxOf(floor, (contextBase + signal.feedback.adjustment).coerceIn(0, 100)),
      basePoints = maxOf(floor, contextBase),
      urgencyScore = signal.urgency.score,
      reasonCodes = (reasons + meaning?.reasonCodes.orEmpty() + contextReasons).distinct()
    )
  }

  /** Message cues can explain a confirmed intent, but cannot turn keywords into urgency. */
  fun scoreGuarded(
    meaning: NotificationMeaningEvidence, text: String, tier: SenderTier, personal: PersonalSignal,
    rule: ChatRule, app: SourceAppCategory, context: NotificationContextSignal
  ): NotificationScore {
    val confirmed = meaning.intent.takeUnless { meaning.abstain }
    val strong = confirmed == NotificationIntent.SAFETY_CRITICAL ||
      confirmed == NotificationIntent.TIME_SENSITIVE ||
      (confirmed == NotificationIntent.ACTION_REQUIRED && (meaning.urgency.deadline || meaning.urgency.timeSensitive))
    val floor = when {
      confirmed == NotificationIntent.SAFETY_CRITICAL -> 90
      strong -> 65
      confirmed == NotificationIntent.ACTION_REQUIRED -> 42
      else -> 0
    }
    // When the meaning check abstains, the English/Hinglish analyzer may still settle a clear case
    // (exam/cancellation/deadline/urgency, or obvious noise). Anything less decisive stays empty.
    val fallback = confirmed == null && text.length <= 4_096 && LexicalFallback.decisive(text)
    val understood = if (fallback) MessageAnalyzer.analyze(text) else if (confirmed == null || text.length > 4_096) MessageUnderstanding.EMPTY else {
      val cues = MessageAnalyzer.analyze(text).signals
      MessageUnderstanding.fromCodes(cues.filter {
        when {
          strong -> it.isPositive
          confirmed == NotificationIntent.ACTION_REQUIRED -> it == MessageSignal.CALLBACK_REQUEST || it == MessageSignal.DIRECT_QUESTION
          else -> !it.isPositive
        }
      }.map { it.code })
    }
    val adjustment = when {
      strong -> 0
      context.suppressing -> -10
      (context.interruptibilityScore ?: 0) >= 75 -> 4
      else -> 0
    }
    val input = RankingInput(understood, tier, personal, if (strong && rule == ChatRule.QUIET) ChatRule.AUTO else rule, app)
    val score = score(input)
    val confidence = when {
      fallback -> score.confidence
      confirmed == null -> 0.0
      else -> maxOf(score.confidence, meaning.confidence.toDouble())
    }
    return score.copy(confidence = confidence)
      .withGuardedFloor(floor, adjustment, meaning.reasonCodes)
  }

  internal fun NotificationScore.withGuardedFloor(floor: Int, adjustment: Int, reasons: List<String>): NotificationScore {
    val adjusted = (points + adjustment).coerceIn(0, 100)
    val result = maxOf(floor, adjusted)
    val guard = if (floor > 0) listOf(ExplanationLine("semantic_floor_$floor", "Current message meaning", result - adjusted)) else emptyList()
    val context = if (adjusted != points) listOf(ExplanationLine("live_context", "Current interruption context", adjusted - points)) else emptyList()
    return copy(points = result, basePoints = maxOf(floor, (basePoints + adjustment).coerceIn(0, 100)),
      reasonCodes = (reasonCodes + reasons + (guard + context).map { it.code }).distinct(),
      explanation = explanation + guard + context)
  }

  fun score(input: RankingInput): NotificationScore {
    val understanding = input.understanding
    val senderPoints = input.senderTier.points
    val messagePoints = understanding.points
    // An app prior must never bury a message that clearly matters.
    val appPoints = if (understanding.hasStrongSignal) 0 else input.appCategory.points
    val historyPoints = input.personal.points.coerceIn(-MAX_HISTORY, MAX_HISTORY)
    val base = (NEUTRAL + senderPoints + messagePoints + appPoints).coerceIn(0, 100)
    val beforeRule = (base + historyPoints).coerceIn(0, 100)

    val afterRule = when (input.rule) {
      ChatRule.AUTO -> beforeRule
      ChatRule.ALWAYS_PRIORITY -> maxOf(beforeRule, ALWAYS_PRIORITY_FLOOR)
      ChatRule.QUIET -> if (understanding.hasStrongSignal) beforeRule else minOf(beforeRule, QUIET_CEILING)
    }
    val rulePoints = afterRule - beforeRule

    val tierKnown = input.senderTier != SenderTier.UNKNOWN
    val confidence = (
      BASE_CONFIDENCE +
        0.5 * understanding.evidence +
        0.25 * input.personal.evidence +
        (if (tierKnown) 0.15 else 0.0) +
        (if (input.rule != ChatRule.AUTO) 0.3 else 0.0)
      ).coerceIn(0.0, 1.0)

    val explanation = buildList {
      if (tierKnown) add(ExplanationLine("sender_${input.senderTier.name.lowercase(Locale.ROOT)}", input.senderTier.label, senderPoints))
      understanding.signals.forEach { add(ExplanationLine(it.code, it.label, it.points)) }
      if (appPoints != 0 && input.appCategory.label != null) {
        add(ExplanationLine("app_${input.appCategory.name.lowercase(Locale.ROOT)}", input.appCategory.label, appPoints))
      }
      if (historyPoints != 0 && input.personal.reasonCode != null && input.personal.label != null) {
        add(ExplanationLine(input.personal.reasonCode, input.personal.label, historyPoints))
      }
      when (input.rule) {
        ChatRule.AUTO -> Unit
        ChatRule.ALWAYS_PRIORITY -> add(ExplanationLine("rule_always_priority", "You set this chat to always priority", rulePoints))
        ChatRule.QUIET -> add(
          if (understanding.hasStrongSignal) {
            ExplanationLine("rule_quiet_breakthrough", "Quiet chat, but this message looked important", 0)
          } else {
            ExplanationLine("rule_quiet", "You set this chat to quiet", rulePoints)
          }
        )
      }
      if (understanding.signals.isEmpty() && !tierKnown && historyPoints == 0 && input.rule == ChatRule.AUTO) {
        add(ExplanationLine("no_signal", "Nothing in this message or your history says it matters yet", 0))
      }
    }

    val reasonCodes = buildList {
      add("sender_${input.senderTier.name.lowercase(Locale.ROOT)}")
      explanation.map { it.code }.filterNot { it.startsWith("sender_") }.forEach(::add)
    }.distinct()

    return NotificationScore(
      points = afterRule,
      basePoints = base,
      urgencyScore = messagePoints,
      reasonCodes = reasonCodes,
      confidence = confidence,
      components = ScoreComponents(senderPoints, messagePoints, appPoints, historyPoints, rulePoints),
      explanation = explanation
    )
  }

  companion object {
    const val NEUTRAL = 50
    const val MAX_HISTORY = 20
    const val ALWAYS_PRIORITY_FLOOR = 90
    const val QUIET_CEILING = 20
    const val BASE_CONFIDENCE = 0.15
    const val MIN_CONFIDENCE_TO_HOLD = 0.4
  }
}

/**
 * Resolves only explicit local sender/conversation tags. Without one, UNKNOWN is intentional:
 * response history can adjust a notification's score, but it cannot honestly identify family,
 * classmates, or work contacts by itself.
 */
object LocalSenderTierResolver {
  fun resolve(
    history: Iterable<NotificationRecord>,
    senderKey: String?,
    conversationKey: String?
  ): SenderTier {
    if (senderKey == null && conversationKey == null) return SenderTier.UNKNOWN

    val conversationMatch = history
      .filter { conversationKey != null && it.conversationKey == conversationKey }
      .sortedByDescending { it.postedAtMs }
      .mapNotNull { it.feedback.senderTierOverride() }
      .firstOrNull()
    if (conversationMatch != null) return conversationMatch

    return history
      .filter { senderKey != null && it.senderKey == senderKey }
      .sortedByDescending { it.postedAtMs }
      .mapNotNull { it.feedback.senderTierOverride() }
      .firstOrNull()
      ?: SenderTier.UNKNOWN
  }
}

/** Reuses the most recent explicit local response for the same conversation or sender. */
object LocalNotificationFeedbackResolver {
  fun resolve(
    history: Iterable<NotificationRecord>,
    senderKey: String?,
    conversationKey: String?,
    nowMs: Long? = null
  ): NotificationFeedback = resolveRecord(history, senderKey, conversationKey, nowMs)?.feedback ?: NotificationFeedback.NONE

  fun resolveRecord(
    history: Iterable<NotificationRecord>, senderKey: String?, conversationKey: String?, nowMs: Long? = null
  ): NotificationRecord? {
    if (senderKey == null && conversationKey == null) return null

    val matching = history
      .filter { record ->
        val sameContext = if (conversationKey != null) record.conversationKey == conversationKey
          else senderKey != null && record.senderKey == senderKey && record.conversationKey == null
        sameContext && (nowMs == null || nowMs - (record.feedbackAtMs ?: record.postedAtMs) in 0L..14L * 24 * 60 * 60 * 1000)
      }
      .sortedByDescending { it.postedAtMs }

    return matching
      .firstOrNull { it.feedback != NotificationFeedback.NONE && it.feedback.senderTierOverride() == null }
  }
}

object UrgencyDetector {
  /** Compatibility API: uses the same scoped current-message analysis as the live listener. */
  fun detect(text: CharSequence?): UrgencySignals = CollegeNotificationContext.refine(
    text?.toString().orEmpty(), NotificationMeaningAnalyzer.analyze(text)
  ).urgency
}

/**
 * Settles clear messages when the meaning check abstains. Decisive means either a strong
 * student-critical signal (exam, cancellation, timing/venue change, deadline, explicit urgency,
 * call request) or unambiguous noise (promotion, social activity, memes, greetings) with no
 * positive signal. Everything else stays "unsure" and is left where the source app put it.
 */
object LexicalFallback {
  fun decisive(text: String): Boolean {
    val understanding = MessageAnalyzer.analyze(text)
    val strongPositive = understanding.signals.any { it.strong }
    // A bare greeting ("hi", "hello") often starts a real 1:1 conversation, so on its own it is
    // not treated as noise; greetings count only alongside memes, promotions or social activity.
    val clearNoise = understanding.signals.isNotEmpty() &&
      understanding.signals.none { it.isPositive } &&
      understanding.signals != setOf(MessageSignal.GREETING) &&
      understanding.evidence >= 0.6
    return strongPositive || clearNoise
  }
}

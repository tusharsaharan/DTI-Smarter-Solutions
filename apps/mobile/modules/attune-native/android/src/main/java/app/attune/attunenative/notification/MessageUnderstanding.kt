package app.attune.attunenative.notification

import java.util.Locale

/**
 * What a single message says, reduced to explainable signals.
 *
 * This is a lexicon + pattern pipeline for English, romanised Hindi (Hinglish) and the mix of
 * the two. It does not use an ML model. Every signal is explainable on the notification screen,
 * and the labelled corpus in the unit tests measures how well it ranks.
 *
 * [strong] signals are the ones a student must not miss (exam, deadline, cancellation, timing or
 * venue change, explicit urgency, call request). They also break through a "quiet" chat rule.
 */
enum class MessageSignal(
  val code: String,
  val points: Int,
  val label: String,
  val strong: Boolean = false,
  val evidence: Double = 0.3
) {
  EXPLICIT_URGENCY("explicit_urgency", 22, "Says it is urgent", strong = true, evidence = 0.6),
  CANCELLATION("cancellation", 22, "Something was cancelled or called off", strong = true, evidence = 0.6),
  SCHEDULE_CHANGE("schedule_change", 20, "Timing changed", strong = true, evidence = 0.6),
  VENUE_CHANGE("venue_change", 20, "Room or venue changed", strong = true, evidence = 0.6),
  EXAM("exam", 14, "Exam, test or viva", strong = true, evidence = 0.5),
  DEADLINE("deadline", 14, "Deadline or submission", strong = true, evidence = 0.5),
  CALLBACK_REQUEST("callback_request", 14, "Asks you to call", strong = true, evidence = 0.5),
  DIRECT_MENTION("direct_mention", 12, "Mentions someone with @", evidence = 0.4),
  TIME_REFERENCE("time_reference", 6, "Mentions a time or day"),
  DIRECT_QUESTION("direct_question", 4, "Asks a question"),
  NO_RUSH("no_rush", -8, "Says there is no rush", evidence = 0.4),
  GREETING("greeting", -16, "Greeting or wishes", evidence = 0.6),
  CASUAL_CHATTER("casual_chatter", -16, "Casual chat, memes or stickers", evidence = 0.6),
  SOCIAL_ACTIVITY("social_activity", -18, "Likes, follows or other social activity", evidence = 0.8),
  PROMOTION("promotion", -24, "Looks like a promotion or offer", evidence = 0.8);

  val isPositive: Boolean get() = points > 0
}

data class MessageUnderstanding(
  val signals: Set<MessageSignal>,
  /** Sum of signal points, bounded to [MessageAnalyzer.MAX_NEGATIVE, MessageAnalyzer.MAX_POSITIVE]. */
  val points: Int,
  /** 0..1, how much the text itself told us. 0 means the text gave no usable signal. */
  val evidence: Double
) {
  val hasStrongSignal: Boolean get() = signals.any { it.strong }
  val hasNegativeSignal: Boolean get() = signals.any { !it.isPositive }

  companion object {
    val EMPTY = MessageUnderstanding(emptySet(), 0, 0.0)

    /** Rebuilds the understanding from stored signal codes, so feedback can re-score without the text. */
    fun fromCodes(codes: Collection<String>): MessageUnderstanding {
      val signals = MessageSignal.values().filter { it.code in codes }.toCollection(linkedSetOf())
      return MessageUnderstanding(
        signals = signals,
        points = signals.sumOf { it.points }.coerceIn(MessageAnalyzer.MAX_NEGATIVE, MessageAnalyzer.MAX_POSITIVE),
        evidence = signals.sumOf { it.evidence }.coerceAtMost(1.0)
      )
    }
  }
}

object MessageAnalyzer {
  const val MAX_POSITIVE = 40
  const val MAX_NEGATIVE = -30

  private fun rx(pattern: String) = Regex(pattern)

  // Shared vocabulary.
  private const val EVENT_WORDS =
    "class|classes|lecture|lectures|lec|lab|labs|exam|exams|test|meeting|session|practical|practicals|" +
      "viva|quiz|tuition|period|seminar|tutorial|workshop|bus|match|event|interview|presentation|ppt|orientation|webinar"
  private const val TIME_WORDS =
    "today|tonight|tomorrow|tmrw|tmr|tomo|aaj|kal|parso|morning|evening|afternoon|noon|subah|shaam|sham|raat|" +
      // Short day names are left out: "sun" and "sat" are also everyday Hinglish words.
      "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
  private const val CLOCK = "\\b\\d{1,2}(?::\\d{2})? ?(?:am|pm|baje)\\b|\\b\\d{1,2}:\\d{2}\\b"

  private val explicitUrgency = rx(
    "\\b(urgent|urgently|asap|emergency|immediately|right now|right away|sos|critical|important|imp|" +
      "zaroori|zaruri|jaruri|jaroori|zarori|jaldi|jldi|turant|fatafat|abhi ke abhi|abhi aao|abhi call)\\b|" +
      "\\b(?:[1-9]|[1-5]\\d|60)\\s*(?:minute|minutes|min|mins)\\s+(?:mein|me)\\b"
  )
  private val noRush = rx(
    "\\b(not urgent|no rush|no hurry|not important|koi jaldi nahi|koi jaldi nhi|jaldi nahi|jaldi nhi|" +
      "koi baat nahi|whenever you(?:'re| are)? free|when(?:ever)? (?:you(?:'re| are)? )?free|jab free ho|" +
      "free hoke|aram se|araam se|take your time|no pressure)\\b"
  )
  private val exam = rx(
    "\\b(exams?|examination|examinations|tests?|quiz|quizzes|viva|vivas|midsems?|mid sems?|mid-sems?|" +
      "endsems?|end sems?|end-sems?|internals?|sessionals?|unit tests?|class tests?|mock tests?|ct-?[1-3]|" +
      "practical exams?|hall ticket|admit card)\\b"
  )
  private val deadline = rx(
    "\\b(deadline|deadlines|due|due date|last date|last day|submit|submitted|submission|submissions|" +
      "assignment|assignments|lab record|lab records|journal)\\b|" +
      "\\b(by|before|till|until) (tonight|today|tomorrow|tmrw|eod|midnight|\\d{1,2}(?::\\d{2})? ?(?:am|pm)?)\\b|" +
      "\\b(kal|aaj|raat|shaam|subah|\\d{1,2}(?::\\d{2})? ?(?:baje)?) tak\\b"
  )
  private val explicitCancellation = rx(
    "\\b(cancell?ed|canceled|cancel ho gay[ai]|cancel hogay[ai]|cancel kar diy[ai]|called off|call(?:ed)? off|" +
      "suspended|no class(?:es)?|no lectures?|no lab|no tuition|no school|no college|holiday declared|" +
      "chutti|chhutti|holiday)\\b|" +
      "\\b(college|school|campus|office|university|institute|coaching)( is| will be| rahega| rahegi)? (closed|band|shut)\\b"
  )
  private val eventWord = rx("\\b($EVENT_WORDS)\\b")
  private val contextualCancellation = rx(
    "\\b(nahi|nahin|nhi|nai|na) (?:hog[ia]|hoga|lagegi|lagega|aayenge|aayega|aayegi|hone wali|hone wala)\\b|" +
      "\\b(off|band|cancel)\\b|\\bwon'?t (?:be )?(?:happening|held|taking place|happen)\\b|" +
      "\\bnot (?:be )?(?:happening|held|taking place)\\b|\\bwill not (?:be )?(?:held|happen|come)\\b|\\bwon'?t come\\b"
  )
  private val rescheduled = rx("\\b(postponed|post poned|preponed|pre poned|rescheduled|re-scheduled|delayed|advanced)\\b")
  private val changeVerb = rx(
    "\\b(shifted|shift|moved|move|changed|change|pushed|badal gay[ai]|badal diy[ai]|badla|badli|instead of|" +
      "now at|now from|now in|will now|starts? at|will start at|will be at|will be held|is now|ab \\d)\\b"
  )
  private val clock = rx(CLOCK)
  private val timeWord = rx("\\b($TIME_WORDS|time|timing|timings|schedule)\\b")
  private val venueWord = rx(
    "\\b(room|rooms|hall|lab|venue|block|auditorium|audi|classroom|class room|floor|building|ground|campus|" +
      "library|seminar hall|cabin|gate|wing)\\b|\\b[a-z]-?\\d{3,4}\\b|\\b[a-z]-\\d{2}\\b"
  )
  private val venueMove = rx(
    "\\b(shifted|shift|moved|move|changed|change|badal gay[ai]|badla|badli|instead|now in|will be in|" +
      "will be held in|go to|come to|report to|reporting at|aa jao|pahuncho)\\b"
  )
  private val callback = rx(
    "\\b(call me|call karo|call kar(?:na|o|de|dena)?|phone karo|phone kar(?:na|o|de|dena)?|ring me|call back|" +
      "callback|give me a call|pick up|pick (?:the )?phone|phone utha(?:o|na)?|call utha(?:o|na)?|" +
      "baat karni hai|baat karo|missed call|call asap)\\b"
  )
  private val mention = rx("(^|\\s)@[\\p{L}\\p{N}_.+]+")
  private val timeReference = rx("\\b($TIME_WORDS)\\b|$CLOCK")
  private val question = rx(
    "\\?\\s*$|^(kya|kab|kahan|kaha|kaun|kitne|kitna|kaise|kidhar|when|where|what time|can you|could you|" +
      "will you|are you|r u|did you|have you|anyone|koi)\\b"
  )
  private val greeting = rx(
    "^(good (?:morning|night|evening|afternoon)|gm|gn|hi|hii|hello|helo|hey|heya|happy (?:birthday|bday|diwali|holi|" +
      "new year|dussehra|eid|christmas|independence day)|hbd|many many happy returns|congrat(?:s|ulations)|" +
      "shubh|jai (?:shri|shree|mata)|radhe radhe|thank(?:s| you)|thanku|thnx|ty|welcome|ok|okay|okk|k)\\b"
  )
  private val casual = rx("\\b(lol|lmao|lmfao|rofl|meme|memes|bruh|xd|(?:ha){2,}|(?:he){2,}|(?:hi){3,})\\b")
  private val laughEmoji = rx("[\\x{1F602}\\x{1F923}\\x{1F606}\\x{1F639}\\x{1F605}]")
  private val mediaOnly = rx(
    "^(?:\\p{So}\\s*)?(sticker|gif|photo|image|video|<media omitted>|image omitted|sticker omitted|gif omitted|" +
      "video omitted|this message was deleted|you deleted this message)$"
  )
  private val social = rx(
    "\\b(liked your|likes your|reacted (?:to|with)|commented on|started following|followed you|is following you|" +
      "new follower|tagged you|mentioned you in (?:a |their |his |her )?(?:story|comment|post|reel)|" +
      "shared a (?:post|reel|story)|posted a (?:story|reel|post|photo|video)|is live|went live|" +
      "sent you a (?:reel|post)|viewed your|added to (?:their|her|his) story|people you may know|" +
      "suggested for you|new post from)\\b"
  )
  private val promotion = rx(
    "\\b\\d{1,2}% (?:off|discount|cashback)\\b|\\b(flat \\d+|upto \\d+|up to \\d+% |use code|promo code|coupon|" +
      "cashback|shop now|order now|buy now|book now|limited time|limited period|free delivery|unsubscribe|" +
      "lowest price|best price|mega sale|big sale|end of season|bumper|grab (?:now|the deal|yours)|" +
      "claim (?:your|now)|win (?:a|big|exciting)|special offer|offer ends|offer valid|offers on|deal of the day|" +
      "price drop|back in stock|exclusive deal)\\b|\\b(sale)\\b"
  )
  private val nonPromotionalOffer = rx("\\b(offer letter|job offer|internship offer|placement offer)\\b")
  private val hasLetterOrDigit = rx("[\\p{L}\\p{N}]")

  /** Lowercase, unify quotes, collapse repeated letters ("urgenttt" -> "urgent") and whitespace. */
  fun normalize(text: CharSequence): String = text.toString()
    .lowercase(Locale.ROOT)
    .replace('‘', '\'')
    .replace('’', '\'')
    .replace(Regex("(\\p{L})\\1{2,}"), "$1")
    .replace(Regex("\\s+"), " ")
    .trim()

  /** Text is inspected only for the duration of this call; nothing is retained. */
  fun analyze(text: CharSequence?): MessageUnderstanding {
    if (text.isNullOrBlank()) return MessageUnderstanding.EMPTY
    val normalized = normalize(text)
    if (normalized.isEmpty()) return MessageUnderstanding.EMPTY
    val wordCount = normalized.split(' ').size
    val signals = linkedSetOf<MessageSignal>()

    val hasEvent = eventWord.containsMatchIn(normalized)
    val hasClock = clock.containsMatchIn(normalized)
    val hasTimeWord = timeWord.containsMatchIn(normalized)

    if (explicitUrgency.containsMatchIn(normalized)) signals += MessageSignal.EXPLICIT_URGENCY
    if (exam.containsMatchIn(normalized)) signals += MessageSignal.EXAM
    if (deadline.containsMatchIn(normalized)) signals += MessageSignal.DEADLINE
    if (explicitCancellation.containsMatchIn(normalized) ||
      (hasEvent && contextualCancellation.containsMatchIn(normalized))
    ) {
      signals += MessageSignal.CANCELLATION
    }
    if (rescheduled.containsMatchIn(normalized) ||
      (changeVerb.containsMatchIn(normalized) && (hasClock || (hasTimeWord && hasEvent)))
    ) {
      signals += MessageSignal.SCHEDULE_CHANGE
    }
    if (venueWord.containsMatchIn(normalized) && venueMove.containsMatchIn(normalized)) {
      signals += MessageSignal.VENUE_CHANGE
    }
    if (callback.containsMatchIn(normalized)) signals += MessageSignal.CALLBACK_REQUEST
    if (mention.containsMatchIn(normalized)) signals += MessageSignal.DIRECT_MENTION
    if (timeReference.containsMatchIn(normalized)) signals += MessageSignal.TIME_REFERENCE
    if (question.containsMatchIn(normalized)) signals += MessageSignal.DIRECT_QUESTION

    if (noRush.containsMatchIn(normalized)) {
      signals -= MessageSignal.EXPLICIT_URGENCY
      signals += MessageSignal.NO_RUSH
    }
    if (wordCount <= 8 && greeting.containsMatchIn(normalized)) {
      signals += MessageSignal.GREETING
      // "Good morning" / "good night" name a time of day, not a time something happens.
      signals -= MessageSignal.TIME_REFERENCE
    }
    if (casual.containsMatchIn(normalized) ||
      laughEmoji.containsMatchIn(text) ||
      mediaOnly.matches(normalized) ||
      !hasLetterOrDigit.containsMatchIn(normalized)
    ) {
      signals += MessageSignal.CASUAL_CHATTER
    }
    if (social.containsMatchIn(normalized)) signals += MessageSignal.SOCIAL_ACTIVITY
    if (promotion.containsMatchIn(normalized) && !nonPromotionalOffer.containsMatchIn(normalized)) {
      signals += MessageSignal.PROMOTION
    }

    // Marketing copy imitates urgency ("hurry, ends tonight"), so a promotion keeps no positives.
    if (MessageSignal.PROMOTION in signals) signals.removeAll { it.isPositive }
    // Social activity text ("mentioned you in a story") is not a direct conversation.
    if (MessageSignal.SOCIAL_ACTIVITY in signals) {
      signals -= MessageSignal.DIRECT_MENTION
      signals -= MessageSignal.DIRECT_QUESTION
    }
    // "hi all, exam postponed" is not small talk: a strong signal outranks greeting/chatter.
    if (signals.any { it.strong }) {
      signals -= MessageSignal.GREETING
      signals -= MessageSignal.CASUAL_CHATTER
    }

    val points = signals.sumOf { it.points }.coerceIn(MAX_NEGATIVE, MAX_POSITIVE)
    val evidence = signals.sumOf { it.evidence }.coerceAtMost(1.0)
    return MessageUnderstanding(signals, points, evidence)
  }
}

package app.attune.attunenative.notification

import java.util.Locale

/** Relationship the user explicitly gave a chat or sender. Attune never guesses this. */
enum class SenderTier(val points: Int, val label: String) {
  FAMILY(18, "Tagged as family"),
  CLOSE(12, "Tagged as close friend"),
  CLASS(8, "Tagged as class"),
  WORK(8, "Tagged as work"),
  UNKNOWN(0, "Sender not tagged");

  companion object {
    fun fromWire(value: String?): SenderTier? {
      val normalized = value?.trim()?.uppercase(Locale.ROOT) ?: return null
      return values().firstOrNull { it.name == normalized }
    }
  }
}

/** Per-chat rule the user sets on the notification screen. */
enum class ChatRule(val label: String) {
  AUTO("Ranked automatically"),
  ALWAYS_PRIORITY("Always priority"),
  QUIET("Quiet: held unless it looks important");

  companion object {
    fun fromWire(value: String?): ChatRule? {
      val normalized = value?.trim()?.replace('-', '_')?.uppercase(Locale.ROOT) ?: return null
      return values().firstOrNull { it.name == normalized }
    }
  }
}

/** Kind of app the notification came from. Only used as a weak prior. */
enum class SourceAppCategory(val points: Int, val label: String?) {
  MESSAGING(0, null),
  EMAIL(0, null),
  SOCIAL(-8, "Social media app"),
  SHOPPING(-10, "Shopping or delivery app"),
  OTHER(0, null);

  companion object {
    private val messaging = listOf(
      "com.whatsapp", "com.whatsapp.w4b", "org.telegram", "org.thunderdog", "com.google.android.apps.messaging",
      "com.android.mms", "com.samsung.android.messaging", "com.microsoft.teams", "com.slack", "com.discord",
      "org.thoughtcrime.securesms", "com.google.android.apps.dynamite", "com.truecaller"
    )
    private val email = listOf("com.google.android.gm", "com.microsoft.office.outlook", "com.yahoo.mobile.client.android.mail")
    private val social = listOf(
      "com.instagram.android", "com.facebook.katana", "com.facebook.orca", "com.snapchat.android", "com.twitter.android",
      "com.linkedin.android", "com.reddit.frontpage", "com.pinterest", "com.sharechat", "in.mohalla", "com.google.android.youtube",
      "com.zhiliaoapp.musically", "app.moj", "com.eterno.shortvideos"
    )
    private val shopping = listOf(
      "com.myntra", "com.flipkart", "in.amazon", "com.amazon.mShop", "com.application.zomato", "in.swiggy", "com.meesho",
      "com.ril.ajio", "com.nykaa", "com.bigbasket", "com.grofers", "com.zeptoconsumerapp", "com.phonepe", "net.one97.paytm",
      "com.makemytrip", "com.dreamplug", "com.snapdeal", "com.tatadigital", "com.lenskart"
    )

    fun of(packageName: String?): SourceAppCategory {
      val pkg = packageName?.lowercase(Locale.ROOT) ?: return OTHER
      fun matches(list: List<String>) = list.any { pkg == it.lowercase(Locale.ROOT) || pkg.startsWith(it.lowercase(Locale.ROOT) + ".") || pkg.startsWith(it.lowercase(Locale.ROOT)) }
      return when {
        matches(messaging) -> MESSAGING
        matches(email) -> EMAIL
        matches(social) -> SOCIAL
        matches(shopping) -> SHOPPING
        else -> OTHER
      }
    }
  }
}

/** What the user's own past responses say about this chat/sender. */
data class PersonalSignal(
  val points: Int,
  /** 0..1, how much response history exists. */
  val evidence: Double,
  val reasonCode: String?,
  val label: String?
) {
  companion object {
    val NONE = PersonalSignal(0, 0.0, null, null)
  }
}

data class RankingInput(
  val understanding: MessageUnderstanding,
  val senderTier: SenderTier = SenderTier.UNKNOWN,
  val personal: PersonalSignal = PersonalSignal.NONE,
  val rule: ChatRule = ChatRule.AUTO,
  val appCategory: SourceAppCategory = SourceAppCategory.OTHER
)

/** One line of the "why" shown to the user. Labels are generic and never contain message text. */
data class ExplanationLine(val code: String, val label: String, val points: Int)

data class ScoreComponents(val sender: Int, val message: Int, val app: Int, val history: Int, val rule: Int)

data class NotificationScore(
  /** Final 0..100 priority. */
  val points: Int,
  /** Score before personal history and chat rules. */
  val basePoints: Int,
  /** Message-text contribution (may be negative). */
  val urgencyScore: Int,
  val reasonCodes: List<String>,
  /** 0..1. Below [NotificationScorer.MIN_CONFIDENCE_TO_HOLD] Attune will not hide a notification. */
  val confidence: Double,
  val components: ScoreComponents,
  val explanation: List<ExplanationLine>
) {
  val uncertain: Boolean get() = confidence < NotificationScorer.MIN_CONFIDENCE_TO_HOLD
}

/**
 * score = 50 (neutral) + sender tag + message signals + app prior + personal history, then the
 * chat rule. Confidence grows with message evidence, response history, explicit tags and rules.
 */
class NotificationScorer {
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

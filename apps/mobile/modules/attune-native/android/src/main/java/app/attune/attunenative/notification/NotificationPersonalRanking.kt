package app.attune.attunenative.notification

import java.util.Locale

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

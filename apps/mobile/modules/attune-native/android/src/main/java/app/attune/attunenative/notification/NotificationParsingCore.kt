package app.attune.attunenative.notification

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * A single message extracted from Android's MessagingStyle extras.
 *
 * The text fields in this model are deliberately short lived. They are used by the listener to
 * score and repost the notification, and are not included in NotificationRecord or event maps.
 */
data class ParsedNotificationMessage(
  val text: String,
  val senderName: String?,
  val senderIdentity: String?,
  val timestampMs: Long?,
  val isFromUser: Boolean = false
)

/** Android-independent view of notification extras used by the pure parsing rules. */
data class NotificationExtrasSnapshot(
  val title: String? = null,
  val text: String? = null,
  val bigText: String? = null,
  val conversationTitle: String? = null,
  val isGroupConversation: Boolean? = null,
  val template: String? = null,
  val messages: List<ParsedNotificationMessage> = emptyList()
)

data class ParsedNotification(
  val title: String,
  val text: String,
  val bigText: String?,
  val conversationTitle: String?,
  val isGroupConversation: Boolean?,
  val shortcutId: String?,
  val messages: List<ParsedNotificationMessage>,
  val isMessage: Boolean,
  val senderIdentity: String?,
  val senderKey: String?,
  val conversationKey: String?,
  /** Current body only: title, group name and earlier messages must not add urgency. */
  val textForScoring: String,
  val displayTitle: String,
  val displayText: String,
  /** Short-lived, chronological preceding messages; never include this in history/event maps. */
  val conversationContext: List<ParsedNotificationMessage> = emptyList()
) {
  val latestTextForScoring: String
    get() = textForScoring

  val hasDisplayContent: Boolean
    get() = title.isNotBlank() ||
      text.isNotBlank() ||
      !bigText.isNullOrBlank() ||
      !conversationTitle.isNullOrBlank() ||
      messages.isNotEmpty()

  val latestMessage: ParsedNotificationMessage?
    get() = messages.lastOrNull()

  val latestFromOthers: ParsedNotificationMessage?
    get() = messages.lastOrNull { !it.isFromUser }

  /** The newest message in the chat was written by the phone owner (they already replied). */
  val latestIsFromUser: Boolean
    get() = isMessage && messages.lastOrNull()?.isFromUser == true

  /** Display name for the chat: group name, or the sender for 1:1 chats. */
  val chatName: String?
    get() = conversationTitle?.takeIf { it.isNotBlank() }
      ?: latestFromOthers?.senderName?.takeIf { it.isNotBlank() }
      ?: title.takeIf { it.isNotBlank() }
}

object NotificationParser {
  private val legacySenderPrefix = Regex("^([^:\n]{1,40}):\\s+(.+)$", RegexOption.DOT_MATCHES_ALL)
  private const val MAX_CONTEXT_MESSAGES = 6
  private const val MAX_CONTEXT_MESSAGE_CHARS = 512
  private const val MAX_CONTEXT_CHARS = 2_048
  private const val MAX_CONTEXT_AGE_MS = 15L * 60 * 1_000
  private const val MAX_FUTURE_SKEW_MS = 5L * 60 * 1_000

  fun parseSnapshot(
    snapshot: NotificationExtrasSnapshot,
    packageName: String? = null,
    shortcutId: String? = null,
    receivedAtMs: Long? = null
  ): ParsedNotification {
    val title = snapshot.title.orEmpty()
    val text = snapshot.text.orEmpty()
    val bigText = snapshot.bigText
    val conversationTitle = snapshot.conversationTitle
    val isGroupConversation = snapshot.isGroupConversation
    val messages = orderedMessages(snapshot.messages, receivedAtMs)
    val template = snapshot.template.orEmpty()
    val isMessage = messages.isNotEmpty() ||
      template.contains("MessagingStyle", ignoreCase = true) ||
      messages.any { it.senderIdentity != null }
    val latestMessage = messages.lastOrNull()
    // A missing sender on the new message must not inherit a different author's local tier.
    val senderIdentity = latestMessage?.senderIdentity?.takeIf { it.isNotBlank() }
    val senderKey = senderIdentity?.let { identityKey("sender", packageName, it) }
    val conversationMaterial = shortcutId?.takeIf { it.isNotBlank() }
      ?: conversationTitle?.takeIf { it.isNotBlank() }
      ?: if (isMessage && isGroupConversation == true && title.isNotBlank()) "group:$title" else null
    val conversationKey = conversationMaterial?.let { identityKey("conversation", packageName, it) }
    // EXTRA_TEXT is preferable to an expanded summary which can include the entire thread.
    // An attachment/empty newest message deliberately stays empty instead of reviving old text.
    val textForScoring = when {
      latestMessage?.isFromUser == true -> ""
      latestMessage != null -> latestMessage.text
      !isMessage && SourceAppCategory.of(packageName) == SourceAppCategory.EMAIL ->
        emailTextForScoring(text, bigText)
      else -> {
        val body = text.takeIf { it.isNotBlank() } ?: bigText.orEmpty()
        if (isGroupConversation == true) legacySenderPrefix.matchEntire(body)?.groupValues?.get(2) ?: body else body
      }
    }
    val conversationContext = precedingContext(messages, receivedAtMs)
    val displayTitle = conversationTitle?.takeIf { it.isNotBlank() }
      ?: title.takeIf { it.isNotBlank() }
      ?: latestMessage?.senderName?.takeIf { it.isNotBlank() }
      ?: packageName.orEmpty()
    val displayText = latestMessage?.text
      ?: bigText?.takeIf { it.isNotBlank() }
      ?: text

    return ParsedNotification(
      title = title,
      text = text,
      bigText = bigText,
      conversationTitle = conversationTitle,
      isGroupConversation = isGroupConversation,
      shortcutId = shortcutId,
      messages = messages,
      isMessage = isMessage,
      senderIdentity = senderIdentity,
      senderKey = senderKey,
      conversationKey = conversationKey,
      textForScoring = textForScoring,
      displayTitle = displayTitle,
      displayText = displayText,
      conversationContext = conversationContext
    )
  }

  private fun orderedMessages(
    source: List<ParsedNotificationMessage>,
    receivedAtMs: Long?
  ): List<ParsedNotificationMessage> {
    val reference = receivedAtMs?.takeIf { it > 0L }
    val normalized = source.map { message ->
      val time = message.timestampMs?.takeIf { value ->
        value > 0L && (reference == null || value <= reference || value - reference <= MAX_FUTURE_SKEW_MS)
      }
      message.copy(
        timestampMs = time,
        senderName = message.senderName?.takeIf { it.isNotBlank() },
        senderIdentity = message.senderIdentity?.takeIf { it.isNotBlank() }
      )
    }.withIndex().toList()
    // Timestamp ties retain the source order. Undated entries never invent chronological recency.
    val dated = normalized.filter { it.value.timestampMs != null }
      .sortedWith(compareBy<IndexedValue<ParsedNotificationMessage>> { it.value.timestampMs }.thenBy { it.index })
    // MessagingStyle source order is the only available ordering for an undated final entry.
    // Keeping it current is safer than scoring an old dated urgent message in its place.
    val newest = normalized.lastOrNull()?.takeIf { it.value.timestampMs == null }
      ?: dated.lastOrNull()
      ?: return emptyList()
    val unknown = normalized.filter { it.value.timestampMs == null && it.index != newest.index }
    return (unknown + dated.filter { it.index != newest.index } + newest).map { it.value }
  }

  private fun precedingContext(
    messages: List<ParsedNotificationMessage>,
    receivedAtMs: Long?
  ): List<ParsedNotificationMessage> {
    val latestAt = messages.lastOrNull()?.timestampMs ?: return emptyList()
    val reference = receivedAtMs?.takeIf { it > 0L } ?: latestAt
    val candidates = messages.dropLast(1).filter { message ->
      val at = message.timestampMs
      at != null && at <= latestAt && latestAt - at <= MAX_CONTEXT_AGE_MS &&
        (at >= reference || reference - at <= MAX_CONTEXT_AGE_MS) && message.text.isNotBlank()
    }.takeLast(MAX_CONTEXT_MESSAGES)
    var remaining = MAX_CONTEXT_CHARS
    // Allocate the budget newest-first so the nearest reply context survives long older messages.
    return candidates.asReversed().mapNotNull { message ->
      if (remaining == 0) return@mapNotNull null
      val boundedText = message.text.take(minOf(MAX_CONTEXT_MESSAGE_CHARS, remaining))
      remaining -= boundedText.length
      message.copy(text = boundedText)
    }.asReversed()
  }

  private fun identityKey(kind: String, packageName: String?, value: String): String {
    return stableNotificationId("$kind|${packageName.orEmpty()}|$value")
  }

  /**
   * Single-email notifications (e.g. Gmail) place the subject in EXTRA_TEXT and the subject + body
   * snippet in EXTRA_BIG_TEXT. Combine them without duplicating the subject prefix.
   */
  private fun emailTextForScoring(subject: String, bigText: String?): String {
    val cleanSubject = subject.trim()
    val cleanBig = bigText?.trim().orEmpty()
    if (cleanBig.isBlank()) return cleanSubject
    if (cleanSubject.isBlank()) return cleanBig
    if (cleanBig.equals(cleanSubject, ignoreCase = true)) return cleanSubject
    if (cleanBig.startsWith(cleanSubject, ignoreCase = true)) {
      val remainder = cleanBig.drop(cleanSubject.length).trimStart { it.isWhitespace() || it == ':' || it == '-' }
      return if (remainder.isBlank() || remainder.equals(cleanSubject, ignoreCase = true)) cleanSubject else cleanBig
    }
    return "$cleanSubject\n$cleanBig"
  }

}

/** Picks which messages of a (possibly repeated) chat notification are new and must be ranked. */
object MessageSelection {
  const val MAX_NEW_MESSAGES = 5

  /**
   * Messaging apps re-post one notification per chat containing every unread message. Only the
   * messages newer than the last one Attune already ranked for that notification are new. When
   * timestamps are missing, only the newest message from someone else is used.
   */
  fun newMessagesFromOthers(
    messages: List<ParsedNotificationMessage>,
    lastRankedMessageAtMs: Long?
  ): List<ParsedNotificationMessage> {
    val fromOthers = messages.filter { !it.isFromUser && it.text.isNotBlank() }
    if (fromOthers.isEmpty()) return emptyList()
    if (lastRankedMessageAtMs != null) {
      val fresh = fromOthers.filter { (it.timestampMs ?: Long.MIN_VALUE) > lastRankedMessageAtMs }
      if (fresh.isNotEmpty()) return fresh.takeLast(MAX_NEW_MESSAGES)
    }
    return listOf(fromOthers.last())
  }
}

/** Stable identity of what a notification currently says, used to drop identical re-posts. */
object ContentSignature {
  fun of(
    packageName: String,
    notificationKey: String,
    latestMessage: ParsedNotificationMessage?,
    displayText: String
  ): String {
    val material = if (latestMessage != null) {
      listOf(
        packageName,
        notificationKey,
        latestMessage.timestampMs?.toString().orEmpty(),
        latestMessage.senderIdentity.orEmpty(),
        latestMessage.isFromUser.toString(),
        latestMessage.text
      )
    } else {
      listOf(packageName, notificationKey, displayText)
    }
    return stableNotificationId(material.joinToString("\u001f"))
  }
}

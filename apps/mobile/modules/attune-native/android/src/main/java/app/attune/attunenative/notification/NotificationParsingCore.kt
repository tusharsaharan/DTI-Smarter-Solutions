package app.attune.attunenative.notification

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * A single message extracted from Android's MessagingStyle extras.
 *
 * The text is short lived: it is scored, shown, and (only for held/priority messages) written to
 * the encrypted inbox. It never goes into NotificationRecord, logs or analytics.
 */
data class ParsedNotificationMessage(
  val text: String,
  val senderName: String?,
  val senderIdentity: String?,
  val timestampMs: Long?,
  /** MessagingStyle marks the phone owner's own messages with a null sender. */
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
  /** Only the newest message from someone else (or the body of a non-chat notification). */
  val textForScoring: String,
  val displayTitle: String,
  val displayText: String
) {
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
  /** "Rohit: haha" in a group notification without MessagingStyle. */
  private val legacySenderPrefix = Regex("^([^:\\n]{1,40}):\\s+(.+)$", RegexOption.DOT_MATCHES_ALL)

  fun parseSnapshot(
    snapshot: NotificationExtrasSnapshot,
    packageName: String? = null,
    shortcutId: String? = null
  ): ParsedNotification {
    val title = snapshot.title.orEmpty()
    val text = snapshot.text.orEmpty()
    val bigText = snapshot.bigText
    val conversationTitle = snapshot.conversationTitle
    val isGroupConversation = snapshot.isGroupConversation
    val messages = snapshot.messages
    val template = snapshot.template.orEmpty()
    val isMessage = messages.isNotEmpty() || template.contains("MessagingStyle", ignoreCase = true)
    val latestFromOthers = messages.lastOrNull { !it.isFromUser }
    val senderIdentity = latestFromOthers?.senderIdentity
    val senderKey = senderIdentity?.let { identityKey("sender", packageName, it) }
    val conversationMaterial = shortcutId
      ?: conversationTitle
      ?: if (isMessage && isGroupConversation == true) "group:${title.ifBlank { "unknown" }}" else null
      ?: if (isMessage) senderIdentity?.let { "direct:$it" } else null
    val conversationKey = conversationMaterial?.let { identityKey("conversation", packageName, it) }

    // Ranking follows the newest message from someone else. Older messages and the group/chat
    // name are display context only: "Exam Prep Group" must not make every meme urgent.
    val textForScoring = when {
      latestFromOthers != null -> latestFromOthers.text
      isMessage -> ""
      else -> {
        val body = bigText?.takeIf { it.isNotBlank() } ?: text
        val cleanBody = if (isGroupConversation == true) stripLegacySender(body) else body
        listOf(title, cleanBody).filter { it.isNotBlank() && it != conversationTitle }.distinct().joinToString(" ")
      }
    }
    val displayTitle = conversationTitle?.takeIf { it.isNotBlank() }
      ?: title.takeIf { it.isNotBlank() }
      ?: latestFromOthers?.senderName?.takeIf { it.isNotBlank() }
      ?: packageName.orEmpty()
    val displayText = messages.lastOrNull()?.text?.takeIf { it.isNotBlank() }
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
      displayText = displayText
    )
  }

  private fun stripLegacySender(body: String): String =
    legacySenderPrefix.matchEntire(body)?.groupValues?.getOrNull(2) ?: body

  internal fun identityKey(kind: String, packageName: String?, value: String): String =
    stableNotificationId("$kind|${packageName.orEmpty()}|$value")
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

internal fun stableNotificationId(notificationKey: String): String {
  val digest = MessageDigest.getInstance("SHA-256").digest(notificationKey.toByteArray(StandardCharsets.UTF_8))
  return digest.joinToString("") { byte -> "%02x".format(byte) }
}

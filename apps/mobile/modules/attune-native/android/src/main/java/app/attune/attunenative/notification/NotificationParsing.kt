package app.attune.attunenative.notification

import android.app.Notification
import android.app.Person
import android.os.Build
import android.os.Bundle

/** Thin Android bridge: reads Notification extras into [NotificationExtrasSnapshot]. */
object AndroidNotificationParser {
  private const val KEY_MESSAGE_TEXT = "text"
  private const val KEY_MESSAGE_TIMESTAMP = "time"
  private const val KEY_MESSAGE_SENDER = "sender"
  private const val KEY_MESSAGE_SENDER_PERSON = "sender_person"
  private const val KEY_IS_GROUP_CONVERSATION = "android.isGroupConversation"
  private const val KEY_MESSAGING_USER = "android.messagingStyleUser"
  private const val KEY_SELF_DISPLAY_NAME = "android.selfDisplayName"

  fun parse(notification: Notification, packageName: String? = null, receivedAtMs: Long = System.currentTimeMillis()): ParsedNotification {
    val extras = notification.extras ?: Bundle()
    val shortcutId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) notification.shortcutId else null
    return parseExtras(extras, packageName, shortcutId, receivedAtMs)
  }

  fun parseExtras(extras: Bundle, packageName: String? = null, shortcutId: String? = null, receivedAtMs: Long = System.currentTimeMillis()): ParsedNotification =
    NotificationParser.parseSnapshot(
      snapshot = NotificationExtrasSnapshot(
        title = extras.charSequenceOrNull(Notification.EXTRA_TITLE),
        text = extras.charSequenceOrNull(Notification.EXTRA_TEXT),
        bigText = extras.charSequenceOrNull(Notification.EXTRA_BIG_TEXT),
        conversationTitle = extras.charSequenceOrNull(Notification.EXTRA_CONVERSATION_TITLE),
        isGroupConversation = extras.booleanOrNull(KEY_IS_GROUP_CONVERSATION),
        template = extras.stringOrNull(Notification.EXTRA_TEMPLATE),
        messages = readMessages(extras)
      ),
      packageName = packageName,
      shortcutId = shortcutId,
      receivedAtMs = receivedAtMs
    )

  private fun readMessages(extras: Bundle): List<ParsedNotificationMessage> {
    @Suppress("DEPRECATION")
    val rawMessages = runCatching { extras.getParcelableArray(Notification.EXTRA_MESSAGES) }.getOrNull()
      ?: return emptyList()
    val selfPerson = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      @Suppress("DEPRECATION")
      runCatching { extras.getParcelable(KEY_MESSAGING_USER) as? Person }.getOrNull()
    } else {
      null
    }
    val selfName = selfPerson?.name?.toString()?.takeIf { it.isNotBlank() }
      ?: extras.charSequenceOrNull(KEY_SELF_DISPLAY_NAME)

    return rawMessages.mapNotNull { rawMessage ->
      val bundle = rawMessage as? Bundle ?: return@mapNotNull null
      val messageText = bundle.charSequenceOrNull(KEY_MESSAGE_TEXT).orEmpty()
      val person = readPerson(bundle)
      val legacySender = bundle.charSequenceOrNull(KEY_MESSAGE_SENDER)
      val senderName = person?.name?.toString()?.takeIf { it.isNotBlank() } ?: legacySender
      val senderIdentity = person?.uri?.takeIf { it.isNotBlank() }
        ?: person?.key?.takeIf { it.isNotBlank() }
        ?: senderName
      val isFromUser = (selfName != null && person == null && legacySender.isNullOrBlank() &&
        !bundle.containsKey(KEY_MESSAGE_SENDER_PERSON) && !bundle.containsKey(KEY_MESSAGE_SENDER)) ||
        (selfPerson != null && person != null && !selfPerson.key.isNullOrBlank() && selfPerson.key == person.key) ||
        (person == null && selfName != null && legacySender == selfName)
      val timestamp = runCatching {
        if (bundle.containsKey(KEY_MESSAGE_TIMESTAMP)) bundle.getLong(KEY_MESSAGE_TIMESTAMP) else null
      }.getOrNull()
      ParsedNotificationMessage(
        text = messageText,
        senderName = if (isFromUser) selfName ?: senderName else senderName,
        senderIdentity = if (isFromUser) null else senderIdentity,
        timestampMs = timestamp,
        isFromUser = isFromUser
      )
    }
  }

  @Suppress("DEPRECATION")
  private fun readPerson(bundle: Bundle): Person? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    return runCatching { bundle.getParcelable(KEY_MESSAGE_SENDER_PERSON) as? Person }.getOrNull()
      ?: runCatching { bundle.getParcelable(KEY_MESSAGE_SENDER) as? Person }.getOrNull()
  }

  private fun Bundle.charSequenceOrNull(key: String): String? = runCatching { getCharSequence(key)?.toString() }.getOrNull()

  private fun Bundle.stringOrNull(key: String): String? = runCatching { getString(key) }.getOrNull()

  private fun Bundle.booleanOrNull(key: String): Boolean? = runCatching {
    if (containsKey(key)) getBoolean(key) else null
  }.getOrNull()
}

fun NotificationParser.parse(notification: Notification, packageName: String? = null, receivedAtMs: Long = System.currentTimeMillis()) =
  AndroidNotificationParser.parse(notification, packageName, receivedAtMs)

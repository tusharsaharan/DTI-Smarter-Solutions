package app.attune.attunenative.notification

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken

/** Where an inbox message was routed. */
enum class InboxVerdict { PRIORITY, HELD }

/** What happened to it since. Only ACTIVE entries are shown as waiting for the user. */
enum class InboxState { ACTIVE, OPENED, REPLIED, DISMISSED, READ_ELSEWHERE }

/**
 * One message from a ranked Android notification. Routed alerts may be the user's only copy.
 * The store encrypts both routed messages and previews whose source alert is still visible.
 */
data class InboxEntry(
  val id: String,
  /** Stable id of the source notification (sha256 of its Android key). */
  val notificationId: String,
  val packageName: String,
  val appLabel: String?,
  val postedAtMs: Long,
  val messageAtMs: Long?,
  val chatName: String?,
  val sender: String?,
  val isGroup: Boolean,
  val text: String,
  val verdict: InboxVerdict,
  val state: InboxState,
  val score: Int,
  val confidence: Double,
  val reasonCodes: List<String>,
  val explanation: List<ExplanationLine>,
  val components: ScoreComponents?,
  val senderKey: String?,
  val conversationKey: String?,
  val signature: String,
  val updatedAtMs: Long,
  val sourceRetained: Boolean = false
) {
  val isActive: Boolean get() = state == InboxState.ACTIVE

  fun toMap(): Map<String, Any?> = mapOf(
    "id" to id,
    "notificationId" to notificationId,
    "packageName" to packageName,
    "appLabel" to appLabel,
    "postedAtMs" to postedAtMs,
    "messageAtMs" to messageAtMs,
    "chatName" to chatName,
    "sender" to sender,
    "isGroup" to isGroup,
    "text" to text,
    "verdict" to verdict.name,
    "state" to state.name,
    "score" to score,
    "confidence" to confidence,
    "uncertain" to (confidence < NotificationScorer.MIN_CONFIDENCE_TO_HOLD),
    "reasonCodes" to reasonCodes,
    "explanation" to explanation.map { mapOf("code" to it.code, "label" to it.label, "points" to it.points) },
    "components" to components?.let {
      mapOf("sender" to it.sender, "message" to it.message, "app" to it.app, "history" to it.history, "rule" to it.rule)
    },
    "senderKey" to senderKey,
    "conversationKey" to conversationKey,
    "updatedAtMs" to updatedAtMs
  )

  companion object {
    fun idFor(notificationId: String, signature: String): String = stableNotificationId("inbox|$notificationId|$signature")
  }
}

class NotificationInboxStore(
  private val storage: EncryptedJsonFile,
  private val nowMs: () -> Long = { System.currentTimeMillis() },
  private val maxEntries: Int = 500,
  private val retentionMs: Long = 7L * 24 * 60 * 60 * 1000
) {
  private val gson = Gson()
  private val listType = object : TypeToken<List<InboxEntry>>() {}.type
  private val lock = storage.lock

  fun upsert(entry: InboxEntry): Boolean = synchronized(lock) {
    val bounded = entry.copy(
      text = entry.text.take(MAX_TEXT),
      chatName = entry.chatName?.take(MAX_NAME),
      sender = entry.sender?.take(MAX_NAME),
      appLabel = entry.appLabel?.take(MAX_NAME),
      reasonCodes = entry.reasonCodes.map { it.take(96) }.distinct().take(32),
      explanation = entry.explanation.take(24)
    )
    val previous = readAll() ?: return@synchronized false
    val current = previous.toMutableList()
    val index = current.indexOfFirst { it.id == bounded.id }
    if (index >= 0) current[index] = bounded else current.add(0, bounded)
    val retained = current.prune()
    val retainedIds = retained.mapTo(hashSetOf()) { it.id }
    // An unexpired active entry may be the only copy of its notification.
    bounded.id in retainedIds && previous.none { it.isActive && it.id !in retainedIds } && writeAll(retained)
  }

  /** Import as one write so a partial upgrade cannot resurrect a message already deleted. */
  fun importLegacy(entries: List<InboxEntry>): Boolean = synchronized(lock) {
    val current = readAll() ?: return@synchronized false
    val combined = (current + entries).distinctBy { it.id }
    val retained = combined.prune()
    val retainedIds = retained.mapTo(hashSetOf()) { it.id }
    val freshLegacy = entries.filter { it.postedAtMs >= nowMs() - retentionMs }
    if (freshLegacy.any { it.id !in retainedIds } || current.any { it.isActive && it.id !in retainedIds }) {
      return@synchronized false
    }
    writeAll(retained)
  }

  fun all(limit: Int = maxEntries): List<InboxEntry> = synchronized(lock) { readAll().orEmpty().take(limit.coerceIn(0, maxEntries)) }

  fun find(id: String): InboxEntry? = synchronized(lock) { readAll().orEmpty().firstOrNull { it.id == id } }

  fun forNotification(notificationId: String): List<InboxEntry> =
    synchronized(lock) { readAll().orEmpty().filter { it.notificationId == notificationId } }

  /** Newest active priority entry of a source notification: what Attune's alert is showing. */
  fun activePriorityFor(notificationId: String): InboxEntry? = synchronized(lock) {
    readAll().orEmpty().filter { it.notificationId == notificationId && it.isActive && it.verdict == InboxVerdict.PRIORITY }
      .maxByOrNull { it.postedAtMs }
  }

  fun activeHeld(): List<InboxEntry> = synchronized(lock) {
    readAll().orEmpty().filter { it.isActive && it.verdict == InboxVerdict.HELD }
  }

  fun activeForConversation(conversationKey: String): List<InboxEntry> = synchronized(lock) {
    readAll().orEmpty().filter { it.isActive && it.conversationKey == conversationKey }
  }

  fun setState(id: String, state: InboxState): InboxEntry? = update(id) { it.copy(state = state, updatedAtMs = nowMs()) }

  fun reconcileRetainedSources(sampledAt: Long, sourceActive: (String) -> Boolean): Boolean = synchronized(lock) {
    val current = readAll() ?: return@synchronized false
    val now = nowMs()
    val next = current.map { entry ->
      if (entry.sourceRetained && entry.isActive && entry.postedAtMs <= sampledAt && !sourceActive(entry.notificationId)) {
        entry.copy(state = InboxState.READ_ELSEWHERE, updatedAtMs = now)
      } else entry
    }
    next != current && writeAll(next)
  }

  fun setStateForNotification(notificationId: String, from: Set<InboxState>, to: InboxState): List<InboxEntry> =
    synchronized(lock) {
      val now = nowMs()
      val changed = mutableListOf<InboxEntry>()
      val next = (readAll() ?: return@synchronized emptyList()).map { entry ->
        if (entry.notificationId == notificationId && entry.state in from) {
          entry.copy(state = to, updatedAtMs = now).also(changed::add)
        } else {
          entry
        }
      }
      if (changed.isNotEmpty() && !writeAll(next)) emptyList() else changed
    }

  fun update(id: String, transform: (InboxEntry) -> InboxEntry): InboxEntry? = synchronized(lock) {
    val current = readAll()?.toMutableList() ?: return@synchronized null
    val index = current.indexOfFirst { it.id == id }
    if (index < 0) return@synchronized null
    val updated = transform(current[index])
    current[index] = updated
    if (writeAll(current)) updated else null
  }

  fun remove(id: String): Boolean = synchronized(lock) {
    val current = readAll() ?: return@synchronized false
    val next = current.filterNot { it.id == id }
    if (next.size == current.size) return@synchronized false
    writeAll(next)
  }

  fun clear(): Boolean = synchronized(lock) { storage.delete() }

  // Empty means no stored messages. Null means the file could not safely be updated.
  private fun readAll(): List<InboxEntry>? = runCatching {
    val raw = storage.read() ?: return@runCatching emptyList<InboxEntry>()
    val root = JsonParser.parseString(raw).asJsonObject
    require(root.get("version")?.asInt == 1)
    val entries: List<InboxEntry?> = gson.fromJson(root.getAsJsonArray("entries"), listType)
    entries.mapNotNull { it?.sanitized() }.prune()
  }.getOrNull()

  private fun writeAll(entries: List<InboxEntry>): Boolean {
    if (entries.isEmpty()) return storage.delete()
    return storage.write(gson.toJson(mapOf("version" to 1, "entries" to entries)))
  }

  private fun List<InboxEntry>.prune(): List<InboxEntry> {
    val cutoff = nowMs() - retentionMs
    return filter { it.postedAtMs >= cutoff }
      .sortedWith(compareByDescending<InboxEntry> { it.isActive }.thenByDescending { it.postedAtMs })
      .take(maxEntries)
      .sortedByDescending { it.postedAtMs }
  }

  /** Gson bypasses Kotlin constructors, so fields missing from older files arrive as null. */
  @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
  private fun InboxEntry.sanitized(): InboxEntry? {
    if (id == null || notificationId == null || packageName == null || text == null || signature == null) return null
    return copy(
      verdict = verdict ?: InboxVerdict.HELD,
      state = state ?: InboxState.ACTIVE,
      reasonCodes = (reasonCodes ?: emptyList()).filterNotNull(),
      explanation = (explanation ?: emptyList()).filterNotNull().filter { it.code != null && it.label != null }
    )
  }

  private companion object {
    const val MAX_TEXT = 4_096
    const val MAX_NAME = 256
  }
}

/** Decides which held/priority entries were read in the source app (on this phone or elsewhere). */
object StaleDetector {
  /**
   * Messaging apps keep every unread message of a chat in its notification. When a new
   * notification for the chat no longer contains an older message Attune is still holding, and
   * the remaining unread messages are all newer, the user read that older message somewhere else.
   * Only applied when the list is short, because apps cap how many messages they include.
   */
  fun readElsewhere(
    activeEntries: List<InboxEntry>,
    currentMessages: List<ParsedNotificationMessage>
  ): List<InboxEntry> {
    val unread = currentMessages.filter { !it.isFromUser && it.timestampMs != null }
    if (unread.isEmpty() || unread.size >= MAX_RELIABLE_MESSAGES) return emptyList()
    val unreadTimes = unread.mapNotNull { it.timestampMs }.toSet()
    val oldestUnread = unreadTimes.minOrNull() ?: return emptyList()
    return activeEntries.filter { entry ->
      val at = entry.messageAtMs ?: return@filter false
      at < oldestUnread && at !in unreadTimes
    }
  }

  const val MAX_RELIABLE_MESSAGES = 5
}

/** Re-alert and duplicate rules for repeated, bursty notification updates. */
object DeliveryPolicy {
  /** A chat alerts at most once per minute; later priority updates arrive silently. */
  const val ALERT_COOLDOWN_MS = 60_000L

  data class Decision(val isDuplicate: Boolean, val alert: Boolean)

  fun decide(previousSignature: String?, signature: String, nowMs: Long, lastAlertAtMs: Long?): Decision {
    val duplicate = previousSignature != null && previousSignature == signature
    val coolingDown = lastAlertAtMs != null && nowMs - lastAlertAtMs in 0 until ALERT_COOLDOWN_MS
    return Decision(isDuplicate = duplicate, alert = !duplicate && !coolingDown)
  }
}

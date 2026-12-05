package app.attune.attunenative.notification

import app.attune.attunenative.history.HistoryRetention
import app.attune.attunenative.history.NativeHistoryStore
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Long-term, derived-only record of the latest state of one source notification (one per chat
 * for messaging apps). It holds scores, hashed keys and generic reason labels - never message
 * text. [sender], [conversation] and [text] are filled only for the live event and are never
 * persisted by NativeHistoryStore.
 */
data class NotificationRecord(
  val id: String,
  val packageName: String,
  val postedAtMs: Long,
  val senderTier: SenderTier,
  val urgencyScore: Int,
  val baseScore: Int,
  val score: Int,
  val reasonCodes: List<String>,
  val feedback: NotificationFeedback = NotificationFeedback.NONE,
  val senderKey: String? = null,
  val conversationKey: String? = null,
  val isMessage: Boolean = false,
  val adaptation: NotificationAdaptationAction = NotificationAdaptationAction.KEEP_ORIGINAL,
  val adaptationReason: String = "not_evaluated",
  val hasOpenOriginalFallback: Boolean = false,
  val confidence: Double = 1.0,
  /** Hash of what the notification said last time, to drop identical re-posts. */
  val signature: String? = null,
  /** Timestamp of the newest message already ranked, so only newer messages are ranked next. */
  val lastMessageAtMs: Long? = null,
  /** Inbox entry created by the latest update, if Attune took it out of the shade. */
  val latestEntryId: String? = null,
  val appLabel: String? = null,
  /** The source app withdrew its notification (read, or answered elsewhere). */
  val sourceRemoved: Boolean = false,
  val explanation: List<ExplanationLine> = emptyList(),
  val sender: String? = null,
  val conversation: String? = null,
  val text: String? = null,
  val semanticIntent: String = "UNCERTAIN",
  val semanticSource: String = "legacy_rules",
  val semanticConfidence: Float = 0f,
  val feedbackAtMs: Long? = null
) {
  fun withFeedback(next: NotificationFeedback, atMs: Long = System.currentTimeMillis()): NotificationRecord {
    val nextSenderTier = next.senderTierOverride() ?: senderTier
    val semanticFloor = if (semanticConfidence >= .6f && adaptationReason != "meaning_uncertain_preserve_original") when (semanticIntent) {
      "SAFETY_CRITICAL" -> 90
      "TIME_SENSITIVE" -> 65
      "ACTION_REQUIRED" -> if ("current_action_with_time_constraint" in reasonCodes) 65 else 42
      else -> 0
    } else 0
    val nextBaseScore = maxOf(semanticFloor, (nextSenderTier.baseScore + urgencyScore).coerceIn(0, 100))
    val nextReasons = buildList {
      add("sender_${nextSenderTier.name.lowercase(Locale.ROOT)}")
      addAll(reasonCodes.filterNot { it.startsWith("sender_") })
      when (next) {
        NotificationFeedback.NONE -> Unit
        NotificationFeedback.OPENED -> add("previously_opened")
        NotificationFeedback.REPLIED -> add("previously_replied")
        NotificationFeedback.DISMISSED -> add("previously_dismissed")
        NotificationFeedback.MARKED_IMPORTANT -> add("marked_important")
        NotificationFeedback.MARKED_NOT_IMPORTANT -> add("marked_not_important")
        NotificationFeedback.FAMILY,
        NotificationFeedback.CLOSE,
        NotificationFeedback.CLASS,
        NotificationFeedback.WORK -> add("sender_tag_${next.name.lowercase(Locale.ROOT)}")
      }
    }.distinct()
    return copy(
      senderTier = nextSenderTier,
      baseScore = nextBaseScore,
      score = maxOf(
        semanticFloor,
        (nextBaseScore + next.adjustment).coerceIn(0, 100)
      ),
      reasonCodes = nextReasons,
      feedback = next,
      feedbackAtMs = atMs
    )
  }

  fun toMap(): Map<String, Any?> = mapOf(
    "id" to id,
    "packageName" to packageName,
    "appLabel" to appLabel,
    "postedAtMs" to postedAtMs,
    "senderTier" to senderTier.name,
    "urgencyScore" to urgencyScore,
    "baseScore" to baseScore,
    "score" to score,
    "confidence" to confidence,
    // A normal-message verdict is a decision (left in place on purpose); confidence stays visible.
    "uncertain" to (adaptationReason in setOf("meaning_uncertain_preserve_original", "uncertain_left_in_place")),
    "reasonCodes" to reasonCodes,
    "explanation" to explanation.map { mapOf("code" to it.code, "label" to it.label, "points" to it.points) },
    "feedback" to feedback.name,
    "senderKey" to senderKey,
    "conversationKey" to conversationKey,
    "isMessage" to isMessage,
    "adaptation" to adaptation.name,
    "adaptationReason" to adaptationReason,
    "hasOpenOriginalFallback" to hasOpenOriginalFallback,
    "latestEntryId" to latestEntryId,
    "sourceRemoved" to sourceRemoved,
    "sender" to sender,
    "conversation" to conversation,
    "text" to text,
    "semanticIntent" to semanticIntent,
    "semanticSource" to semanticSource,
    "semanticConfidence" to semanticConfidence,
    "feedbackAtMs" to feedbackAtMs
  )
}

interface NotificationRecordStore {
  fun upsert(record: NotificationRecord)
  fun append(record: NotificationRecord) = upsert(record)
  fun all(limit: Int = 100): List<NotificationRecord>
  fun find(id: String): NotificationRecord? = all(500).firstOrNull { it.id == id }
  fun updateFeedback(id: String, feedback: NotificationFeedback): NotificationRecord?
  fun delete(id: String): Boolean = false
  fun clear()
}

/** Codec for the long-term derived notification record. Display metadata is intentionally absent. */
object NotificationRecordCodec {
  fun encode(record: NotificationRecord): JSONObject = JSONObject().apply {
    put("id", record.id)
    put("packageName", record.packageName)
    put("postedAtMs", record.postedAtMs)
    put("senderTier", record.senderTier.name)
    put("urgencyScore", record.urgencyScore)
    put("baseScore", record.baseScore)
    put("score", record.score)
    put("feedback", record.feedback.name)
    put("senderKey", record.senderKey)
    put("conversationKey", record.conversationKey)
    put("isMessage", record.isMessage)
    put("adaptation", record.adaptation.name)
    put("adaptationReason", record.adaptationReason)
    put("hasOpenOriginalFallback", record.hasOpenOriginalFallback)
    put("semanticIntent", record.semanticIntent)
    put("semanticSource", record.semanticSource)
    put("semanticConfidence", record.semanticConfidence)
    put("feedbackAtMs", record.feedbackAtMs)
    put("reasonCodes", JSONArray().apply { record.reasonCodes.forEach { put(it) } })
  }

  fun decode(item: JSONObject): NotificationRecord? = runCatching {
    NotificationRecord(
      id = item.getString("id"),
      packageName = item.getString("packageName"),
      postedAtMs = item.getLong("postedAtMs"),
      senderTier = SenderTier.valueOf(item.optString("senderTier", SenderTier.UNKNOWN.name)),
      urgencyScore = item.optInt("urgencyScore", 0),
      baseScore = item.optInt("baseScore", SenderTier.UNKNOWN.baseScore),
      score = item.optInt("score", 0),
      reasonCodes = item.optJSONArray("reasonCodes")?.toStringList() ?: emptyList(),
      feedback = NotificationFeedback.fromWire(item.optString("feedback", "NONE"))
        ?: NotificationFeedback.NONE,
      senderKey = item.optString("senderKey", "").takeIf { it.isNotBlank() },
      conversationKey = item.optString("conversationKey", "").takeIf { it.isNotBlank() },
      isMessage = item.optBoolean("isMessage", false),
      adaptation = runCatching {
        NotificationAdaptationAction.valueOf(item.optString("adaptation", "KEEP_ORIGINAL"))
      }.getOrDefault(NotificationAdaptationAction.KEEP_ORIGINAL),
      adaptationReason = item.optString("adaptationReason", "not_evaluated"),
      hasOpenOriginalFallback = item.optBoolean("hasOpenOriginalFallback", false),
      semanticIntent = item.optString("semanticIntent", "UNCERTAIN"),
      semanticSource = item.optString("semanticSource", "legacy_rules"),
      semanticConfidence = item.optDouble("semanticConfidence", 0.0).toFloat().let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f },
      feedbackAtMs = item.optLong("feedbackAtMs", 0L).takeIf { it > 0L }
      // sender, conversation, and text are deliberately not read from disk. Older files are
      // migrated to the derived-only shape on the next write.
    )
  }.getOrNull()

  private fun JSONArray.toStringList(): List<String> = buildList {
    for (index in 0 until length()) {
      optString(index, "").takeIf { it.isNotBlank() }?.let(::add)
    }
  }
}

class InMemoryNotificationRecordStore : NotificationRecordStore {
  private val records = ArrayDeque<NotificationRecord>()

  @Synchronized
  override fun upsert(record: NotificationRecord) {
    val index = records.indexOfFirst { it.id == record.id }
    if (index >= 0) {
      records[index] = record
    } else {
      records.addFirst(record)
    }
    while (records.size > 500) records.removeLast()
  }

  @Synchronized
  override fun all(limit: Int): List<NotificationRecord> = records.take(limit.coerceIn(0, 500))

  @Synchronized
  override fun updateFeedback(id: String, feedback: NotificationFeedback): NotificationRecord? {
    val index = records.indexOfFirst { it.id == id }
    if (index < 0) return null
    val updated = records[index].withFeedback(feedback)
    records[index] = updated
    return updated
  }

  @Synchronized
  override fun delete(id: String): Boolean = records.removeAll { it.id == id }

  @Synchronized
  override fun clear() {
    records.clear()
  }
}

/** Existing notification-store contract backed by the shared durable history envelope. */
class FileNotificationRecordStore(
  file: File,
  retention: HistoryRetention = HistoryRetention(),
  nowMs: () -> Long = { System.currentTimeMillis() }
) : NotificationRecordStore {
  private val store = NativeHistoryStore(file, retention, nowMs)

  override fun upsert(record: NotificationRecord) {
    store.upsertNotification(record)
  }

  override fun all(limit: Int): List<NotificationRecord> = store.notificationRecords(limit)

  override fun updateFeedback(id: String, feedback: NotificationFeedback): NotificationRecord? =
    store.updateNotificationFeedback(id, feedback)

  override fun delete(id: String): Boolean = store.deleteNotification(id)

  override fun clear() {
    store.clearNotifications()
  }
}

internal fun stableNotificationId(notificationKey: String): String {
  val digest = MessageDigest.getInstance("SHA-256").digest(notificationKey.toByteArray(Charsets.UTF_8))
  return digest.joinToString("") { byte -> "%02x".format(byte) }
}

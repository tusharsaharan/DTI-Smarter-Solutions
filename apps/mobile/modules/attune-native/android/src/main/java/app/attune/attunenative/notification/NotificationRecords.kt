package app.attune.attunenative.notification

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
  val feedback: FeedbackKind? = null,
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
  val text: String? = null
) {
  fun withFeedback(next: FeedbackKind): NotificationRecord = copy(feedback = next)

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
    "uncertain" to (confidence < NotificationScorer.MIN_CONFIDENCE_TO_HOLD),
    "reasonCodes" to reasonCodes,
    "explanation" to explanation.map { mapOf("code" to it.code, "label" to it.label, "points" to it.points) },
    "feedback" to feedback?.name,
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
    "text" to text
  )
}

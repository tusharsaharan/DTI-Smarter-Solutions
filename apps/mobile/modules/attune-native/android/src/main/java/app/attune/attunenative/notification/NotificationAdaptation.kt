package app.attune.attunenative.notification

import java.util.Locale

enum class NotificationAdaptationAction {
  KEEP_ORIGINAL,
  CANCEL_TO_DIGEST,
  REPOST_ATTUNE,
  IGNORE_SELF
}

data class NotificationAdaptationInput(
  val score: Int,
  val isSelfNotification: Boolean,
  val isOngoing: Boolean,
  val hasContent: Boolean,
  val hasOpenOriginalFallback: Boolean,
  val canPostAttuneNotification: Boolean,
  /** 0..1 confidence from [NotificationScorer]. Defaults to fully confident for older callers. */
  val confidence: Double = 1.0,
  /** Calls, alarms, navigation, media and similar categories are never touched. */
  val isProtectedCategory: Boolean = false
)

data class NotificationAdaptationDecision(
  val action: NotificationAdaptationAction,
  val reasonCode: String
)

/**
 * Pure policy for changing a real notification. Android side effects live in the engine.
 *
 * Asymmetric on purpose: a false alert costs a glance, a false suppression can cost an exam. So
 * Attune only hides a notification when the score is low AND it is confident; when it is unsure
 * it leaves the notification exactly where the source app put it.
 */
object NotificationAdaptationPolicy {
  const val LOW_SCORE_THRESHOLD = 35
  const val HIGH_SCORE_THRESHOLD = 65

  fun decide(input: NotificationAdaptationInput): NotificationAdaptationDecision {
    if (input.isSelfNotification) {
      return NotificationAdaptationDecision(NotificationAdaptationAction.IGNORE_SELF, "self_notification")
    }
    if (!input.hasContent) {
      return NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "no_content")
    }
    if (input.isOngoing) {
      return NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "ongoing_notification")
    }
    if (input.isProtectedCategory) {
      return NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "protected_category")
    }
    if (input.score <= LOW_SCORE_THRESHOLD) {
      if (input.confidence < NotificationScorer.MIN_CONFIDENCE_TO_HOLD) {
        return NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "uncertain_left_in_place")
      }
      if (!input.canPostAttuneNotification) {
        return NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "attune_post_permission_unavailable")
      }
      return NotificationAdaptationDecision(NotificationAdaptationAction.CANCEL_TO_DIGEST, "below_priority_threshold")
    }
    if (input.score >= HIGH_SCORE_THRESHOLD) {
      if (!input.canPostAttuneNotification) {
        return NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "attune_post_permission_unavailable")
      }
      if (!input.hasOpenOriginalFallback) {
        return NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "missing_open_original_fallback")
      }
      return NotificationAdaptationDecision(NotificationAdaptationAction.REPOST_ATTUNE, "above_priority_threshold")
    }
    return NotificationAdaptationDecision(NotificationAdaptationAction.KEEP_ORIGINAL, "within_priority_band")
  }
}

object NotificationReasonFormatter {
  /** Short sub-text for an Attune notification, e.g. "Exam, test or viva · Room or venue changed". */
  fun forScore(score: NotificationScore): String {
    val positives = score.explanation.filter { it.points > 0 }.sortedByDescending { it.points }.take(2)
    if (positives.isNotEmpty()) return positives.joinToString(" · ") { it.label }
    val reasons = score.reasonCodes.filterNot { it == "sender_unknown" }.map(::humanize)
    return if (reasons.isEmpty()) "priority score ${score.points}" else reasons.take(2).joinToString(", ")
  }

  private fun humanize(value: String): String = value
    .removePrefix("sender_")
    .replace('_', ' ')
    .lowercase(Locale.ROOT)
    .replaceFirstChar { first -> first.titlecase(Locale.ROOT) }
}

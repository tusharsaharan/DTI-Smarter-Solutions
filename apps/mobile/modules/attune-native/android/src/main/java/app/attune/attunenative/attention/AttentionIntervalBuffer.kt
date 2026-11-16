package app.attune.attunenative.attention

/** Worker-confined retry queue. A full disk cannot turn attention sampling into an unbounded log. */
internal class AttentionIntervalBuffer(
  private val maximumIntervals: Int = 128,
  private val maximumDurationMs: Long = 5 * 60_000L
) {
  init { require(maximumIntervals > 0 && maximumDurationMs > 0L) }
  private val intervals = mutableListOf<AttentionInterval>()
  var droppedDurationMs: Long = 0L; private set
  val size: Int get() = intervals.size
  val durationMs: Long get() = intervals.sumOf { it.durationMs }

  fun clear() { intervals.clear(); droppedDurationMs = 0L }

  fun add(interval: AttentionInterval) {
    if (interval.durationMs <= 0L) return
    // Bound individual input before addition, avoiding an oversized aggregate or overflow.
    val accepted = interval.copy(durationMs = minOf(interval.durationMs, maximumDurationMs))
    droppedDurationMs += interval.durationMs - accepted.durationMs
    val last = intervals.lastOrNull()
    if (last != null && last.dayStartMs == accepted.dayStartMs &&
      last.classification.label == accepted.classification.label &&
      last.classification.source == accepted.classification.source &&
      last.foregroundPackage == accepted.foregroundPackage && last.hourOfDay == accepted.hourOfDay) {
      intervals[intervals.lastIndex] = accepted.copy(durationMs = last.durationMs + accepted.durationMs,
        classification = accepted.classification.copy(confidence = minOf(last.classification.confidence, accepted.classification.confidence)))
    } else intervals.add(accepted)
    while (intervals.size > maximumIntervals) droppedDurationMs += intervals.removeAt(0).durationMs
    var excess = durationMs - maximumDurationMs
    while (excess > 0L) {
      val first = intervals.first()
      val removed = minOf(excess, first.durationMs)
      droppedDurationMs += removed
      if (removed == first.durationMs) intervals.removeAt(0)
      else intervals[0] = first.copy(durationMs = first.durationMs - removed)
      excess -= removed
    }
  }

  /** Remove each success immediately; retrying later cannot duplicate it. */
  fun flush(write: (AttentionInterval) -> Boolean): Boolean {
    var allWritten = true
    val iterator = intervals.iterator()
    while (iterator.hasNext()) {
      val interval = iterator.next()
      if (runCatching { write(interval) }.getOrDefault(false)) iterator.remove()
      else allWritten = false
    }
    return allWritten
  }
}

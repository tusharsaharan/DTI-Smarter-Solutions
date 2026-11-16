package app.attune.attunenative.attention

import java.util.concurrent.atomic.AtomicReference

/** Current OS screen/lock observation, independent of whether motion sensors are registered. */
internal data class AttentionScreenEvidence(val usable: Boolean, val observedElapsedMs: Long) {
  val validUntilElapsedMs: Long get() = observedElapsedMs + AttentionMotionReducer.FRESHNESS_MS

  fun atTime(nowElapsedMs: Long): AttentionScreenEvidence? = takeIf {
    observedElapsedMs >= 0L && nowElapsedMs >= observedElapsedMs && nowElapsedMs <= validUntilElapsedMs
  }
}

/** Main/sensor, accounting and camera workers may publish; a delayed read cannot replace a newer one. */
internal class AttentionScreenEvidenceCache {
  private val latest = AtomicReference<AttentionScreenEvidence?>()

  fun publish(usable: Boolean, observedElapsedMs: Long) {
    if (observedElapsedMs < 0L) return
    val evidence = AttentionScreenEvidence(usable, observedElapsedMs)
    latest.updateAndGet { previous ->
      if (previous == null || observedElapsedMs >= previous.observedElapsedMs) evidence else previous
    }
  }

  fun current(nowElapsedMs: Long): AttentionScreenEvidence? = latest.get()?.atTime(nowElapsedMs)
}

internal object AttentionScreenRuntime {
  private val cache = AttentionScreenEvidenceCache()
  fun publish(usable: Boolean, observedElapsedMs: Long) = cache.publish(usable, observedElapsedMs)
  fun current(nowElapsedMs: Long) = cache.current(nowElapsedMs)
}

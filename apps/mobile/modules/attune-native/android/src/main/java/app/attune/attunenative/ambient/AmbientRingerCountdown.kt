package app.attune.attunenative.ambient

import app.attune.attunenative.AttuneEventHub

internal class AmbientRingerCountdown(
  private val publish: (Map<String, Any?>) -> Unit,
  private val nowElapsed: () -> Long,
  private val nowWall: () -> Long,
) {
  private data class Proposal(
    val id: Int,
    val from: Int,
    val to: Int,
    val max: Int,
    val deadline: Long? = null,
  )

  private data class Direction(val from: Int, val rising: Boolean, val max: Int)

  private data class Observation(
    val direction: Direction,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val initialTarget: Int,
  )

  private var screenVisible = false
  private var nextId = 0
  private var observation: Observation? = null
  private var pending: Proposal? = null
  private var canceled: Direction? = null

  @Synchronized fun setAvailable(value: Boolean) {
    if (screenVisible == value) return
    screenVisible = value
    // Restart timing when changing screens and carry a user's cancellation forward.
    clearObservation()
  }

  @Synchronized fun reset() {
    canceled = null
    clearObservation()
  }

  private fun clearObservation() {
    observation = null
    if (pending != null) {
      pending = null
      publishState()
    }
  }

  @Synchronized fun shown(id: Int) {
    val current = pending ?: return
    val observed = observation ?: return
    if (!screenVisible || current.id != id || current.deadline != null) return
    pending = current.copy(deadline = maxOf(
      nowElapsed() + COUNTDOWN_MS,
      observed.firstSeenAt + SUSTAINED_CHANGE_MS
    ))
    publishState()
  }

  @Synchronized fun cancel(id: Int) {
    val current = pending ?: return
    if (current.id != id) return
    canceled = observation?.direction
    observation = null
    pending = null
    publishState()
  }

  @Synchronized fun sample(
    candidate: AmbientVolumeDecision,
    maxVolume: Int,
    apply: (from: Int, to: Int, showPanel: Boolean) -> Boolean,
  ): AmbientVolumeDecision {
    fun held(reason: String) = candidate.copy(targetVolume = candidate.previousVolume, changed = false, reason = reason)
    if (!candidate.changed) {
      reset()
      return candidate
    }
    val direction = Direction(candidate.previousVolume, candidate.targetVolume > candidate.previousVolume, maxVolume)
    if (canceled == direction) return held("countdown_canceled")
    canceled = null
    val now = nowElapsed()
    val previous = observation
    if (previous == null || direction != previous.direction || now - previous.lastSeenAt > MAX_SAMPLE_GAP_MS) {
      reset()
      observation = Observation(direction, now, now, candidate.targetVolume)
      return held("waiting_for_stable_noise")
    }
    observation = previous.copy(lastSeenAt = now)
    val current = pending
    val proposedTarget = current?.to ?: previous.initialTarget
    val target = if (direction.rising) minOf(proposedTarget, candidate.targetVolume)
      else maxOf(proposedTarget, candidate.targetVolume)
    if (!screenVisible) {
      if (now - previous.firstSeenAt < SUSTAINED_CHANGE_MS) return held("waiting_for_stable_noise")
      val applied = apply(direction.from, target, false)
      reset()
      return if (applied) candidate.copy(targetVolume = target) else held("volume_write_rejected")
    }
    if (current == null) {
      if (now - previous.firstSeenAt < SUSTAINED_CHANGE_MS - COUNTDOWN_MS) {
        return held("waiting_for_stable_noise")
      }
      pending = Proposal(++nextId, direction.from, target, maxVolume)
      publishState()
      return held("volume_countdown")
    }
    val deadline = current.deadline
    if (deadline == null || now < deadline) {
      if (target != current.to) {
        pending = current.copy(to = target)
        publishState()
      }
      return held("volume_countdown")
    }
    val applied = apply(current.from, target, true)
    reset()
    return if (applied) candidate.copy(targetVolume = target) else held("volume_write_rejected")
  }

  private fun publishState() {
    val proposal = pending
    publish(mapOf("proposal" to proposal?.let {
      mapOf("id" to it.id, "from" to it.from, "to" to it.to, "max" to it.max,
        "endsAtMs" to it.deadline?.let { deadline -> nowWall() + (deadline - nowElapsed()).coerceAtLeast(0L) })
    }))
  }

  companion object {
    private const val COUNTDOWN_MS = 4_000L
    private const val SUSTAINED_CHANGE_MS = 5_000L
    private const val MAX_SAMPLE_GAP_MS = 2_500L
    val live = AmbientRingerCountdown(
      { AttuneEventHub.publish("onAmbientRingerCountdown", it) },
      android.os.SystemClock::elapsedRealtime,
      System::currentTimeMillis,
    )
  }
}

package app.attune.attunenative.attention

import java.util.concurrent.atomic.AtomicBoolean

/** Status writes run on the service's main dispatcher and belong only to its still-active instance. */
internal fun postActiveAttentionStatusUpdate(
  active: AtomicBoolean,
  dispatch: (() -> Unit) -> Unit,
  update: () -> Unit
) {
  dispatch { if (active.get()) update() }
}

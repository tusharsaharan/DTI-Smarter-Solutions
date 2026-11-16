package app.attune.attunenative.attention

import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttentionSensorServiceTest {
  @Test
  fun failureUpdateIsDeferredToMainAndUsesCurrentStatusWhenDelivered() {
    val previous = AttentionSensorRuntime.status
    val mainQueue = mutableListOf<() -> Unit>()
    val active = AtomicBoolean(true)
    try {
      AttentionSensorRuntime.status = AttentionSensorStatus(running = true, state = "starting")
      postActiveAttentionStatusUpdate(active, dispatch = { mainQueue.add(it) }) {
        AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(error = "attention_measurement_failed")
      }
      assertEquals(null, AttentionSensorRuntime.status.error)
      AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(state = "running", gravityRegistered = true)
      mainQueue.single().invoke()
      assertEquals("attention_measurement_failed", AttentionSensorRuntime.status.error)
      assertEquals("running", AttentionSensorRuntime.status.state)
      assertTrue(AttentionSensorRuntime.status.gravityRegistered)
    } finally {
      AttentionSensorRuntime.status = previous
    }
  }

  @Test
  fun queuedFailureBeforeStopCannotUpdateAReplacementServiceInstance() {
    val previous = AttentionSensorRuntime.status
    val mainQueue = mutableListOf<() -> Unit>()
    val oldActive = AtomicBoolean(true)
    try {
      postActiveAttentionStatusUpdate(oldActive, dispatch = { mainQueue.add(it) }) {
        AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(error = "old_failure")
      }
      oldActive.set(false)
      AttentionSensorRuntime.status = AttentionSensorStatus(running = true, state = "replacement_starting")
      mainQueue.single().invoke()
      assertEquals(null, AttentionSensorRuntime.status.error)
      assertEquals("replacement_starting", AttentionSensorRuntime.status.state)
    } finally {
      AttentionSensorRuntime.status = previous
    }
  }

  @Test
  fun blockedOldWorkerFailureAfterStopAndRestartCannotContaminateNewErrorStatus() {
    val previous = AttentionSensorRuntime.status
    val mainQueue = mutableListOf<() -> Unit>()
    val oldActive = AtomicBoolean(true)
    val newActive = AtomicBoolean(true)
    try {
      // Old work entered while active, blocked, and reports failure only after replacement startup.
      oldActive.set(false)
      AttentionSensorRuntime.status = AttentionSensorStatus(running = true, state = "running")
      postActiveAttentionStatusUpdate(newActive, dispatch = { mainQueue.add(it) }) {
        AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(error = "new_failure")
      }
      postActiveAttentionStatusUpdate(oldActive, dispatch = { mainQueue.add(it) }) {
        AttentionSensorRuntime.status = AttentionSensorRuntime.status.copy(error = "old_failure")
      }
      mainQueue.forEach { it.invoke() }
      assertEquals("new_failure", AttentionSensorRuntime.status.error)
      assertTrue(AttentionSensorRuntime.status.running)
    } finally {
      AttentionSensorRuntime.status = previous
    }
  }
}

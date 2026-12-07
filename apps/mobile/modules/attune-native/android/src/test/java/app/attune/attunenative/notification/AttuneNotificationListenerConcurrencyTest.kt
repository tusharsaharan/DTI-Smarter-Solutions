package app.attune.attunenative.notification

import android.service.notification.NotificationListenerService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttuneNotificationListenerConcurrencyTest {
  @Test
  fun newerPostSupersedesQueuedTaskBeforeAndDuringExecution() {
    val clock = AtomicLong(1_000L)
    val coordinator = ListenerPostCoordinator(nowElapsedMs = { clock.get() })
    coordinator.onConnected()

    val queued = ArrayDeque<() -> Unit>()
    val runs = mutableListOf<String>()

    assertTrue(coordinator.enqueue("k1", post = { queued.addLast(it); true }) { runs += "first" })
    assertTrue(coordinator.enqueue("k1", post = { queued.addLast(it); true }) { runs += "second" })

    assertEquals(2, queued.size)
    queued.removeFirst().invoke()
    assertTrue("Superseded first task must not run", runs.isEmpty())
    assertTrue("Second task token must remain pending until executed", coordinator.isPending("k1"))

    queued.removeFirst().invoke()
    assertEquals(listOf("second"), runs)
    assertFalse(coordinator.isPending("k1"))
  }

  @Test
  fun midFlightSupersessionTurnsIsCurrentFalseImmediately() {
    val clock = AtomicLong(500L)
    val coordinator = ListenerPostCoordinator(nowElapsedMs = { clock.get() })
    coordinator.onConnected()

    val queued = ArrayDeque<() -> Unit>()
    var beforeSecondPost = false
    var afterSecondPost = true

    coordinator.enqueue("k1", post = { queued.addLast(it); true }) { isCurrent ->
      beforeSecondPost = isCurrent()
      coordinator.enqueue("k1", post = { queued.addLast(it); true }) {}
      afterSecondPost = isCurrent()
    }

    queued.removeFirst().invoke()
    assertTrue(beforeSecondPost)
    assertFalse("Newer post for same key must invalidate in-flight cancel check", afterSecondPost)
  }

  @Test
  fun removalCancelsQueuedTaskExceptListenerCancel() {
    val coordinator = ListenerPostCoordinator(nowElapsedMs = { 1_000L })
    coordinator.onConnected()

    val queued = ArrayDeque<() -> Unit>()
    val ran = AtomicInteger(0)

    coordinator.enqueue("k-user", post = { queued.addLast(it); true }) { ran.incrementAndGet() }
    coordinator.onRemoved("k-user", NotificationListenerService.REASON_CANCEL)
    assertFalse(coordinator.isPending("k-user"))
    queued.removeFirst().invoke()
    assertEquals(0, ran.get())

    coordinator.enqueue("k-self", post = { queued.addLast(it); true }) { isCurrent ->
      coordinator.onRemoved("k-self", NotificationListenerService.REASON_LISTENER_CANCEL)
      if (isCurrent()) ran.incrementAndGet()
    }
    queued.removeFirst().invoke()
    assertEquals("Self listener cancel must not abort the active repost/cancel flow", 1, ran.get())
  }

  @Test
  fun stalenessCutoffDropsTasksOlderThanFiveSeconds() {
    val clock = AtomicLong(10_000L)
    val coordinator = ListenerPostCoordinator(nowElapsedMs = { clock.get() }, staleAfterMs = 5_000L)
    coordinator.onConnected()

    val queued = ArrayDeque<() -> Unit>()
    val ran = mutableListOf<String>()

    coordinator.enqueue("k-exact", post = { queued.addLast(it); true }) { ran += "exact" }
    clock.set(15_000L)
    queued.removeFirst().invoke()
    assertEquals(listOf("exact"), ran)

    coordinator.enqueue("k-stale", post = { queued.addLast(it); true }) { ran += "stale" }
    clock.set(15_001L + 5_000L)
    queued.removeFirst().invoke()
    assertEquals("Task older than 5,000 ms must be dropped without running", listOf("exact"), ran)
    assertFalse(coordinator.isPending("k-stale"))
  }

  @Test
  fun lateReviewStillChecksSupersession() {
    val clock = AtomicLong(1_000L)
    val coordinator = ListenerPostCoordinator(nowElapsedMs = { clock.get() })
    val queued = ArrayDeque<() -> Unit>()
    coordinator.onConnected()
    var reviewed = 0
    coordinator.enqueue("chat", post = { queued.addLast(it); true }, allowLateReview = true) { current ->
      assertTrue(current())
      reviewed++
    }
    clock.addAndGet(6_000L)
    queued.removeFirst().invoke()
    assertEquals(1, reviewed)

    coordinator.enqueue("chat", post = { queued.addLast(it); true }, allowLateReview = true) { reviewed++ }
    coordinator.cancel("chat")
    queued.removeFirst().invoke()
    assertEquals(1, reviewed)
  }

  @Test
  fun disconnectAndQueueOverflowFailOpenAndClearPendingToken() {
    val coordinator = ListenerPostCoordinator(nowElapsedMs = { 0L })
    assertFalse("Disconnected listener must not accept tasks", coordinator.enqueue("k0", post = { true }) {})

    coordinator.onConnected()
    assertFalse(coordinator.enqueue("k-rejected", post = { false }) {})
    assertFalse("Overflow/rejected task must clear its pending token", coordinator.isPending("k-rejected"))

    // Verify NotificationEngine's real executor: 1 running + 32 queued background tasks (= 33 accepted),
    // 34th background task fails open, while postAction bypasses the burst cap and preempts queued posts.
    val workerStarted = CountDownLatch(1)
    val releaseWorker = CountDownLatch(1)
    val actionRan = CountDownLatch(1)
    val backgroundRan = CountDownLatch(32)
    val executionOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
    try {
      assertTrue(
        "Running background task #1 must be accepted",
        NotificationEngine.post {
          workerStarted.countDown()
          releaseWorker.await(5, TimeUnit.SECONDS)
        }
      )
      assertTrue(workerStarted.await(5, TimeUnit.SECONDS))

      repeat(32) { index ->
        assertTrue(
          "Backlog slot #${index + 1} (total submission #${index + 2}) must be accepted",
          coordinator.enqueue("bg-$index", post = { block -> NotificationEngine.post(block) }) {
            executionOrder += "bg-$index"
            backgroundRan.countDown()
          }
        )
      }

      val overflowAccepted = coordinator.enqueue(
        "bg-overflow",
        post = { block -> NotificationEngine.post(block) }
      ) {
        executionOrder += "bg-overflow"
      }
      assertFalse(
        "34th background submission (1 running + 32 queued + 1 overflow) must fail open",
        overflowAccepted
      )
      assertFalse("Rejected overflow key must not linger in pending map", coordinator.isPending("bg-overflow"))

      assertTrue(
        "User action lane must never be dropped when background queue is saturated",
        NotificationEngine.postAction {
          executionOrder += "user-action"
          actionRan.countDown()
        }
      )

      releaseWorker.countDown()
      assertTrue(actionRan.await(5, TimeUnit.SECONDS))
      assertTrue(backgroundRan.await(5, TimeUnit.SECONDS))
      assertEquals("user-action", executionOrder.first())
      assertEquals(32, executionOrder.count { it.startsWith("bg-") })
    } finally {
      releaseWorker.countDown()
      NotificationEngine.serial { }
    }
  }

  @Test
  fun samePriorityTasksExecuteStrictlyInFifoSubmissionOrder() {
    val gateStarted = CountDownLatch(1)
    val releaseGate = CountDownLatch(1)
    val bgDone = CountDownLatch(12)
    val actionDone = CountDownLatch(5)
    val bgOrder = java.util.Collections.synchronizedList(mutableListOf<Int>())
    val actionOrder = java.util.Collections.synchronizedList(mutableListOf<Int>())
    try {
      assertTrue(
        NotificationEngine.post {
          gateStarted.countDown()
          releaseGate.await(5, TimeUnit.SECONDS)
        }
      )
      assertTrue(gateStarted.await(5, TimeUnit.SECONDS))

      repeat(12) { idx ->
        assertTrue(
          NotificationEngine.post {
            bgOrder += idx
            bgDone.countDown()
          }
        )
      }
      repeat(5) { idx ->
        assertTrue(
          NotificationEngine.postAction {
            actionOrder += idx
            actionDone.countDown()
          }
        )
      }

      releaseGate.countDown()
      assertTrue(actionDone.await(5, TimeUnit.SECONDS))
      assertTrue(bgDone.await(5, TimeUnit.SECONDS))
      assertEquals((0 until 5).toList(), actionOrder)
      assertEquals((0 until 12).toList(), bgOrder)
    } finally {
      releaseGate.countDown()
      NotificationEngine.serial { }
    }
  }
}

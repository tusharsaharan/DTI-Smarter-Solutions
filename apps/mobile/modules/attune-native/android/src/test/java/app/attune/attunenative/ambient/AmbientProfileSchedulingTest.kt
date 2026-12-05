package app.attune.attunenative.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientProfileSchedulingTest {
  private val now = 1_000_000L
  private val retryMs = AmbientProfileScheduling.RETRY_INTERVAL_MS
  private val end = now + 30 * 60_000L

  @Test
  fun deferredApplicationSchedulesARetryBeforeTheWindowEnds() {
    val plan = AmbientProfileScheduling.plan(
      now = now,
      nextBoundaryAtMs = end,
      activeEndAtMs = end,
      retryDeferred = true
    )

    assertEquals(now + retryMs, plan.alarmAtMs)
    assertTrue(plan.retry)
  }

  @Test
  fun noRetryIsScheduledAtOrBeyondTheWindowEnd() {
    val atEnd = AmbientProfileScheduling.plan(
      now = now,
      nextBoundaryAtMs = now + retryMs,
      activeEndAtMs = now + retryMs,
      retryDeferred = true
    )
    val beforeRetry = AmbientProfileScheduling.plan(
      now = now,
      nextBoundaryAtMs = now + retryMs - 1,
      activeEndAtMs = now + retryMs - 1,
      retryDeferred = true
    )

    assertEquals(now + retryMs, atEnd.alarmAtMs)
    assertFalse(atEnd.retry)
    assertEquals(now + retryMs - 1, beforeRetry.alarmAtMs)
    assertFalse(beforeRetry.retry)
  }

  @Test
  fun successfulApplicationDoesNotScheduleARetry() {
    val plan = AmbientProfileScheduling.plan(
      now = now,
      nextBoundaryAtMs = end,
      activeEndAtMs = end,
      retryDeferred = false
    )

    assertEquals(end, plan.alarmAtMs)
    assertFalse(plan.retry)
  }

  @Test
  fun expiredProfileIsNotRetried() {
    val nextWindow = now + 7 * 24 * 60 * 60_000L
    val plan = AmbientProfileScheduling.plan(
      now = now,
      nextBoundaryAtMs = nextWindow,
      activeEndAtMs = now,
      retryDeferred = true
    )

    assertEquals(nextWindow, plan.alarmAtMs)
    assertFalse(plan.retry)
  }

  @Test
  fun noAlarmIsScheduledWhenNothingIsPending() {
    val plan = AmbientProfileScheduling.plan(
      now = now,
      nextBoundaryAtMs = null,
      activeEndAtMs = null,
      retryDeferred = false
    )

    assertNull(plan.alarmAtMs)
    assertFalse(plan.retry)
  }
}

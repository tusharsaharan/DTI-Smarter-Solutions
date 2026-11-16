package app.attune.attunenative.attention

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttentionIntervalBufferTest {
  private fun interval(confidence: Float = .8f) = AttentionInterval(0L, 1_000L,
    AttentionClassification(AttentionLabel.ATTENDED, confidence, "camera", "looking"), "reader", 9)

  @Test fun varyingSignalStrengthCoalescesWithoutInventingHigherConfidence() {
    val buffer = AttentionIntervalBuffer()
    buffer.add(interval(.8f))
    buffer.add(interval(.6f).copy(classification = interval(.6f).classification.copy(reason = "updated_reason")))
    buffer.add(interval(.9f))
    assertEquals(1, buffer.size)
    val written = mutableListOf<AttentionInterval>()
    assertTrue(buffer.flush { written.add(it) })
    assertEquals(3_000L, written.single().durationMs)
    assertEquals(.6f, written.single().classification.confidence, 0f)
    assertEquals(0, buffer.size)
  }

  @Test fun differentDayLabelSourceAppAndHourNeverCoalesce() {
    val buffer = AttentionIntervalBuffer()
    val base = interval()
    for (next in listOf(base, base.copy(dayStartMs = 1L), base,
      base.copy(classification = base.classification.copy(label = AttentionLabel.PASSIVE)), base,
      base.copy(classification = base.classification.copy(source = "sensor_fusion")), base,
      base.copy(foregroundPackage = "another"), base, base.copy(hourOfDay = 10))) buffer.add(next)
    assertEquals(10, buffer.size)
    assertEquals(10_000L, buffer.durationMs)
  }

  @Test fun failedAndThrowingWritesRetryWithoutRepeatingSuccesses() {
    val buffer = AttentionIntervalBuffer()
    buffer.add(interval().copy(foregroundPackage = "first"))
    buffer.add(interval().copy(foregroundPackage = "second"))
    buffer.add(interval().copy(foregroundPackage = "third"))
    val saved = mutableListOf<String?>()
    assertFalse(buffer.flush {
      when (it.foregroundPackage) {
        "first" -> { saved.add(it.foregroundPackage); true }
        "second" -> false
        else -> throw IllegalStateException("disk_full")
      }
    })
    assertEquals(2, buffer.size)
    assertTrue(buffer.flush { saved.add(it.foregroundPackage); true })
    assertEquals(listOf("first", "second", "third"), saved)
    assertEquals(0, buffer.size)
    assertTrue(buffer.flush { throw AssertionError("already persisted") })
  }

  @Test fun permanentWriteFailureRetainsBoundedRecentAggregatesAndReportsLostDuration() {
    val buffer = AttentionIntervalBuffer(maximumIntervals = 3, maximumDurationMs = 5_000L)
    repeat(10_000) { index ->
      buffer.add(interval().copy(foregroundPackage = "app${index % 2}"))
      assertFalse(buffer.flush { false })
      assertTrue(buffer.size <= 3)
      assertTrue(buffer.durationMs <= 5_000L)
    }
    assertEquals(3_000L, buffer.durationMs)
    assertEquals(9_997_000L, buffer.droppedDurationMs)
  }

  @Test fun durationLimitAlsoBoundsCoalescedOrOversizedIntervals() {
    val buffer = AttentionIntervalBuffer(maximumDurationMs = 2_500L)
    repeat(4) { buffer.add(interval()) }
    assertEquals(1, buffer.size)
    assertEquals(2_500L, buffer.durationMs)
    assertEquals(1_500L, buffer.droppedDurationMs)
    buffer.add(interval().copy(durationMs = 10_000L, foregroundPackage = "other"))
    assertEquals(2_500L, buffer.durationMs)
    assertEquals(11_500L, buffer.droppedDurationMs)
  }

  @Test fun deletionGenerationResetDiscardsRetryQueueAndOverflowStatus() {
    val buffer = AttentionIntervalBuffer(maximumDurationMs = 1_000L)
    buffer.add(interval().copy(durationMs = 2_000L))
    assertTrue(buffer.droppedDurationMs > 0L)
    buffer.clear()
    assertEquals(0, buffer.size)
    assertEquals(0L, buffer.durationMs)
    assertEquals(0L, buffer.droppedDurationMs)
    assertTrue(buffer.flush { throw AssertionError("deleted interval") })
  }
}

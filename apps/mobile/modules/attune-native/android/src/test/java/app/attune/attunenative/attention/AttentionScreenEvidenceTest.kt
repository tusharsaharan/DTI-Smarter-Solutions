package app.attune.attunenative.attention

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AttentionScreenEvidenceTest {
  private val camera = TimedAttentionEvidence(
    AttentionClassification(AttentionLabel.ATTENDED, .72f, "camera", "eyes_toward_screen"), 2_000L, 4_000L)
  private val stoppedLockedMotion = AttentionMotionSnapshot(screenOn = false)

  @Test fun lockedSensorStopCannotOverrideFreshUnlockedSnapshotOrCameraEvidence() {
    val cache = AttentionScreenEvidenceCache()
    cache.publish(false, 1_000L) // Sensor service stopped while locked.
    cache.publish(true, 2_000L) // Unlock/reopen refresh reads the OS even with sensors stopped.
    val selected = AttentionCurrentEvidence.select(2_500L, cache.current(2_500L)?.usable, false,
      camera, stoppedLockedMotion, false) { null }
    assertEquals(camera, selected)
  }

  @Test fun missingExpiredAndFutureScreenEvidenceStayUnknownNotLockedOrLooking() {
    val cache = AttentionScreenEvidenceCache()
    assertNull(cache.current(500L))
    cache.publish(false, 1_000L)
    assertNull(cache.current(999L))
    assertNull(cache.current(3_001L))
    val selected = AttentionCurrentEvidence.select(3_001L, cache.current(3_001L)?.usable, false,
      camera, stoppedLockedMotion, false) { null }
    assertEquals(AttentionLabel.UNKNOWN, selected.classification.label)
  }

  @Test fun freshLockedObservationOverridesLookingEvenWithoutSensorsOrUsage() {
    val cache = AttentionScreenEvidenceCache()
    cache.publish(false, 2_500L)
    val selected = AttentionCurrentEvidence.select(2_500L, cache.current(2_500L)?.usable, false,
      camera, AttentionMotionSnapshot(), false) { error("locked screen needs no fallback query") }
    assertEquals(AttentionLabel.NOT_IN_USE, selected.classification.label)
  }

  @Test fun delayedOlderWorkerReadCannotReplaceNewerUnlockOrLock() {
    val cache = AttentionScreenEvidenceCache()
    cache.publish(true, 2_000L)
    cache.publish(false, 1_000L)
    assertEquals(true, cache.current(2_000L)?.usable)
    cache.publish(false, 2_500L)
    cache.publish(true, 2_100L)
    assertEquals(false, cache.current(2_500L)?.usable)
  }

  @Test fun freshUnlockWithoutCameraOrSensorsDoesNotReuseLockedUsageCache() {
    val cache = AttentionScreenEvidenceCache()
    cache.publish(true, 2_000L)
    val lockedUsage = AttentionUsageEvidence(UsageAttentionWindow(0L, true, null, "screen_off_or_locked"),
      false, 1_000L, 4_000L)
    val selected = AttentionCurrentEvidence.select(2_500L, cache.current(2_500L)?.usable, false,
      null, stoppedLockedMotion, false) { lockedUsage }
    assertEquals(AttentionLabel.UNKNOWN, selected.classification.label)
  }
}

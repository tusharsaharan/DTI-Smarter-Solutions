package app.attune.attunenative.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusActivitySignalTest {
  @Test fun newTransitionsCarryTheirOwnTimeAndExpire() {
    val state = FocusActivityState()
    assertEquals(EvidenceStatus.UNAVAILABLE, state.evidence(10_000, 100_000).status)
    assertTrue(state.accept(listOf(FocusActivityTransition(ActivityKind.WALKING, true, 8_000)), 10_000))
    val fresh = state.evidence(10_000, 100_000)
    assertEquals(EvidenceStatus.AVAILABLE, fresh.status)
    assertEquals("walking", fresh.value)
    assertEquals(98_000L, fresh.observedAtMs)

    val stale = state.evidence(128_001, 220_000)
    assertEquals(EvidenceStatus.STALE, stale.status)
    assertNull(stale.value)
  }

  @Test fun matchingExitClearsEvidenceAndOldOrFutureEventsCannotBringItBack() {
    val state = FocusActivityState()
    state.accept(listOf(FocusActivityTransition(ActivityKind.VEHICLE, true, 6_100)), 6_100)
    assertFalse(state.accept(listOf(FocusActivityTransition(ActivityKind.STILL, false, 7_000)), 7_000))
    assertEquals("vehicle", state.evidence(7_000, 10_000).value)

    assertTrue(state.accept(listOf(FocusActivityTransition(ActivityKind.VEHICLE, false, 7_100)), 7_100))
    assertFalse(state.accept(listOf(
      FocusActivityTransition(ActivityKind.VEHICLE, true, 7_000),
      FocusActivityTransition(ActivityKind.RUNNING, true, 9_000)
    ), 8_000))
    assertEquals(EvidenceStatus.UNAVAILABLE, state.evidence(8_000, 10_000).status)
  }
}

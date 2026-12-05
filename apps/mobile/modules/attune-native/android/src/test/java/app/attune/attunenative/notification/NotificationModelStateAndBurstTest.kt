package app.attune.attunenative.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Covers semantic runtime status mapping, 60s alert cooldown, and duplicate suppression. */
class NotificationModelStateAndBurstTest {
  @Test
  fun semanticRuntimeMapReportsStateErrorAndOfflineBoundary() {
    val previousState = NotificationSemanticRuntime.state
    val previousError = NotificationSemanticRuntime.error
    try {
      NotificationSemanticRuntime.state = "unavailable"
      NotificationSemanticRuntime.error = "offline_model_unavailable"
      val failed = NotificationSemanticRuntime.toMap()
      assertEquals("unavailable", failed["state"])
      assertEquals("offline_model_unavailable", failed["error"])
      assertEquals(false, failed["remoteInference"])
      assertEquals("distiluse-base-multilingual-cased-v2", failed["model"])

      NotificationSemanticRuntime.state = "ready"
      NotificationSemanticRuntime.error = null
      val ready = NotificationSemanticRuntime.toMap()
      assertEquals("ready", ready["state"])
      assertEquals(null, ready["error"])
    } finally {
      NotificationSemanticRuntime.state = previousState
      NotificationSemanticRuntime.error = previousError
    }
  }

  @Test
  fun deliveryPolicySuppressesDuplicatesAndEnforcesMinuteCooldown() {
    val t0 = 1_800_000_000_000L
    val first = DeliveryPolicy.decide(null, "sig-1", t0, null)
    assertFalse(first.isDuplicate)
    assertTrue(first.alert)

    val duplicate = DeliveryPolicy.decide("sig-1", "sig-1", t0 + 1_000L, t0)
    assertTrue(duplicate.isDuplicate)
    assertFalse(duplicate.alert)

    val burstWithinCooldown = DeliveryPolicy.decide("sig-1", "sig-2", t0 + 30_000L, t0)
    assertFalse(burstWithinCooldown.isDuplicate)
    assertFalse(burstWithinCooldown.alert)

    val afterCooldown = DeliveryPolicy.decide("sig-2", "sig-3", t0 + DeliveryPolicy.ALERT_COOLDOWN_MS, t0)
    assertFalse(afterCooldown.isDuplicate)
    assertTrue(afterCooldown.alert)
  }
}

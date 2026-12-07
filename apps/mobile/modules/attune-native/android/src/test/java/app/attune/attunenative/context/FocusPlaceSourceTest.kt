package app.attune.attunenative.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusPlaceSourceTest {
  private val network = "f".repeat(64)
  private val anchor = FocusPlaceAnchor(200_000, 700_000, 15, network)

  private fun fix(latitude: Double, accuracy: Double = 10.0, at: Long = 200_000) =
    FocusLocationFix(latitude, 70.0, accuracy, at)

  @Test fun campusAnchorUsesQuantizedAccurateFixAndLocalNetworkFingerprint() {
    val created = FocusPlacePolicy.anchor(FocusLocationFix(20.000034, 70.000071, 12.2, 100), network)!!
    assertTrue(created.valid())
    assertEquals(FocusPlaceAnchor(200_000, 700_001, 13, network), created)
    assertNull(FocusPlacePolicy.anchor(fix(20.0, accuracy = 80.0), network))
    assertNull(FocusPlacePolicy.anchor(fix(Double.NaN), network))
  }

  @Test fun locationNeedsEnoughAccuracyToDecideAndOutsideWinsOverWifi() {
    val onCampus = FocusPlacePolicy.sense(anchor, fix(20.0001), null, 200_500, 500_000)
    assertEquals("college", onCampus.value)
    assertEquals(499_500L, onCampus.observedAtMs)
    val uncertain = FocusPlacePolicy.sense(anchor, fix(20.0017, accuracy = 50.0), null, 200_500, 500_000)
    assertEquals(EvidenceStatus.UNAVAILABLE, uncertain.status)
    assertNull(uncertain.value)
    val outside = FocusPlacePolicy.sense(anchor, fix(20.015), network, 200_500, 500_000)
    assertEquals("outside", outside.value)
    assertEquals(FocusPlacePolicy.LOCATION_SOURCE, outside.source)
  }

  @Test fun liveCapturePrefersAccurateGpsOverNewerCoarseFixAndIgnoresStaleGps() {
    val fused = fix(20.0, accuracy = 130.0, at = 200_100)
    val gps = fix(20.0, accuracy = 12.0, at = 200_000)
    assertEquals(gps, FocusPlacePolicy.betterCaptureFix(fused, gps, 200_500))
    assertEquals(gps, FocusPlacePolicy.betterCaptureFix(gps, fused, 200_500))
    assertEquals(fused, FocusPlacePolicy.betterCaptureFix(fused, gps.copy(observedElapsedMs = 1_000), 200_500))
  }

  @Test fun staleOrFutureCoordinatesAreNeverUsedAndOnlySavedWifiCanFillTheGap() {
    val stale = FocusPlacePolicy.sense(anchor, fix(20.0, at = 1_000), null, 200_000, 500_000)
    assertEquals(EvidenceStatus.STALE, stale.status)
    assertNull(stale.value)
    val future = FocusPlacePolicy.sense(anchor, fix(20.0, at = 210_000), "other", 200_000, 500_000)
    assertNull(future.value)
    val onSavedNetwork = FocusPlacePolicy.sense(anchor, null, network, 200_000, 500_000)
    assertEquals("college", onSavedNetwork.value)
    assertEquals(FocusPlacePolicy.WIFI_SOURCE, onSavedNetwork.source)
  }
}

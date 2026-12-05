package app.attune.attunenative.context

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextEvidenceTest {
  private val at = 1_700_000_000_000L

  @Test
  fun deniedSignalsAreUnavailableNotFalseObservations() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(capturedAtMs = at, networkSource = "permission_denied")
    )

    assertEquals(EvidenceStatus.UNAVAILABLE, evidence.calendarBusy.status)
    assertNull(evidence.calendarBusy.value)
    assertEquals(EvidenceStatus.UNAVAILABLE, evidence.foregroundCategory.status)
    assertEquals(EvidenceStatus.UNAVAILABLE, evidence.networkIdentifier.status)
    assertFalse(evidence.networkIdentifier.fresh)
  }

  @Test
  fun calendarBusyIsAvailableWhenScheduleAccessIsGranted() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(capturedAtMs = at, calendarAccessGranted = true, calendarBusy = true)
    )

    assertEquals(EvidenceStatus.AVAILABLE, evidence.calendarBusy.status)
    assertEquals(true, evidence.calendarBusy.value)
    assertEquals(at, evidence.calendarBusy.observedAtMs)
    assertTrue(evidence.calendarBusy.fresh)
  }

  @Test
  fun calendarReadFailureIsDistinctFromNoEvent() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(capturedAtMs = at, calendarAccessGranted = true, calendarReadFailed = true)
    )

    assertEquals(EvidenceStatus.READ_FAILED, evidence.calendarBusy.status)
    assertNull(evidence.calendarBusy.value)
  }

  @Test
  fun headphonesDistinguishConnectedDisconnectedAndUnknown() {
    val connected = ContextEvidenceBuilder.build(
      ContextObservations(capturedAtMs = at, headphonesConnected = true)
    )
    val disconnected = ContextEvidenceBuilder.build(
      ContextObservations(capturedAtMs = at, headphonesConnected = false)
    )
    val unavailable = ContextEvidenceBuilder.build(ContextObservations(capturedAtMs = at))
    val failed = ContextEvidenceBuilder.build(
      ContextObservations(capturedAtMs = at, headphonesReadFailed = true)
    )

    assertEquals(HeadphoneState.CONNECTED.wire, connected.headphones.value)
    assertEquals(EvidenceStatus.AVAILABLE, connected.headphones.status)
    assertEquals(HeadphoneState.DISCONNECTED.wire, disconnected.headphones.value)
    assertEquals(EvidenceStatus.AVAILABLE, disconnected.headphones.status)
    assertEquals(HeadphoneState.UNKNOWN.wire, unavailable.headphones.value)
    assertEquals(EvidenceStatus.UNAVAILABLE, unavailable.headphones.status)
    assertEquals(HeadphoneState.UNKNOWN.wire, failed.headphones.value)
    assertEquals(EvidenceStatus.READ_FAILED, failed.headphones.status)
  }

  @Test
  fun activityAndPlaceStayNotImplementedRegardlessOfPermissions() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(
        capturedAtMs = at,
        fineLocationGranted = true,
        locationServicesEnabled = true
      )
    )

    assertEquals(EvidenceStatus.NOT_IMPLEMENTED, evidence.activity.status)
    assertEquals("unknown", evidence.activity.value)
    assertEquals(EvidenceStatus.NOT_IMPLEMENTED, evidence.placeDetection.status)
    assertNull(evidence.placeDetection.value)
  }

  @Test
  fun foregroundObservationUsesItsOwnResumeTimeForFreshness() {
    val fresh = ContextEvidenceBuilder.build(
      ContextObservations(
        capturedAtMs = at,
        usageAccessGranted = true,
        foreground = ForegroundObservation("us.zoom.videomeetings", at - 10_000L)
      )
    )
    val stale = ContextEvidenceBuilder.build(
      ContextObservations(
        capturedAtMs = at,
        usageAccessGranted = true,
        foreground = ForegroundObservation("us.zoom.videomeetings", at - 300_000L)
      )
    )

    assertEquals(EvidenceStatus.AVAILABLE, fresh.foregroundCategory.status)
    assertEquals("meeting", fresh.foregroundCategory.value)
    assertTrue(fresh.foregroundCategory.fresh)
    assertEquals(EvidenceStatus.STALE, stale.foregroundCategory.status)
    assertEquals("meeting", stale.foregroundCategory.value)
    assertFalse(stale.foregroundCategory.fresh)
  }

  @Test
  fun foregroundReadFailureIsReportedEvenWithUsageAccess() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(capturedAtMs = at, usageAccessGranted = true, foregroundReadFailed = true)
    )

    assertEquals(EvidenceStatus.READ_FAILED, evidence.foregroundCategory.status)
  }

  @Test
  fun networkExposesAvailabilityOnly() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(
        capturedAtMs = at,
        networkIdentifierAvailable = true,
        networkSource = "wifi_ssid"
      )
    )

    assertEquals(EvidenceStatus.AVAILABLE, evidence.networkIdentifier.status)
    assertEquals(true, evidence.networkIdentifier.value)
    assertFalse(evidence.toMap().toString().contains("ssid", ignoreCase = true))
  }

  @Test
  fun failedPermissionChecksAreReadFailuresNotDenials() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(
        capturedAtMs = at,
        usagePermissionReadFailed = true,
        calendarPermissionReadFailed = true,
        networkPermissionReadFailed = true,
        locationPermissionReadFailed = true
      )
    )

    assertEquals(EvidenceStatus.READ_FAILED, evidence.foregroundCategory.status)
    assertEquals("usage_permission_check_failed", evidence.foregroundCategory.reason)
    assertEquals(EvidenceStatus.READ_FAILED, evidence.calendarBusy.status)
    assertEquals("calendar_permission_check_failed", evidence.calendarBusy.reason)
    assertEquals(EvidenceStatus.READ_FAILED, evidence.networkIdentifier.status)
    assertEquals("wifi_permission_check_failed", evidence.networkIdentifier.reason)
    assertEquals(EvidenceStatus.READ_FAILED, evidence.locationPermission.status)
  }

  @Test
  fun grantedPermissionContinuesToEvaluateTheActualSignal() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(
        capturedAtMs = at,
        usageAccessGranted = true,
        foreground = ForegroundObservation("com.google.android.apps.maps", at)
      )
    )

    assertEquals(EvidenceStatus.AVAILABLE, evidence.foregroundCategory.status)
    assertEquals("navigation", evidence.foregroundCategory.value)
  }

  @Test
  fun locationPermissionAndServicesReflectReadFailures() {
    val failed = ContextEvidenceBuilder.build(
      ContextObservations(
        capturedAtMs = at,
        locationPermissionReadFailed = true,
        locationServicesReadFailed = true
      )
    )
    val granted = ContextEvidenceBuilder.build(
      ContextObservations(capturedAtMs = at, coarseLocationGranted = true, locationServicesEnabled = true)
    )

    assertEquals(EvidenceStatus.READ_FAILED, failed.locationPermission.status)
    assertEquals(EvidenceStatus.READ_FAILED, failed.locationServices.status)
    assertEquals(true, granted.locationPermission.value)
    assertEquals(true, granted.locationServices.value)
  }

  @Test
  fun evidenceMapOmitsRawForegroundPackageAndIdentifiers() {
    val evidence = ContextEvidenceBuilder.build(
      ContextObservations(
        capturedAtMs = at,
        usageAccessGranted = true,
        foreground = ForegroundObservation("com.example.private.app", at),
        networkIdentifierAvailable = true,
        networkSource = "wifi_ssid",
        captureWarnings = listOf("calendar_read_failed")
      )
    )

    val rendered = evidence.toMap().toString()
    assertFalse(rendered.contains("com.example.private.app"))
    assertFalse(rendered.contains("ssid", ignoreCase = true))
    assertEquals(listOf("calendar_read_failed"), evidence.captureWarnings)
  }
}

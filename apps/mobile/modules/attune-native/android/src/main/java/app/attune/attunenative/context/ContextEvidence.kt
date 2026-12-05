package app.attune.attunenative.context

/**
 * Native context evidence for future Ambient Volume fallback.
 *
 * This layer describes whether each signal is actually available and how it was observed. A missing
 * or failed signal is never reported as a valid negative observation. It deliberately carries no
 * raw Wi-Fi SSID, location coordinates, audio, or user place labels.
 */
enum class EvidenceStatus {
  AVAILABLE,
  UNAVAILABLE,
  STALE,
  READ_FAILED,
  NOT_IMPLEMENTED
}

enum class HeadphoneState(val wire: String) {
  CONNECTED("connected"),
  DISCONNECTED("disconnected"),
  UNKNOWN("unknown")
}

data class SignalEvidence(
  val status: EvidenceStatus,
  val value: Any? = null,
  val source: String,
  val observedAtMs: Long? = null,
  val fresh: Boolean = false,
  val reason: String? = null
) {
  fun toMap(): Map<String, Any?> = mapOf(
    "status" to status.name.lowercase(),
    "value" to value,
    "source" to source,
    "observedAtMs" to observedAtMs,
    "fresh" to fresh,
    "reason" to reason
  )

  companion object {
    fun available(value: Any?, source: String, observedAtMs: Long, fresh: Boolean = true): SignalEvidence =
      SignalEvidence(EvidenceStatus.AVAILABLE, value, source, observedAtMs, fresh, null)

    fun unavailable(source: String, reason: String): SignalEvidence =
      SignalEvidence(EvidenceStatus.UNAVAILABLE, null, source, null, false, reason)

    fun stale(value: Any?, source: String, observedAtMs: Long, reason: String = "stale_observation"): SignalEvidence =
      SignalEvidence(EvidenceStatus.STALE, value, source, observedAtMs, false, reason)

    fun readFailed(source: String, reason: String, value: Any? = null): SignalEvidence =
      SignalEvidence(EvidenceStatus.READ_FAILED, value, source, null, false, reason)

    fun notImplemented(value: Any?, reason: String, source: String = "not_implemented"): SignalEvidence =
      SignalEvidence(EvidenceStatus.NOT_IMPLEMENTED, value, source, null, false, reason)
  }
}

data class ContextEvidence(
  val capturedAtMs: Long,
  val freshnessWindowMs: Long,
  val calendarBusy: SignalEvidence,
  val foregroundCategory: SignalEvidence,
  val charging: SignalEvidence,
  val headphones: SignalEvidence,
  val networkIdentifier: SignalEvidence,
  val activity: SignalEvidence,
  val placeDetection: SignalEvidence,
  val locationPermission: SignalEvidence,
  val locationServices: SignalEvidence,
  val captureWarnings: List<String>
) {
  /**
   * Only structured, non-identifying evidence is exposed. There is intentionally no SSID, location
   * coordinate, package name, or place label in this map.
   */
  fun toMap(): Map<String, Any?> = mapOf(
    "capturedAtMs" to capturedAtMs,
    "freshnessWindowMs" to freshnessWindowMs,
    "signals" to mapOf(
      "calendarBusy" to calendarBusy.toMap(),
      "foregroundCategory" to foregroundCategory.toMap(),
      "charging" to charging.toMap(),
      "headphones" to headphones.toMap(),
      "networkIdentifier" to networkIdentifier.toMap(),
      "activity" to activity.toMap(),
      "placeDetection" to placeDetection.toMap(),
      "locationPermission" to locationPermission.toMap(),
      "locationServices" to locationServices.toMap()
    ),
    "captureWarnings" to captureWarnings
  )
}

/** A foreground app observation: the package is retained only in-memory for classification. */
data class ForegroundObservation(val packageName: String, val resumedAtMs: Long)

/** Raw observations read by [AndroidContextSnapshotProvider]; pure input for evidence building. */
data class ContextObservations(
  val capturedAtMs: Long,
  val calendarAccessGranted: Boolean = false,
  val calendarPermissionReadFailed: Boolean = false,
  val calendarReadFailed: Boolean = false,
  val calendarBusy: Boolean = false,
  val usageAccessGranted: Boolean = false,
  val usagePermissionReadFailed: Boolean = false,
  val foregroundReadFailed: Boolean = false,
  val foreground: ForegroundObservation? = null,
  val chargingReadFailed: Boolean = false,
  val charging: Boolean? = null,
  val headphonesReadFailed: Boolean = false,
  val headphonesConnected: Boolean? = null,
  val networkPermissionReadFailed: Boolean = false,
  val wifiReadFailed: Boolean = false,
  val networkIdentifierAvailable: Boolean = false,
  val networkSource: String = "unavailable",
  val fineLocationGranted: Boolean = false,
  val coarseLocationGranted: Boolean = false,
  val locationPermissionReadFailed: Boolean = false,
  val locationServicesEnabled: Boolean = false,
  val locationServicesReadFailed: Boolean = false,
  val captureWarnings: List<String> = emptyList()
)

/** Maps foreground package names to the same coarse categories Smart Focus already uses. */
object ForegroundAppCategory {
  fun classify(packageName: String?): String? {
    val packageId = packageName?.lowercase() ?: return null
    return when {
      packageId.contains("zoom") ||
        packageId.contains("meet") ||
        packageId.contains("teams") ||
        packageId.contains("webex") -> "meeting"
      packageId == "com.google.android.apps.maps" ||
        packageId.contains("waze") ||
        packageId.contains("navigation") -> "navigation"
      packageId.contains("youtube") ||
        packageId.contains("spotify") ||
        packageId.contains("netflix") -> "media"
      else -> "other"
    }
  }
}

object ContextEvidenceBuilder {
  const val FRESHNESS_WINDOW_MS = 120_000L

  fun build(observations: ContextObservations, freshnessWindowMs: Long = FRESHNESS_WINDOW_MS): ContextEvidence {
    val at = observations.capturedAtMs
    return ContextEvidence(
      capturedAtMs = at,
      freshnessWindowMs = freshnessWindowMs,
      calendarBusy = calendar(observations, at),
      foregroundCategory = foreground(observations, at, freshnessWindowMs),
      charging = charging(observations, at),
      headphones = headphones(observations, at),
      networkIdentifier = networkIdentifier(observations, at),
      // Activity recognition and any real place detection are not implemented. Never infer either
      // from calendar, charging, foreground application, or granted permissions.
      activity = SignalEvidence.notImplemented("unknown", "activity_classifier_not_implemented"),
      placeDetection = SignalEvidence.notImplemented(null, "geofence_and_gps_not_implemented"),
      locationPermission = locationPermission(observations, at),
      locationServices = locationServices(observations, at),
      captureWarnings = observations.captureWarnings
    )
  }

  private fun calendar(observations: ContextObservations, at: Long): SignalEvidence = when {
    observations.calendarPermissionReadFailed ->
      SignalEvidence.readFailed("calendar", "calendar_permission_check_failed")
    observations.calendarReadFailed -> SignalEvidence.readFailed("calendar", "calendar_read_failed")
    !observations.calendarAccessGranted -> SignalEvidence.unavailable("calendar", "calendar_access_denied")
    else -> SignalEvidence.available(observations.calendarBusy, "calendar_instances", at)
  }

  private fun foreground(
    observations: ContextObservations,
    at: Long,
    freshnessWindowMs: Long
  ): SignalEvidence {
    if (observations.usagePermissionReadFailed) {
      return SignalEvidence.readFailed("usage_events", "usage_permission_check_failed")
    }
    if (observations.foregroundReadFailed) {
      return SignalEvidence.readFailed("usage_events", "foreground_app_read_failed")
    }
    if (!observations.usageAccessGranted) {
      return SignalEvidence.unavailable("usage_events", "usage_access_denied")
    }
    val observation = observations.foreground
      ?: return SignalEvidence.unavailable("usage_events", "no_recent_foreground")
    val category = ForegroundAppCategory.classify(observation.packageName) ?: "other"
    val age = at - observation.resumedAtMs
    return when {
      age < 0 -> SignalEvidence.stale(category, "usage_events", observation.resumedAtMs, "observation_in_future")
      age <= freshnessWindowMs -> SignalEvidence.available(category, "usage_events", observation.resumedAtMs)
      else -> SignalEvidence.stale(category, "usage_events", observation.resumedAtMs)
    }
  }

  private fun charging(observations: ContextObservations, at: Long): SignalEvidence = when {
    observations.chargingReadFailed -> SignalEvidence.readFailed("battery", "charging_read_failed")
    observations.charging == null -> SignalEvidence.unavailable("battery", "battery_service_unavailable")
    else -> SignalEvidence.available(observations.charging, "battery_manager", at)
  }

  private fun headphones(observations: ContextObservations, at: Long): SignalEvidence = when {
    observations.headphonesReadFailed ->
      SignalEvidence.readFailed("audio_manager", "headphones_read_failed", HeadphoneState.UNKNOWN.wire)
    observations.headphonesConnected == null ->
      SignalEvidence.unavailable("audio_manager", "audio_service_unavailable").copy(value = HeadphoneState.UNKNOWN.wire)
    observations.headphonesConnected ->
      SignalEvidence.available(HeadphoneState.CONNECTED.wire, "audio_devices", at)
    else ->
      SignalEvidence.available(HeadphoneState.DISCONNECTED.wire, "audio_devices", at)
  }

  private fun networkIdentifier(observations: ContextObservations, at: Long): SignalEvidence = when {
    // A value actually read is honest evidence even if another permission check failed.
    observations.networkIdentifierAvailable ->
      // Only availability is exposed; the SSID itself never enters the evidence model.
      SignalEvidence.available(true, "wifi_network", at)
    observations.networkPermissionReadFailed ->
      SignalEvidence.readFailed("wifi", "wifi_permission_check_failed")
    observations.wifiReadFailed -> SignalEvidence.readFailed("wifi", "wifi_ssid_read_failed")
    else -> SignalEvidence.unavailable("wifi", observations.networkSource)
  }

  private fun locationPermission(observations: ContextObservations, at: Long): SignalEvidence = when {
    observations.locationPermissionReadFailed ->
      SignalEvidence.readFailed("permission", "location_permission_check_failed")
    else -> SignalEvidence.available(
      observations.fineLocationGranted || observations.coarseLocationGranted,
      "android_permission",
      at
    )
  }

  private fun locationServices(observations: ContextObservations, at: Long): SignalEvidence = when {
    observations.locationServicesReadFailed ->
      SignalEvidence.readFailed("location_manager", "location_services_check_failed")
    else -> SignalEvidence.available(observations.locationServicesEnabled, "location_manager", at)
  }
}

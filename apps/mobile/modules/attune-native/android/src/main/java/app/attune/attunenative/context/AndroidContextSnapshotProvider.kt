package app.attune.attunenative.context

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.provider.CalendarContract

interface ContextSnapshotProvider {
  fun snapshot(): ContextSnapshot
}

class AndroidContextSnapshotProvider(
  private val context: Context,
  private val includeCalendarBoundaries: Boolean = false,
  private val includeFocusSignals: Boolean = false,
  private val focusPlace: () -> FocusPlaceAnchor? = { null }
) : ContextSnapshotProvider {
  override fun snapshot(): ContextSnapshot {
    val capturedAtMs = System.currentTimeMillis()
    val warnings = mutableListOf<String>()
    // A thrown permission check is a read failure, not a confirmed denial.
    val usageAccess = checkBoolean(warnings, "usage_permission_check_failed") { usageStatsAccess() }
    val calendarAccess = checkBoolean(warnings, "calendar_permission_check_failed") {
      hasPermission(Manifest.permission.READ_CALENDAR)
    }
    val activityRecognitionAccess = checkBoolean(
      warnings,
      "activity_recognition_permission_check_failed"
    ) { hasPermission(activityRecognitionPermission()) }
    val fineLocationAccess = checkBoolean(warnings, "fine_location_permission_check_failed") {
      hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    val coarseLocationAccess = checkBoolean(warnings, "coarse_location_permission_check_failed") {
      hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
    }
    val fineGranted = fineLocationAccess == true
    val coarseGranted = coarseLocationAccess == true
    val locationGranted = fineGranted || coarseGranted
    // Only uncertain when every check failed without a definitive grant.
    val locationPermissionReadFailed =
      (fineLocationAccess == null || coarseLocationAccess == null) && !locationGranted
    val locationServicesEnabled = safe(warnings, "location_services_check_failed", false) {
      locationServicesEnabled()
    }
    val wifiAccess = checkBoolean(warnings, "wifi_permission_check_failed") {
      hasPermission(Manifest.permission.ACCESS_WIFI_STATE)
    }
    val nearbyWifiAccess = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
      // Pre-33 has no NEARBY_WIFI_DEVICES permission; absence is a definitive false, not failure.
      false
    } else {
      checkBoolean(warnings, "nearby_wifi_permission_check_failed") {
        hasPermission(Manifest.permission.NEARBY_WIFI_DEVICES)
      }
    }
    val wifiAccessGranted = wifiAccess == true
    val nearbyWifiAccessGranted = nearbyWifiAccess == true
    val networkPermissionReadFailed = wifiAccess == null || nearbyWifiAccess == null
    val wifi = safe(warnings, "wifi_ssid_read_failed", null) {
      readWifiSsid(
        locationAccessGranted = locationGranted,
        locationServicesEnabled = locationServicesEnabled,
        wifiAccessGranted = wifiAccessGranted,
        nearbyWifiAccessGranted = nearbyWifiAccessGranted
      )
    }
    val calendarAvailability = if (calendarAccess == true) {
      safe(warnings, "calendar_read_failed", null) { readCalendarAvailability(capturedAtMs) }
    } else {
      null
    }
    val calendarBusy = calendarAvailability?.busy == true
    // Foreground evidence keeps its own observation time; a recent snapshot must not make an old
    // app-resume event look fresh.
    val foreground = if (usageAccess == true) {
      safe(warnings, "foreground_app_read_failed", null) { foregroundObservation() }
    } else {
      null
    }
    val foregroundPackage = foreground
      ?.takeIf { capturedAtMs - it.resumedAtMs in 0..ContextEvidenceBuilder.FRESHNESS_WINDOW_MS }
      ?.packageName
    val chargingObservation = safe(warnings, "charging_read_failed", null) { chargingObservation() }
    val headphonesObservation = safe(warnings, "headphones_read_failed", null) { headphonesObservation() }
    val wifiSource = wifiSsidSource(
      wifiSsid = wifi,
      locationAccessGranted = locationGranted,
      locationServicesEnabled = locationServicesEnabled,
      wifiAccessGranted = wifiAccessGranted,
      nearbyWifiAccessGranted = nearbyWifiAccessGranted
    )
    val activityEvidence = if (!includeFocusSignals) null else if (activityRecognitionAccess == null) {
      SignalEvidence.readFailed(FocusActivityState.SOURCE, "activity_recognition_permission_check_failed")
    } else {
      FocusActivitySignal.evidence(activityRecognitionAccess, capturedAtMs)
    }
    val activity = ActivityKind.entries.firstOrNull { it.name.lowercase() == activityEvidence?.value }
      ?: ActivityKind.UNKNOWN
    val place = if (includeFocusSignals) {
      FocusPlaceSource.evidence(context, focusPlace(), locationGranted, locationServicesEnabled, capturedAtMs)
    } else null
    val observations = ContextObservations(
      capturedAtMs = capturedAtMs,
      calendarAccessGranted = calendarAccess == true,
      calendarPermissionReadFailed = "calendar_permission_check_failed" in warnings,
      calendarReadFailed = "calendar_read_failed" in warnings,
      calendarBusy = calendarBusy,
      usageAccessGranted = usageAccess == true,
      usagePermissionReadFailed = "usage_permission_check_failed" in warnings,
      foregroundReadFailed = "foreground_app_read_failed" in warnings,
      foreground = foreground,
      chargingReadFailed = "charging_read_failed" in warnings,
      charging = chargingObservation,
      headphonesReadFailed = "headphones_read_failed" in warnings,
      headphonesConnected = headphonesObservation,
      networkPermissionReadFailed = networkPermissionReadFailed,
      wifiReadFailed = "wifi_ssid_read_failed" in warnings,
      networkIdentifierAvailable = wifi != null,
      networkSource = wifiSource,
      fineLocationGranted = fineGranted,
      coarseLocationGranted = coarseGranted,
      locationPermissionReadFailed = locationPermissionReadFailed,
      locationServicesEnabled = locationServicesEnabled,
      locationServicesReadFailed = "location_services_check_failed" in warnings,
      captureWarnings = warnings.distinct(),
      activityEvidence = activityEvidence,
      placeEvidence = place
    )

    return ContextSnapshot(
      capturedAtMs = capturedAtMs,
      activity = activity,
      foregroundPackage = foregroundPackage,
      headphonesConnected = headphonesObservation == true,
      charging = chargingObservation == true,
      calendarBusy = calendarBusy,
      calendarAccessGranted = calendarAccess == true,
      usageAccessGranted = usageAccess == true,
      activityRecognitionAccessGranted = activityRecognitionAccess == true,
      activitySignalAvailable = activityEvidence?.status == EvidenceStatus.AVAILABLE,
      activitySource = activityEvidence?.source ?: "not_implemented",
      fineLocationAccessGranted = fineGranted,
      coarseLocationAccessGranted = coarseGranted,
      locationServicesEnabled = locationServicesEnabled,
      locationProfile = place?.value as? String,
      locationSource = place?.source ?: "not_implemented",
      wifiAccessGranted = wifiAccessGranted,
      nearbyWifiAccessGranted = nearbyWifiAccessGranted,
      wifiSsid = wifi,
      wifiSsidSource = wifiSource,
      captureWarnings = observations.captureWarnings,
      evidence = ContextEvidenceBuilder.build(observations),
      calendarAvailability = calendarAvailability
    )
  }

  fun hasCalendarAccess(): Boolean =
    runCatching { hasPermission(Manifest.permission.READ_CALENDAR) }.getOrDefault(false)

  fun hasActivityRecognitionAccess(): Boolean =
    runCatching { hasPermission(activityRecognitionPermission()) }.getOrDefault(false)

  fun hasFineLocationAccess(): Boolean =
    runCatching { hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) }.getOrDefault(false)

  fun hasCoarseLocationAccess(): Boolean =
    runCatching { hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION) }.getOrDefault(false)

  fun hasLocationAccess(): Boolean = hasFineLocationAccess() || hasCoarseLocationAccess()

  fun hasWifiAccess(): Boolean =
    runCatching { hasPermission(Manifest.permission.ACCESS_WIFI_STATE) }.getOrDefault(false)

  fun hasNearbyWifiAccess(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
    runCatching { hasPermission(Manifest.permission.NEARBY_WIFI_DEVICES) }.getOrDefault(false)

  private fun readCalendarAvailability(now: Long): CalendarAvailability {
    // Calendar Instances can expand recurring events while querying. Shared snapshot callers only
    // need current availability; Focus explicitly asks for one bounded upcoming window.
    val searchUntil = now + if (includeCalendarBoundaries) CALENDAR_LOOKAHEAD_MS else 1L
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
      .appendPath(now.toString())
      .appendPath(searchUntil.toString())
      .build()
    return context.contentResolver.query(
        uri,
        arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
          CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.AVAILABILITY,
          CalendarContract.Instances.STATUS, CalendarContract.Instances.SELF_ATTENDEE_STATUS,
          CalendarContract.Events.DELETED),
        "${CalendarContract.Instances.VISIBLE} = 1",
        null,
        null
      )?.use { cursor ->
        val intervals = ArrayList<CalendarBusyWindow.Interval>()
        var readCount = 0
        while (cursor.moveToNext()) {
          check(++readCount <= MAX_CALENDAR_ROWS) { "calendar_query_limit" }
          if (cursor.isNull(0) || cursor.isNull(1)) continue
          val begin = cursor.getLong(0)
          val end = cursor.getLong(1)
          if (CalendarBusyWindow.isBusyEvent(begin, end,
              cursor.getInt(2) != 0, cursor.getInt(3), cursor.getInt(4), cursor.getInt(5),
              cursor.getInt(6) != 0)) {
            intervals += CalendarBusyWindow.Interval(begin, end)
          }
        }
        CalendarBusyWindow.availability(now, searchUntil, intervals)
      } ?: error("calendar_cursor_unavailable")
  }

  /** Throwing form used by the snapshot so a failed check is distinguishable from a denial. */
  private fun usageStatsAccess(): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
      ?: throw IllegalStateException("app_ops_unavailable")
    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      appOps.unsafeCheckOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        android.os.Process.myUid(),
        context.packageName
      )
    } else {
      @Suppress("DEPRECATION")
      appOps.checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        android.os.Process.myUid(),
        context.packageName
      )
    }
    return mode == AppOpsManager.MODE_ALLOWED
  }

  /** Non-throwing helper kept for existing callers; failures read as "not granted". */
  fun hasUsageStatsAccess(): Boolean = runCatching { usageStatsAccess() }.getOrDefault(false)

  private fun foregroundObservation(): ForegroundObservation? = runCatching {
    val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
      ?: return null
    val now = System.currentTimeMillis()
    val events = manager.queryEvents(now - 15 * 60 * 1000L, now)
    val event = UsageEvents.Event()
    var current: String? = null
    var resumedAt = 0L
    while (events.hasNextEvent()) {
      events.getNextEvent(event)
      if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
        event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
      ) {
        current = event.packageName?.takeUnless { it.isBlank() }
        resumedAt = event.timeStamp
      } else if ((event.eventType == UsageEvents.Event.ACTIVITY_PAUSED ||
          event.eventType == UsageEvents.Event.ACTIVITY_STOPPED) && event.packageName == current) {
        current = null
      } else if (event.eventType == UsageEvents.Event.SCREEN_NON_INTERACTIVE ||
        event.eventType == UsageEvents.Event.KEYGUARD_SHOWN) {
        current = null
      }
    }
    // A historical app-resume is not proof of an ongoing call or meeting. The observation keeps
    // its resumedAt so freshness is judged against the actual resume, not the snapshot time.
    current?.let { ForegroundObservation(it, resumedAt) }
  }.getOrNull()

  private fun headphonesObservation(): Boolean? = runCatching {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return null
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
        device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
          device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
          device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
          device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
      }
    } else {
      @Suppress("DEPRECATION")
      audio.isWiredHeadsetOn
    }
  }.getOrNull()

  private fun chargingObservation(): Boolean? {
    val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return null
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
      battery.isCharging
    } else {
      null
    }
  }

  private fun locationServicesEnabled(): Boolean {
    val location = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      location.isLocationEnabled
    } else {
      @Suppress("DEPRECATION")
      location.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
        location.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
  }

  private fun readWifiSsid(
    locationAccessGranted: Boolean,
    locationServicesEnabled: Boolean,
    wifiAccessGranted: Boolean,
    nearbyWifiAccessGranted: Boolean
  ): String? {
    // Android deliberately hides the SSID without the relevant runtime location/nearby state.
    // Returning null here is safer than treating a redacted value as a real place signal.
    if (!wifiAccessGranted || (!locationAccessGranted && !nearbyWifiAccessGranted)) return null
    if (!nearbyWifiAccessGranted && !locationServicesEnabled) return null
    return runCatching {
      val wifi = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
      @Suppress("DEPRECATION")
      val rawSsid = wifi.connectionInfo?.ssid ?: return null
      rawSsid.trim('"').takeUnless {
        it.isBlank() || it == WifiManager.UNKNOWN_SSID || it == "<unknown ssid>"
      }
    }.getOrNull()
  }

  private fun wifiSsidSource(
    wifiSsid: String?,
    locationAccessGranted: Boolean,
    locationServicesEnabled: Boolean,
    wifiAccessGranted: Boolean,
    nearbyWifiAccessGranted: Boolean
  ): String = when {
    wifiSsid != null -> "wifi_ssid"
    !wifiAccessGranted || (!locationAccessGranted && !nearbyWifiAccessGranted) -> "permission_denied"
    !nearbyWifiAccessGranted && !locationServicesEnabled -> "location_services_disabled"
    else -> "unavailable"
  }

  private fun hasPermission(permission: String): Boolean {
    if (context is ContextWrapper && context.baseContext == null) return false
    return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
  }

  /** Runs a permission check; null means the check itself failed (never a confirmed denial). */
  private fun checkBoolean(
    warnings: MutableList<String>,
    warning: String,
    block: () -> Boolean
  ): Boolean? = try {
    block()
  } catch (_: Throwable) {
    warnings += warning
    null
  }

  private fun <T> safe(
    warnings: MutableList<String>,
    warning: String,
    fallback: T,
    block: () -> T
  ): T = runCatching(block).getOrElse {
    warnings += warning
    fallback
  }

  private companion object {
    const val CALENDAR_LOOKAHEAD_MS = 24L * 60 * 60 * 1000
    const val MAX_CALENDAR_ROWS = 4096
  }
}

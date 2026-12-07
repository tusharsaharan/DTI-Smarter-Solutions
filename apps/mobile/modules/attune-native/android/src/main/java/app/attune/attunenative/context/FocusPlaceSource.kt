package app.attune.attunenative.context

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Stored only inside the encrypted Focus ledger. Never return it through the native bridge. */
data class FocusPlaceAnchor(
  val latitudeE4: Int,
  val longitudeE4: Int,
  val accuracyMeters: Int,
  val wifiFingerprint: String?
) {
  fun valid(): Boolean = latitudeE4 in -900_000..900_000 && longitudeE4 in -1_800_000..1_800_000 &&
    accuracyMeters in 1..FocusPlacePolicy.MAX_ANCHOR_ACCURACY_METERS &&
    (wifiFingerprint == null || wifiFingerprint.matches(Regex("[a-f0-9]{64}")))
}

data class FocusPlaceCapture(val anchor: FocusPlaceAnchor?, val reason: String)

internal data class FocusLocationFix(
  val latitude: Double,
  val longitude: Double,
  val accuracyMeters: Double,
  val observedElapsedMs: Long
) {
  fun usable(): Boolean = latitude.isFinite() && latitude in -90.0..90.0 &&
    longitude.isFinite() && longitude in -180.0..180.0 && accuracyMeters.isFinite() &&
    accuracyMeters > 0.0 && observedElapsedMs > 0L
}

internal object FocusPlacePolicy {
  const val MAX_ANCHOR_ACCURACY_METERS = 75
  private const val CAMPUS_RADIUS_METERS = 200.0
  private const val QUANTIZATION_MARGIN_METERS = 8.0
  private const val MAX_LOCATION_AGE_MS = ContextEvidenceBuilder.FRESHNESS_WINDOW_MS

  fun isFresh(fix: FocusLocationFix, nowElapsedMs: Long): Boolean = fix.usable() &&
    nowElapsedMs - fix.observedElapsedMs in 0..MAX_LOCATION_AGE_MS

  fun betterCaptureFix(previous: FocusLocationFix?, candidate: FocusLocationFix?, nowElapsedMs: Long): FocusLocationFix? =
    listOfNotNull(previous, candidate).filter { isFresh(it, nowElapsedMs) }
      .minWithOrNull(compareBy<FocusLocationFix> { it.accuracyMeters }.thenByDescending { it.observedElapsedMs })

  fun anchor(fix: FocusLocationFix, wifiFingerprint: String?): FocusPlaceAnchor? {
    if (!fix.usable() || fix.accuracyMeters > MAX_ANCHOR_ACCURACY_METERS) return null
    return FocusPlaceAnchor((fix.latitude * 10_000).roundToInt(), (fix.longitude * 10_000).roundToInt(),
      ceil(fix.accuracyMeters).toInt(), wifiFingerprint)
  }

  fun sense(
    anchor: FocusPlaceAnchor, fix: FocusLocationFix?, wifiFingerprint: String?,
    nowElapsedMs: Long, nowWallMs: Long
  ): SignalEvidence {
    if (fix != null && isFresh(fix, nowElapsedMs)) {
      val distance = distanceMeters(anchor, fix)
      val uncertainty = anchor.accuracyMeters + fix.accuracyMeters + QUANTIZATION_MARGIN_METERS
      val observedAt = nowWallMs - (nowElapsedMs - fix.observedElapsedMs)
      if (distance + uncertainty < CAMPUS_RADIUS_METERS) {
        return SignalEvidence.available("college", LOCATION_SOURCE, observedAt)
      }
      if (distance - uncertainty > CAMPUS_RADIUS_METERS) {
        return SignalEvidence.available("outside", LOCATION_SOURCE, observedAt)
      }
    }
    // A named network can span unrelated locations. Only the saved access point is evidence.
    // A confident current fix outside the campus radius always takes precedence.
    if (wifiFingerprint != null && wifiFingerprint == anchor.wifiFingerprint) {
      return SignalEvidence.available("college", WIFI_SOURCE, nowWallMs)
    }
    if (fix != null && fix.usable() && !isFresh(fix, nowElapsedMs) && fix.observedElapsedMs <= nowElapsedMs) {
      return SignalEvidence.stale(null, LOCATION_SOURCE, nowWallMs - (nowElapsedMs - fix.observedElapsedMs))
    }
    return SignalEvidence.unavailable(LOCATION_SOURCE,
      if (fix == null) "focus_place_fix_unavailable" else "focus_place_uncertain")
  }

  private fun distanceMeters(anchor: FocusPlaceAnchor, fix: FocusLocationFix): Double {
    val anchorLatitude = Math.toRadians(anchor.latitudeE4 / 10_000.0)
    val fixLatitude = Math.toRadians(fix.latitude)
    val dLatitude = sin((fixLatitude - anchorLatitude) / 2)
    val dLongitude = sin(Math.toRadians(fix.longitude - anchor.longitudeE4 / 10_000.0) / 2)
    val a = dLatitude * dLatitude + cos(anchorLatitude) * cos(fixLatitude) * dLongitude * dLongitude
    return 2 * 6_371_000 * asin(sqrt(a.coerceIn(0.0, 1.0)))
  }

  const val LOCATION_SOURCE = "android_cached_location"
  const val WIFI_SOURCE = "saved_campus_wifi"
}

object FocusPlaceSource {
  /** Called only for an explicit user request. Routine predictions never start location sensors. */
  @SuppressLint("MissingPermission")
  fun capture(context: Context): FocusPlaceCapture = runCatching {
    if (!locationGranted(context)) return FocusPlaceCapture(null, "focus_place_permission_required")
    if (!fineLocationGranted(context)) return FocusPlaceCapture(null, "focus_place_precise_required")
    val manager = context.getSystemService(LocationManager::class.java)
      ?: return FocusPlaceCapture(null, "focus_place_fix_unavailable")
    if (!locationEnabled(manager)) return FocusPlaceCapture(null, "focus_place_location_disabled")
    val cached = cachedFix(manager)
    val fix = cached?.takeIf { FocusPlacePolicy.isFresh(it, SystemClock.elapsedRealtime()) &&
      it.accuracyMeters <= FocusPlacePolicy.MAX_ANCHOR_ACCURACY_METERS } ?: requestFix(context, manager)
    val nowElapsed = SystemClock.elapsedRealtime()
    if (!locationGranted(context)) return FocusPlaceCapture(null, "focus_place_permission_required")
    if (!fineLocationGranted(context)) return FocusPlaceCapture(null, "focus_place_precise_required")
    if (!locationEnabled(manager)) return FocusPlaceCapture(null, "focus_place_location_disabled")
    val fresh = FocusPlacePolicy.betterCaptureFix(cached, fix, nowElapsed)
      ?: return FocusPlaceCapture(null, "focus_place_fix_unavailable")
    val anchor = FocusPlacePolicy.anchor(fresh, wifiFingerprint(context))
      ?: return FocusPlaceCapture(null, "focus_place_fix_inaccurate")
    FocusPlaceCapture(anchor, "focus_place_saved")
  }.getOrDefault(FocusPlaceCapture(null, "focus_place_fix_unavailable"))

  @SuppressLint("MissingPermission")
  fun evidence(
    context: Context, anchor: FocusPlaceAnchor?, locationGranted: Boolean,
    locationServicesEnabled: Boolean, nowWallMs: Long
  ): SignalEvidence {
    val source = FocusPlacePolicy.LOCATION_SOURCE
    if (anchor == null) return SignalEvidence.unavailable(source, "focus_place_unset")
    if (!anchor.valid()) return SignalEvidence.readFailed(source, "focus_place_anchor_invalid")
    return runCatching {
      val manager = context.getSystemService(LocationManager::class.java)
      val fix = if (locationGranted && locationServicesEnabled && manager != null) cachedFix(manager) else null
      val evidence = FocusPlacePolicy.sense(anchor, fix, wifiFingerprint(context), SystemClock.elapsedRealtime(), nowWallMs)
      if (evidence.status == EvidenceStatus.AVAILABLE) return evidence
      when {
        !locationGranted -> SignalEvidence.unavailable(source, "focus_place_permission_required")
        !locationServicesEnabled -> SignalEvidence.unavailable(source, "focus_place_location_disabled")
        else -> evidence
      }
    }.getOrElse { SignalEvidence.readFailed(source, "focus_place_read_failed") }
  }

  internal fun currentEvidence(context: Context, anchor: FocusPlaceAnchor?, nowMs: Long): SignalEvidence {
    val manager = context.getSystemService(LocationManager::class.java)
    return evidence(context, anchor, locationGranted(context), manager?.let(::locationEnabled) == true, nowMs)
  }

  private fun locationGranted(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
      fineLocationGranted(context)

  private fun fineLocationGranted(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

  private fun locationEnabled(manager: LocationManager): Boolean = if (Build.VERSION.SDK_INT >= 28) {
    manager.isLocationEnabled
  } else {
    manager.isProviderEnabled(LocationManager.GPS_PROVIDER) || manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
  }

  @SuppressLint("MissingPermission")
  private fun cachedFix(manager: LocationManager): FocusLocationFix? {
    val now = SystemClock.elapsedRealtime()
    val providers = setOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
    return manager.getProviders(true).filter(providers::contains)
      .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider)?.asFix() }.getOrNull() }
      .maxWithOrNull(compareBy<FocusLocationFix> { FocusPlacePolicy.isFresh(it, now) }
        .thenBy { it.accuracyMeters <= FocusPlacePolicy.MAX_ANCHOR_ACCURACY_METERS }
        .thenBy { it.observedElapsedMs })
  }

  @SuppressLint("MissingPermission")
  private fun requestFix(context: Context, manager: LocationManager): FocusLocationFix? {
    if (Build.VERSION.SDK_INT < 30 || Looper.myLooper() == Looper.getMainLooper()) return null
    val fine = fineLocationGranted(context)
    val providers = manager.getProviders(true)
    val candidates = buildList {
      if (fine && LocationManager.GPS_PROVIDER in providers) add(LocationManager.GPS_PROVIDER)
      if ("fused" in providers) add("fused")
      if (isEmpty() && LocationManager.NETWORK_PROVIDER in providers) add(LocationManager.NETWORK_PROVIDER)
    }
    if (candidates.isEmpty()) return null
    val cancelSignals = candidates.associateWith { CancellationSignal() }
    val ready = CountDownLatch(1)
    val result = AtomicReference<FocusLocationFix?>()
    val remaining = AtomicInteger(candidates.size)
    fun complete(candidate: FocusLocationFix?) {
      val best = result.updateAndGet { previous ->
        FocusPlacePolicy.betterCaptureFix(previous, candidate, SystemClock.elapsedRealtime())
      }
      if (remaining.decrementAndGet() == 0 ||
        (best != null && best.accuracyMeters <= FocusPlacePolicy.MAX_ANCHOR_ACCURACY_METERS)
      ) ready.countDown()
    }
    return try {
      for (provider in candidates) {
        runCatching {
          // Give each request its own cancellation signal; Android attaches a listener to each.
          manager.getCurrentLocation(provider, cancelSignals.getValue(provider), { it.run() }) { location ->
            complete(location?.asFix())
          }
        }.onFailure { complete(null) }
      }
      ready.await(12, TimeUnit.SECONDS)
      result.get()
    } finally {
      cancelSignals.values.forEach(CancellationSignal::cancel)
    }
  }

  private fun Location.asFix(): FocusLocationFix? {
    @Suppress("DEPRECATION")
    val mock = if (Build.VERSION.SDK_INT >= 31) isMock else isFromMockProvider
    if (!hasAccuracy() || mock) return null
    return FocusLocationFix(latitude, longitude, accuracy.toDouble(), elapsedRealtimeNanos / 1_000_000L)
      .takeIf(FocusLocationFix::usable)
  }

  @Suppress("DEPRECATION")
  private fun wifiFingerprint(context: Context): String? = runCatching {
    val wifiGranted = context.checkSelfPermission(Manifest.permission.ACCESS_WIFI_STATE) == PackageManager.PERMISSION_GRANTED
    val nearbyGranted = Build.VERSION.SDK_INT >= 33 &&
      context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
    if (!wifiGranted || (!nearbyGranted && !locationGranted(context))) return null
    val wifi = context.applicationContext.getSystemService(WifiManager::class.java) ?: return null
    val info = wifi.connectionInfo ?: return null
    val ssid = info.ssid?.trim('"')?.takeUnless { it.isBlank() || it == WifiManager.UNKNOWN_SSID } ?: return null
    val bssid = info.bssid?.lowercase()?.takeIf { it.matches(Regex("([0-9a-f]{2}:){5}[0-9a-f]{2}")) &&
      it != "02:00:00:00:00:00" && it != "00:00:00:00:00:00" && it != "ff:ff:ff:ff:ff:ff" } ?: return null
    MessageDigest.getInstance("SHA-256").digest("$ssid\u0000$bssid".toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
  }.getOrNull()
}

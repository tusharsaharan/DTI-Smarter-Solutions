package app.attune.attunenative.ambient

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Kotlin mirror of the JavaScript Ambient Volume profile model and resolver.
 *
 * This layer stores and resolves the user's configuration and computes the next window boundary.
 * The actual ringer write and alarm scheduling live in `AmbientProfileRuntime`; nothing here
 * samples audio or touches the AudioManager. Values and DST semantics must stay in parity with
 * `src/state/volumeProfiles.ts`.
 */

const val MAX_VOLUME_PROFILES = 32
const val MAX_PROFILE_NAME = 60
const val MAX_PROFILE_PRIORITY = 10
const val MINUTES_PER_DAY = 1440

private val PROFILE_ID = Regex("^[A-Za-z0-9._:-]{1,64}$")

data class VolumeProfile(
  val id: String,
  val name: String,
  val targetVolumeFraction: Double,
  val enabled: Boolean,
  val weekdays: List<Int>,
  val startMinute: Int,
  val endMinute: Int,
  val priority: Int
) {
  fun toMap(): Map<String, Any?> = mapOf(
    "id" to id,
    "name" to name,
    "targetVolumeFraction" to targetVolumeFraction,
    "enabled" to enabled,
    "weekdays" to weekdays,
    "startMinute" to startMinute,
    "endMinute" to endMinute,
    "priority" to priority
  )

  fun toJson(): JsonObject = JsonObject().apply {
    addProperty("id", id)
    addProperty("name", name)
    addProperty("targetVolumeFraction", targetVolumeFraction)
    addProperty("enabled", enabled)
    add("weekdays", JsonArray().apply { weekdays.forEach { add(it) } })
    addProperty("startMinute", startMinute)
    addProperty("endMinute", endMinute)
    addProperty("priority", priority)
  }
}

fun isMinuteOfDay(value: Int): Boolean = value in 0 until MINUTES_PER_DAY

fun validateVolumeProfile(profile: VolumeProfile): String? {
  if (!PROFILE_ID.matches(profile.id)) return "invalid_id"
  val name = profile.name.trim()
  if (name.isEmpty() || name.length > MAX_PROFILE_NAME) return "invalid_name"
  if (!profile.targetVolumeFraction.isFinite() ||
    profile.targetVolumeFraction < 0.0 || profile.targetVolumeFraction > 1.0
  ) return "invalid_target_volume"
  if (profile.weekdays.isEmpty() || profile.weekdays.size > 7) return "invalid_weekdays"
  val days = HashSet<Int>()
  for (day in profile.weekdays) {
    if (day < 1 || day > 7 || !days.add(day)) return "invalid_weekdays"
  }
  if (!isMinuteOfDay(profile.startMinute) || !isMinuteOfDay(profile.endMinute) ||
    profile.startMinute == profile.endMinute
  ) return "invalid_time"
  if (profile.priority < 0 || profile.priority > MAX_PROFILE_PRIORITY) return "invalid_priority"
  return null
}

fun validateVolumeProfiles(profiles: List<VolumeProfile>): String? {
  if (profiles.size > MAX_VOLUME_PROFILES) return "too_many_profiles"
  val ids = HashSet<String>()
  for (profile in profiles) {
    validateVolumeProfile(profile)?.let { return it }
    if (!ids.add(profile.id)) return "duplicate_profile_id"
  }
  return null
}

/** Trims the name, de-duplicates weekdays and rounds the target to whole percent. */
fun normalizeVolumeProfile(profile: VolumeProfile): VolumeProfile = profile.copy(
  name = profile.name.trim(),
  weekdays = profile.weekdays.distinct().sorted(),
  targetVolumeFraction = Math.round(profile.targetVolumeFraction * 100.0) / 100.0
)

/** Sanitises typed profiles: drops invalid entries, duplicate IDs and overflow, and normalises values. */
fun sanitizeVolumeProfiles(profiles: List<VolumeProfile>): List<VolumeProfile> {
  val seen = HashSet<String>()
  val out = ArrayList<VolumeProfile>()
  for (raw in profiles) {
    if (out.size >= MAX_VOLUME_PROFILES) break
    val profile = normalizeVolumeProfile(raw)
    if (validateVolumeProfile(profile) != null) continue
    if (!seen.add(profile.id)) continue
    out.add(profile)
  }
  return out
}

/**
 * Requires every model field, then canonicalises it. Missing fields are never invented:
 * an incomplete or wrongly typed record is dropped instead of being completed with defaults.
 */
fun sanitizeVolumeProfile(value: JsonElement?): VolumeProfile? {
  if (value == null || !value.isJsonObject) return null
  val raw = value.asJsonObject
  val id = strictString(raw, "id") ?: return null
  val name = strictString(raw, "name") ?: return null
  val target = strictDouble(raw, "targetVolumeFraction") ?: return null
  val enabled = strictBoolean(raw, "enabled") ?: return null
  val weekdays = strictIntList(raw, "weekdays") ?: return null
  val startMinute = strictInt(raw, "startMinute") ?: return null
  val endMinute = strictInt(raw, "endMinute") ?: return null
  val priority = strictInt(raw, "priority") ?: return null
  val normalized = normalizeVolumeProfile(
    VolumeProfile(
      id = id,
      name = name,
      targetVolumeFraction = target,
      enabled = enabled,
      weekdays = weekdays,
      startMinute = startMinute,
      endMinute = endMinute,
      priority = priority
    )
  )
  return if (validateVolumeProfile(normalized) != null) null else normalized
}

/** Sanitises a parsed JSON array, dropping malformed entries, duplicates and overflow. */
fun sanitizeVolumeProfiles(value: JsonElement?): List<VolumeProfile> {
  if (value == null || !value.isJsonArray) return emptyList()
  val array = value.asJsonArray
  val seen = HashSet<String>()
  val out = ArrayList<VolumeProfile>()
  for (index in 0 until array.size()) {
    if (out.size >= MAX_VOLUME_PROFILES) break
    val profile = sanitizeVolumeProfile(array.get(index)) ?: continue
    if (!seen.add(profile.id)) continue
    out.add(profile)
  }
  return out
}

/** Decodes a persisted JSON array, dropping malformed entries, duplicates and overflow. */
fun decodeVolumeProfiles(raw: String?): List<VolumeProfile> {
  if (raw.isNullOrEmpty()) return emptyList()
  return try {
    sanitizeVolumeProfiles(JsonParser.parseString(raw))
  } catch (_: Exception) {
    emptyList()
  }
}

/** Encodes the canonical form: drops invalid entries, duplicate IDs and overflow, and normalises values. */
fun encodeVolumeProfiles(profiles: List<VolumeProfile>): String {
  val array = JsonArray()
  for (profile in sanitizeVolumeProfiles(profiles)) array.add(profile.toJson())
  return array.toString()
}

private fun strictString(obj: JsonObject, key: String): String? {
  val element = obj.get(key) ?: return null
  return if (element.isJsonPrimitive && element.asJsonPrimitive.isString) element.asString else null
}

private fun strictBoolean(obj: JsonObject, key: String): Boolean? {
  val element = obj.get(key) ?: return null
  return if (element.isJsonPrimitive && element.asJsonPrimitive.isBoolean) element.asBoolean else null
}

private fun strictDouble(obj: JsonObject, key: String): Double? {
  val element = obj.get(key) ?: return null
  return if (element.isJsonPrimitive && element.asJsonPrimitive.isNumber) {
    runCatching { element.asDouble }.getOrNull()
  } else {
    null
  }
}

private fun strictInt(obj: JsonObject, key: String): Int? {
  val element = obj.get(key) ?: return null
  if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) return null
  val number = runCatching { element.asDouble }.getOrNull() ?: return null
  if (!number.isFinite() || number != Math.floor(number)) return null
  return number.toInt()
}

private fun strictIntList(obj: JsonObject, key: String): List<Int>? {
  val element = obj.get(key) ?: return null
  if (!element.isJsonArray) return null
  val array = element.asJsonArray
  val out = ArrayList<Int>(array.size())
  for (index in 0 until array.size()) {
    val item = array.get(index)
    if (!item.isJsonPrimitive || !item.asJsonPrimitive.isNumber) return null
    val number = runCatching { item.asDouble }.getOrNull() ?: return null
    if (!number.isFinite() || number != Math.floor(number)) return null
    out.add(number.toInt())
  }
  return out
}

data class ActiveVolumeProfile(
  val profile: VolumeProfile,
  /** Epoch milliseconds when this window started. */
  val startAt: Long,
  /** Epoch milliseconds when this window ends (exclusive). */
  val endAt: Long
)

object VolumeProfileResolver {
  /**
   * Resolves a local wall-clock minute to epoch milliseconds.
   * - Existing time: that instant.
   * - Ambiguous fall-back time: the earlier (first) occurrence.
   * - Nonexistent spring-forward time: the transition instant, i.e. the first instant after the gap.
   */
  fun localMinuteInstant(day: LocalDate, minute: Int, zone: ZoneId = ZoneId.systemDefault()): Long {
    val local = LocalDateTime.of(day.year, day.monthValue, day.dayOfMonth, minute / 60, minute % 60)
    val offsets = zone.rules.getValidOffsets(local)
    if (offsets.isNotEmpty()) {
      return offsets.minOf { local.toInstant(it).toEpochMilli() }
    }
    val transition = zone.rules.getTransition(local)
      ?: return local.atZone(zone).toInstant().toEpochMilli()
    return transition.instant.toEpochMilli()
  }

  private fun windowFor(profile: VolumeProfile, atMs: Long, zone: ZoneId): Pair<Long, Long>? {
    val atDate = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
    val overnight = profile.endMinute < profile.startMinute
    var best: Pair<Long, Long>? = null
    // Windows last under ~25h, so only recent local start days can contain `at`.
    for (offset in -2..0) {
      val startDay = atDate.plusDays(offset.toLong())
      if (profile.weekdays.indexOf(startDay.dayOfWeek.value) < 0) continue
      val endDay = if (overnight) startDay.plusDays(1) else startDay
      val startAt = localMinuteInstant(startDay, profile.startMinute, zone)
      val endAt = localMinuteInstant(endDay, profile.endMinute, zone)
      // A window wholly inside a spring-forward gap collapses to empty.
      if (startAt >= endAt) continue
      if (startAt <= atMs && atMs < endAt && (best == null || startAt > best.first)) {
        best = startAt to endAt
      }
    }
    return best
  }

  private fun outranks(candidate: ActiveVolumeProfile, current: ActiveVolumeProfile): Boolean {
    if (candidate.profile.priority != current.profile.priority) {
      return candidate.profile.priority > current.profile.priority
    }
    if (candidate.startAt != current.startAt) return candidate.startAt > current.startAt
    return candidate.profile.id < current.profile.id
  }

  /** Highest-priority enabled profile whose resolved epoch window contains `atMs`. Pure and side-effect free. */
  fun resolve(
    profiles: List<VolumeProfile>,
    atMs: Long,
    zone: ZoneId = ZoneId.systemDefault()
  ): ActiveVolumeProfile? {
    var best: ActiveVolumeProfile? = null
    for (profile in profiles) {
      if (!profile.enabled || validateVolumeProfile(profile) != null) continue
      val window = windowFor(profile, atMs, zone) ?: continue
      val candidate = ActiveVolumeProfile(profile, window.first, window.second)
      if (best == null || outranks(candidate, best)) best = candidate
    }
    return best
  }

  /**
   * Next epoch millisecond strictly after [atMs] at which the active-profile set could change.
   * Returns the earliest upcoming window start or end across every enabled, valid profile, or
   * null when nothing is scheduled. Pure and DST-safe: it reuses [localMinuteInstant] and skips
   * windows that collapse inside a spring-forward gap. Scans yesterday through the next eight
   * local days so active overnight windows and the following week are both covered.
   */
  fun nextBoundary(
    profiles: List<VolumeProfile>,
    atMs: Long,
    zone: ZoneId = ZoneId.systemDefault()
  ): Long? {
    val atDate = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
    var best: Long? = null
    for (profile in profiles) {
      if (!profile.enabled || validateVolumeProfile(profile) != null) continue
      val overnight = profile.endMinute < profile.startMinute
      for (offset in -1L..8L) {
        val startDay = atDate.plusDays(offset)
        if (profile.weekdays.indexOf(startDay.dayOfWeek.value) < 0) continue
        val endDay = if (overnight) startDay.plusDays(1) else startDay
        val startAt = localMinuteInstant(startDay, profile.startMinute, zone)
        val endAt = localMinuteInstant(endDay, profile.endMinute, zone)
        // A window wholly inside a spring-forward gap never changes the active set.
        if (startAt >= endAt) continue
        if (startAt > atMs) best = minOf(best ?: Long.MAX_VALUE, startAt)
        if (endAt > atMs) best = minOf(best ?: Long.MAX_VALUE, endAt)
      }
    }
    return best
  }
}

interface VolumeProfilePersistence {
  fun read(): List<VolumeProfile>
  fun write(profiles: List<VolumeProfile>): Boolean
}

class VolumeProfileStore(context: Context) : VolumeProfilePersistence {
  private val preferences = context.getSharedPreferences("attune_ambient_profiles", Context.MODE_PRIVATE)

  override fun read(): List<VolumeProfile> = decodeVolumeProfiles(preferences.getString(KEY, null))

  override fun write(profiles: List<VolumeProfile>): Boolean =
    preferences.edit().putString(KEY, encodeVolumeProfiles(profiles)).commit()

  fun clear(): Boolean = preferences.edit().clear().commit()

  companion object {
    private const val KEY = "profiles_json"
  }
}

data class VolumeProfileSyncResult(
  val ok: Boolean,
  val count: Int,
  val error: String?
) {
  fun toMap(): Map<String, Any?> = mapOf("ok" to ok, "count" to count, "error" to error)
}

/**
 * Validates and persists the JavaScript profile list. Configuration only: no ringer writes and
 * no scheduling. A malformed payload never overwrites what is already stored.
 */
fun syncVolumeProfiles(raw: String?, persistence: VolumeProfilePersistence): VolumeProfileSyncResult {
  val existing = persistence.read()
  if (raw.isNullOrEmpty()) return VolumeProfileSyncResult(false, existing.size, "invalid_payload")
  val parsed = try {
    JsonParser.parseString(raw)
  } catch (_: Exception) {
    return VolumeProfileSyncResult(false, existing.size, "invalid_payload")
  }
  if (!parsed.isJsonArray) return VolumeProfileSyncResult(false, existing.size, "invalid_payload")
  val array = parsed.asJsonArray
  val profiles = sanitizeVolumeProfiles(parsed)
  if (array.size() > 0 && profiles.isEmpty()) {
    return VolumeProfileSyncResult(false, existing.size, "no_valid_profiles")
  }
  val saved = persistence.write(profiles)
  return VolumeProfileSyncResult(saved, profiles.size, if (saved) null else "write_failed")
}

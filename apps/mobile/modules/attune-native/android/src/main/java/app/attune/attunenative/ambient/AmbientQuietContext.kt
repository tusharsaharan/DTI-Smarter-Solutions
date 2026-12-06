package app.attune.attunenative.ambient

internal enum class SavedPlaceMatch { INSIDE, OUTSIDE, UNKNOWN }

internal data class AmbientQuietContext(val keys: Set<String>, val reason: String, val placeRevision: Long? = null)

internal fun ambientQuietContext(classKey: String?, placeKey: String, place: SavedPlaceMatch, allowTimetableOnly: Boolean = true): AmbientQuietContext? =
  when {
    classKey != null && place == SavedPlaceMatch.INSIDE ->
      AmbientQuietContext(setOf(classKey, placeKey), "class_at_saved_place")
    classKey != null && place == SavedPlaceMatch.UNKNOWN && allowTimetableOnly ->
      AmbientQuietContext(setOf(classKey), "class_time_location_unavailable")
    place == SavedPlaceMatch.INSIDE -> AmbientQuietContext(setOf(placeKey), "saved_place")
    else -> null
  }

internal fun nextAmbientContextCheck(
  nowMs: Long, enabled: Boolean, nextClassBoundary: Long?, canCheckSavedPlace: Boolean
): Long? = if (enabled) listOfNotNull(
  nextClassBoundary?.takeIf { it > nowMs },
  (nowMs + 5 * 60_000L).takeIf { canCheckSavedPlace }
).minOrNull() else null

/** Hold a skipped or completed reduction through the same class or visit. */
internal class AmbientQuietEpisode(
  private val load: (() -> Set<String>)? = null,
  private val save: (Set<String>) -> Unit = {}
) {
  private var handled = emptySet<String>()

  fun shouldPrompt(context: AmbientQuietContext): Boolean {
    if ((load?.invoke() ?: handled).intersect(context.keys).isEmpty()) return true
    finish(context)
    return false
  }

  fun finish(context: AmbientQuietContext) {
    handled = context.keys
    save(handled)
  }

  fun clearWhenOutside(placeKey: String) {
    val previous = load?.invoke() ?: handled
    val remaining = previous - placeKey
    if (remaining != previous) {
      handled = remaining
      save(handled)
    }
  }
}

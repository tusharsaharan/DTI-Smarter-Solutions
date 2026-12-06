package app.attune.attunenative.ambient

internal enum class SavedPlaceMatch { INSIDE, OUTSIDE, UNKNOWN }

internal data class AmbientQuietContext(val keys: Set<String>, val reason: String)

internal fun ambientQuietContext(classKey: String?, placeKey: String, place: SavedPlaceMatch): AmbientQuietContext? =
  when {
    classKey != null && place == SavedPlaceMatch.INSIDE ->
      AmbientQuietContext(setOf(classKey, placeKey), "class_at_saved_place")
    classKey != null && place == SavedPlaceMatch.UNKNOWN ->
      AmbientQuietContext(setOf(classKey), "class_time_location_unavailable")
    place == SavedPlaceMatch.INSIDE -> AmbientQuietContext(setOf(placeKey), "saved_place")
    else -> null
  }

/** Hold a skipped or completed reduction through the same class or visit. */
internal class AmbientQuietEpisode {
  private var handled = emptySet<String>()

  fun shouldPrompt(context: AmbientQuietContext): Boolean {
    if (handled.intersect(context.keys).isEmpty()) return true
    handled = context.keys
    return false
  }

  fun finish(context: AmbientQuietContext) {
    handled = context.keys
  }

  fun clearWhenOutside() {
    handled = emptySet()
  }
}

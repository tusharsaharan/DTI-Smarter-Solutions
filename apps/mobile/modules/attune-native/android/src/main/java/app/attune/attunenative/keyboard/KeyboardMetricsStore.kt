package app.attune.attunenative.keyboard

import android.content.Context
import org.json.JSONObject
import java.io.File

data class KeyboardMetrics(
  val wordsTyped: Int,
  val suggestionsDisplayed: Int,
  val suggestionsAccepted: Int,
  val keystrokesSaved: Int,
  val wordsLearned: Int,
  val languageEnglish: Int,
  val languageHinglish: Int,
  val languageOther: Int
) {
  val acceptanceRate: Double
    get() = if (suggestionsDisplayed == 0) 0.0 else suggestionsAccepted.toDouble() / suggestionsDisplayed
}

class KeyboardMetricsStore(context: Context) {
  private val prefs = context.getSharedPreferences("attune_keyboard_metrics", Context.MODE_PRIVATE)

  fun recordTyping(keystrokes: Int, suggestions: Int) {
    if (keystrokes == 0 && suggestions == 0) return
    prefs.edit().apply {
      if (keystrokes > 0) putInt("keystrokes", prefs.getInt("keystrokes", 0) + keystrokes)
      if (suggestions > 0) putInt("suggestions_displayed", prefs.getInt("suggestions_displayed", 0) + suggestions)
    }.apply()
  }

  fun recordWordTyped() {
    prefs.edit().putInt("words_typed", prefs.getInt("words_typed", 0) + 1).apply()
  }

  fun recordSuggestionAccepted() {
    prefs.edit()
      .putInt("suggestions_accepted", prefs.getInt("suggestions_accepted", 0) + 1)
      .putInt("keystrokes_saved", prefs.getInt("keystrokes_saved", 0) + 4)
      .apply()
  }

  fun recordLanguage(text: String) {
    val words = text.lowercase().split(Regex("[^\\p{L}\\p{N}_]+")).filter { it.isNotBlank() }
    val hinglish = words.count { it in HINGLISH_MARKERS }
    if (words.isEmpty()) return
    val english = words.size - hinglish
    prefs.edit()
      .putInt("language_english", prefs.getInt("language_english", 0) + english)
      .putInt("language_hinglish", prefs.getInt("language_hinglish", 0) + hinglish)
      .apply()
  }

  fun read(wordsLearned: Int): KeyboardMetrics = KeyboardMetrics(
    wordsTyped = prefs.getInt("words_typed", 0),
    suggestionsDisplayed = prefs.getInt("suggestions_displayed", 0),
    suggestionsAccepted = prefs.getInt("suggestions_accepted", 0),
    keystrokesSaved = prefs.getInt("keystrokes_saved", 0),
    wordsLearned = wordsLearned,
    languageEnglish = prefs.getInt("language_english", 0),
    languageHinglish = prefs.getInt("language_hinglish", 0),
    languageOther = prefs.getInt("language_other", 0)
  )

  fun clear() {
    prefs.edit().clear().apply()
  }

  private companion object {
    val HINGLISH_MARKERS = setOf(
      "nahi", "nhi", "nai", "achha", "acha", "mujhe", "muje", "kya", "kia",
      "hain", "hai", "jaana", "jana", "karna", "batao", "kaise", "kyun",
      "ghar", "kal", "aaj", "mein", "ko", "se"
    )
  }
}

package app.attune.attunenative.keyboard

import android.content.Context
import com.wasimaster.wmkeyboard.core.prediction.PredictionNative
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal data class HinglishContext(val words: List<String>, val prefix: String) {
  companion object {
    private val word = Regex("[a-z]+(?:'[a-z]+)*|[0-9]+")

    fun from(beforeCursor: String, prefix: String): HinglishContext {
      val completed = beforeCursor.dropLast(prefix.length).lowercase()
        .substringAfterLastSentenceBoundary()
      return HinglishContext(word.findAll(completed).map { it.value }.toList().takeLast(20), prefix.lowercase())
    }

    private fun String.substringAfterLastSentenceBoundary(): String =
      substring(indexOfLast { it in ".!?\n\r" } + 1)
  }
}

/** One session owned by the IME worker. No editor content is written to disk. */
internal class HinglishPredictor private constructor(
  private val model: Long,
  private val session: Long,
  private val vocabulary: List<String>
) : AutoCloseable {
  private var lastWords: List<String>? = null

  fun suggestions(context: HinglishContext, limit: Int): List<String> {
    if (context.words.isEmpty() && context.prefix.isEmpty()) {
      clearContext()
      return emptyList()
    }
    if (context.words != lastWords) {
      // Neutral register, generic editor, Roman Hinglish language slot.
      PredictionNative.lmSetContext(session, 0, 0, 1, context.words.toTypedArray())
      lastWords = context.words
    }
    if (context.prefix.isEmpty()) {
      val result = PredictionNative.lmTop(session, 24, -8f)
      return (result[0] as Array<*>).filterIsInstance<String>()
        .filter { latinWord.matches(it) }.distinct().take(limit)
    }
    val start = vocabulary.binarySearch(context.prefix).let { if (it >= 0) it else -it - 1 }
    val matches = vocabulary.asSequence().drop(start)
      .takeWhile { it.startsWith(context.prefix) }.toList()
    if (matches.isEmpty()) return emptyList()
    val scores = PredictionNative.lmScores(session, matches.toTypedArray())
    return matches.indices.filter { scores[it].isFinite() }
      .sortedByDescending { scores[it] }.take(limit).map(matches::get)
  }

  fun clearContext() {
    if (lastWords.isNullOrEmpty()) return
    PredictionNative.lmSetContext(session, 0, 0, 1, emptyArray())
    lastWords = emptyList()
  }

  override fun close() {
    try {
      PredictionNative.lmSessionClose(session)
    } finally {
      PredictionNative.lmClose(model)
    }
  }

  companion object {
    private const val asset = "keyboard_prediction/hi_rom_context.wmlm"
    private const val sha256 = "1cfcda6b800a240f0a34db12dc1eb3f2a1e99c3fc8799f2daef21e75246b85c8"
    private val latinWord = Regex("[a-z]+(?:'[a-z]+)*")

    fun open(context: Context): HinglishPredictor {
      val file = File(context.cacheDir, "attune-hinglish-${sha256.take(12)}.wmlm")
      if (!file.isFile) {
        val staged = File.createTempFile("attune-hinglish-", ".tmp", context.cacheDir)
        try {
          val digest = MessageDigest.getInstance("SHA-256")
          context.assets.open(asset).use { input ->
            staged.outputStream().use { output ->
              java.security.DigestInputStream(input, digest).copyTo(output)
            }
          }
          check(digest.digest().joinToString("") { "%02x".format(it) } == sha256)
          if (!staged.renameTo(file)) throw IOException("Could not stage keyboard prediction model")
        } finally {
          staged.delete()
        }
      }
      val vocabulary = readVocabulary(file)
      val model = PredictionNative.lmOpen(file.path)
      check(model != 0L)
      try {
        val session = PredictionNative.lmSessionOpen(model)
        check(session != 0L)
        return HinglishPredictor(model, session, vocabulary)
      } catch (error: Throwable) {
        PredictionNative.lmClose(model)
        throw error
      }
    }

    // WMLM v1 stores the whole-word vocabulary after the padded JSON header.
    private fun readVocabulary(file: File): List<String> =
      DataInputStream(file.inputStream().buffered()).use { input ->
        check(input.readInt() == 0x574D4C4D)
        check(Integer.reverseBytes(input.readInt()) == 1)
        val headerSize = Integer.reverseBytes(input.readInt())
        check(headerSize in 1..65_536)
        check(input.skipBytes(headerSize) == headerSize)
        val words = Integer.reverseBytes(input.readInt())
        check(words in 1..100_000)
        List(words) {
          val size = java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff
          check(size in 1..512)
          ByteArray(size).also(input::readFully).toString(Charsets.UTF_8)
        }.filter { latinWord.matches(it) }.distinct().sorted()
      }
  }
}

package app.attune.attunenative.keyboard

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.view.inputmethod.EditorInfo
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class LearnedToken(val token: String, val count: Int)

class HinglishTokenLearner(private val maxTokens: Int = 2_000) {
  private val counts = linkedMapOf<String, Int>()
  private val phrases = linkedMapOf<String, Int>()

  init {
    listOf(
      "nahi", "nhi", "nai", "achha", "acha", "mujhe", "muje", "kya", "kia",
      "hain", "hai", "jaana", "jana", "karna", "batao", "kaise", "kyun",
      "ghar", "aaj", "kal", "par", "mein", "se", "aur", "ko", "nahi"
    ).forEachIndexed { index, token -> counts.putIfAbsent(token, 1 + index / 10) }
    mapOf(
      "mujhe ghar" to 3,
      "ghar jaana" to 3,
      "ghar jana" to 3,
      "kya hai" to 3,
      "kal kya" to 2,
      "kaise hain" to 2
    ).forEach { (phrase, count) -> phrases[phrase] = count }
  }

  @Synchronized
  fun learn(text: CharSequence) {
    text.toString().split(Regex("[^\\p{L}\\p{N}_']+")).asSequence()
      .map { it.trim().lowercase() }
      .filter { it.length >= 2 && it.length <= 64 }
      .forEach { token ->
        counts[token] = (counts[token] ?: 0) + 1
      }
    trim()
  }

  @Synchronized
  fun suggestions(prefix: String, limit: Int = 5): List<LearnedToken> {
    val normalized = prefix.lowercase()
    val wordMatches = counts.entries
      .filter { it.key.startsWith(normalized) }
      .sortedByDescending { it.value }
      .map { LearnedToken(it.key, it.value) }
    return wordMatches.take(limit.coerceIn(0, 20))
  }

  @Synchronized
  fun contextualSuggestions(beforeCursor: String, prefix: String, limit: Int = 5): List<LearnedToken> {
    val words = beforeCursor
      .lowercase()
      .split(Regex("[^\\p{L}\\p{N}_']+"))
      .filter { it.isNotBlank() }
      .takeLast(3)
    val contextCandidates = buildList {
      if (words.isNotEmpty()) {
        add(words.joinToString(" "))
        if (words.size >= 2) add(words.takeLast(2).joinToString(" "))
        add(words.last())
      }
    }
    val phraseMatches = contextCandidates
      .flatMap { context ->
        phrases.entries
          .filter { (phrase, _) ->
            phrase.startsWith(context + " ") &&
              (normalizedSuffix(phrase, context).startsWith(prefix.lowercase()) || prefix.isBlank())
          }
          .map { (phrase, count) ->
            LearnedToken(normalizedSuffix(phrase, context), count)
          }
      }

    val wordMatches = suggestions(prefix, limit)
    val combined = linkedMapOf<String, LearnedToken>()
    phraseMatches.forEach { combined.putIfAbsent(it.token, it) }
    wordMatches.forEach { combined.putIfAbsent(it.token, it) }
    return combined.values.take(limit.coerceIn(0, 20))
  }

  private fun normalizedSuffix(phrase: String, context: String): String =
    if (context.isBlank()) phrase else phrase.removePrefix("$context ")

  @Synchronized
  fun learnPhrase(text: String) {
    val words = text
      .lowercase()
      .split(Regex("[^\\p{L}\\p{N}_']+"))
      .filter { it.length >= 2 && it.length <= 64 }
    if (words.size >= 2) {
      for (index in 0 until words.size - 1) {
        val phrase = "${words[index]} ${words[index + 1]}"
        phrases[phrase] = (phrases[phrase] ?: 0) + 1
      }
    }
  }

  @Synchronized
  fun snapshot(): Map<String, Int> = counts.toMap()

  @Synchronized
  fun restore(values: Map<String, Int>) {
    counts.clear()
    values.forEach { (token, count) ->
      if (token.length in 2..64 && count > 0) counts[token] = count
    }
    trim()
  }

  private fun trim() {
    while (counts.size > maxTokens) {
      counts.entries.minByOrNull { it.value }?.key?.let(counts::remove) ?: break
    }
  }
}

object SecureEditorPolicy {
  fun allowsLearning(inputType: Int): Boolean {
    val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
    val isPassword = variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
      variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
      variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
      variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
    val isSensitiveText = variation == android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
      variation == android.text.InputType.TYPE_TEXT_VARIATION_URI ||
      variation == android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME
    val disablesSuggestions = inputType and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
    val disablesPersonalizedLearning = inputType and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
    return inputType != android.text.InputType.TYPE_NULL &&
      !isPassword &&
      !isSensitiveText &&
      !disablesSuggestions &&
      !disablesPersonalizedLearning
  }

  fun allowsLearning(info: EditorInfo?): Boolean {
    if (info == null) return false
    val packageName = info.packageName?.lowercase().orEmpty()
    val privatePackage = packageName.endsWith(".password") ||
      packageName.contains("password") ||
      packageName.contains("auth")
    return !privatePackage && allowsLearning(info.inputType) &&
      (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0
  }
}

class EncryptedTokenLearnerStore(context: Context) {
  private val file = File(context.filesDir, "attune_keyboard_tokens.bin")
  private val alias = "attune_keyboard_tokens"

  fun load(learner: HinglishTokenLearner) {
    if (!file.exists()) return
    runCatching {
      val bytes = file.readBytes()
      val ivLength = ByteBuffer.wrap(bytes).int
      val iv = bytes.copyOfRange(4, 4 + ivLength)
      val cipherText = bytes.copyOfRange(4 + ivLength, bytes.size)
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
      val encoded = cipher.doFinal(cipherText).toString(Charsets.UTF_8)
      val values = encoded.split('\n').asSequence()
        .filter { it.isNotBlank() }
        .mapNotNull { line ->
          val parts = line.split('\t', limit = 2)
          parts.getOrNull(0)?.let { token -> parts.getOrNull(1)?.toIntOrNull()?.let { token to it } }
        }.toMap()
      learner.restore(values)
    }.onFailure {
      // A truncated or incompatible encrypted file must not prevent the keyboard from starting.
      // Delete only the unreadable local blob; no typed text is recoverable or exported.
      clear()
    }
  }

  fun save(learner: HinglishTokenLearner) {
    runCatching {
      val plain = learner.snapshot().entries.joinToString("\n") { "${it.key}\t${it.value}" }.toByteArray()
      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      cipher.init(Cipher.ENCRYPT_MODE, key())
      val iv = cipher.iv
      val encrypted = cipher.doFinal(plain)
      file.parentFile?.mkdirs()
      file.writeBytes(ByteBuffer.allocate(4 + iv.size + encrypted.size).apply {
        putInt(iv.size)
        put(iv)
        put(encrypted)
      }.array())
    }
  }

  fun clear(): Boolean = runCatching {
    !file.exists() || file.delete()
  }.getOrDefault(false)

  private fun key(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(
      KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setUserAuthenticationRequired(false)
        .build()
    )
    return generator.generateKey()
  }
}

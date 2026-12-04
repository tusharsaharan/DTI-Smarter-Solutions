package app.attune.attunenative.notification

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts small local payloads. The Android implementation keeps its key in the Keystore. */
interface PayloadCipher {
  fun encrypt(plain: ByteArray): ByteArray
  fun decrypt(data: ByteArray): ByteArray
}

/**
 * AES-256-GCM with a random 12-byte IV per write. Layout: [ivLength:int][iv][ciphertext+tag].
 * The key provider is injected so the Keystore can hold it on a phone and tests can use a JVM key.
 */
class AesGcmPayloadCipher(private val keyProvider: () -> SecretKey) : PayloadCipher {
  override fun encrypt(plain: ByteArray): ByteArray {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, keyProvider())
    val iv = cipher.iv
    val encrypted = cipher.doFinal(plain)
    return ByteBuffer.allocate(4 + iv.size + encrypted.size).apply {
      putInt(iv.size)
      put(iv)
      put(encrypted)
    }.array()
  }

  override fun decrypt(data: ByteArray): ByteArray {
    require(data.size > 4) { "ciphertext_too_short" }
    val ivLength = ByteBuffer.wrap(data, 0, 4).int
    require(ivLength in 12..32 && data.size > 4 + ivLength) { "ciphertext_invalid_iv" }
    val iv = data.copyOfRange(4, 4 + ivLength)
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(128, iv))
    return cipher.doFinal(data, 4 + ivLength, data.size - 4 - ivLength)
  }

  private companion object {
    const val TRANSFORMATION = "AES/GCM/NoPadding"
  }
}

/**
 * One encrypted JSON document on disk, written atomically through a sibling temporary file.
 * An unreadable file (wrong key after a reinstall, truncation) is deleted rather than crashing:
 * the content is private and cannot be recovered without its key anyway.
 */
class EncryptedJsonFile(val file: File, private val cipher: PayloadCipher) {
  private val lock: Any = lockFor(file)

  fun read(): String? = synchronized(lock) {
    if (!file.exists()) return@synchronized null
    runCatching { String(cipher.decrypt(file.readBytes()), StandardCharsets.UTF_8) }
      .getOrElse {
        deleteQuietly()
        null
      }
  }

  /** Returns false (and writes nothing) if encryption is unavailable. Never falls back to plaintext. */
  fun write(json: String): Boolean = synchronized(lock) {
    val temporary = File(file.parentFile, "${file.name}.tmp")
    runCatching {
      val bytes = cipher.encrypt(json.toByteArray(StandardCharsets.UTF_8))
      file.parentFile?.mkdirs()
      FileOutputStream(temporary).use { output ->
        output.write(bytes)
        output.fd.sync()
      }
      if (!temporary.renameTo(file)) {
        if (file.exists() && !file.delete()) error("encrypted_replace_failed")
        if (!temporary.renameTo(file)) error("encrypted_rename_failed")
      }
      true
    }.getOrElse {
      temporary.delete()
      false
    }
  }

  fun delete(): Boolean = synchronized(lock) { deleteQuietly() }

  private fun deleteQuietly(): Boolean {
    File(file.parentFile, "${file.name}.tmp").delete()
    return !file.exists() || file.delete()
  }

  private companion object {
    private val locks = mutableMapOf<String, Any>()
    fun lockFor(file: File): Any = synchronized(locks) { locks.getOrPut(file.absolutePath) { Any() } }
  }
}

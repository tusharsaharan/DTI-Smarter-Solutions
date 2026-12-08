package app.attune.attunenative.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies Android Keystore token persistence, corrupt-blob recovery, and editor security policy. */
@RunWith(AndroidJUnit4::class)
class KeyboardKeystoreInstrumentedTest {
  @Test
  fun aSaveQueuedBeforeClearingCannotRestoreDeletedTokens() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val store = EncryptedTokenLearnerStore(context)
    val learner = HinglishTokenLearner().also { it.learn("kal viva") }
    val beforeClear = store.currentRevision()
    assertTrue(EncryptedTokenLearnerStore(context).clear())

    store.save(learner, beforeClear)
    val reloaded = HinglishTokenLearner()
    store.load(reloaded)
    assertEquals(0, reloaded.tokenCount())
  }

  @Test
  fun encryptedTokenStoreRoundTripsAndRecoversFromCorruption() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val store = EncryptedTokenLearnerStore(context)
    val blob = File(context.filesDir, "attune_keyboard_tokens.bin")
    store.clear()
    try {
      val learner = HinglishTokenLearner()
      learner.learn("kal viva hai bhai")
      learner.learn("kal milte hain")
      store.save(learner)
      assertTrue(blob.exists())
      assertFalse(blob.readBytes().toString(Charsets.UTF_8).contains("viva"))

      val reloaded = HinglishTokenLearner()
      store.load(reloaded)
      assertEquals(2, reloaded.suggestions("ka", 1).single().count)
      assertTrue("viva" in reloaded.snapshot())

      // Corrupt the encrypted blob and confirm load() recovers by clearing it safely.
      blob.writeBytes(byteArrayOf(0, 0, 0, 12, 1, 2, 3))
      val recovered = HinglishTokenLearner()
      store.load(recovered)
      assertTrue(recovered.snapshot().isEmpty())
      assertFalse(blob.exists())
    } finally {
      store.clear()
    }
  }

  @Test
  fun secureEditorPolicyBlocksPasswordsAndOptOutFlags() {
    val normal = InputType.TYPE_CLASS_TEXT
    val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    val optOut = InputType.TYPE_CLASS_TEXT or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    assertTrue(SecureEditorPolicy.allowsLearning(normal))
    assertFalse(SecureEditorPolicy.allowsLearning(password))
    assertFalse(SecureEditorPolicy.allowsLearning(optOut))
  }
}

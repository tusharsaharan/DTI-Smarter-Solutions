package app.attune.attunenative.keyboard

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HinglishPredictorInstrumentedTest {
  @Test
  fun bundledModelCompletesRomanHinglishAndRespondsToContext() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    HinglishPredictor.open(context).use { predictor ->
      fun suggest(text: String, prefix: String = "") =
        predictor.suggestions(HinglishContext.from(text, prefix), 3)

      assertTrue("bhai" in suggest("bha", "bha"))
      assertTrue("mai" in suggest("mai", "mai"))
      assertTrue("tum" in suggest("tum", "tum"))
      val first = suggest("karne ke ")
      val second = suggest("bhai kal ")
      assertTrue(first.isNotEmpty())
      assertTrue(second.isNotEmpty())
      assertNotEquals(first, second)
      predictor.clearContext()
      assertEquals(first, suggest("karne ke "))
    }
  }
}

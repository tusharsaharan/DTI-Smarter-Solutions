package app.attune.attunenative.notification

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the real bundled ONNX encoder + intent head on Android CPU via AssetManager. */
@RunWith(AndroidJUnit4::class)
class AndroidNotificationSemanticModelInstrumentedTest {
  @Test
  fun preparesBundledOnnxModelAndInfersEnglishAndHinglishMessages() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val model = AndroidNotificationSemanticModel(context)
    try {
      assertTrue("Expected bundled ONNX model to prepare cleanly", model.prepare())
      assertEquals("ready", NotificationSemanticRuntime.state)
      assertNull(NotificationSemanticRuntime.error)

      val promo = model.infer("FLAT 60% OFF flash sale ends tonight, use code SAVE50")
      assertNotNull(promo)
      assertEquals(NotificationIntent.PROMOTION, promo!!.intent)

      val deadline = model.infer("Assignment submission closes tonight at 11:59 pm, upload PDF now")
      assertNotNull(deadline)
      assertTrue(
        "Expected ACTION_REQUIRED or TIME_SENSITIVE, got ${deadline!!.intent}",
        deadline.intent == NotificationIntent.ACTION_REQUIRED ||
          deadline.intent == NotificationIntent.TIME_SENSITIVE
      )

      val contextual = model.inferContextual("Please?", listOf("Send me the signed viva form before 5pm"))
      assertNotNull("Expected contextual continuation match", contextual)
      assertTrue(contextual!!.contextual)

      val hinglish = model.infer("Assignment aaj raat tak submit karna hai")
      assertNotNull("Expected Hinglish deadline match", hinglish)
      assertTrue(
        "Expected ACTION_REQUIRED or TIME_SENSITIVE for Hinglish deadline, got ${hinglish!!.intent}",
        hinglish.intent == NotificationIntent.ACTION_REQUIRED ||
          hinglish.intent == NotificationIntent.TIME_SENSITIVE
      )
    } finally {
      model.close()
    }
  }
}

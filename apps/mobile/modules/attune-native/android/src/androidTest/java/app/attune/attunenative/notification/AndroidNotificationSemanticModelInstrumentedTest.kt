package app.attune.attunenative.notification

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the real bundled ONNX encoder + intent head on Android CPU via AssetManager and asserts numeric parity. */
@RunWith(AndroidJUnit4::class)
class AndroidNotificationSemanticModelInstrumentedTest {
  @Test
  fun preparesBundledOnnxModelAndMatchesDesktopNumericParityOnDevice() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val model = AndroidNotificationSemanticModel(context)
    try {
      assertTrue("Expected bundled ONNX model to prepare cleanly", model.prepare())
      assertEquals("ready", NotificationSemanticRuntime.state)
      assertNull(NotificationSemanticRuntime.error)

      // Verify full tokenizer + int8/QDQ ONNX encoder + intent head numeric parity against desktop CPU reference.
      fun assertNumericParity(
        label: String,
        match: SemanticIntentMatch?,
        expectedIntent: NotificationIntent,
        desktopSimilarity: Float,
        desktopMargin: Float,
        tolerance: Float = 0.015f
      ) {
        assertNotNull("Expected non-null match for $label", match)
        val actual = match!!
        assertEquals("Intent mismatch for $label", expectedIntent, actual.intent)
        val simDiff = abs(actual.similarity - desktopSimilarity)
        val marginDiff = abs(actual.margin - desktopMargin)
        assertTrue(
          "$label similarity drift on-device: expected=$desktopSimilarity actual=${actual.similarity} (diff=$simDiff > $tolerance)",
          simDiff <= tolerance
        )
        assertTrue(
          "$label margin drift on-device: expected=$desktopMargin actual=${actual.margin} (diff=$marginDiff > $tolerance)",
          marginDiff <= tolerance
        )
      }

      val promo = model.infer("FLAT 60% OFF flash sale ends tonight, use code SAVE50")
      assertNumericParity("promo", promo, NotificationIntent.PROMOTION, 0.99617743f, 0.9932942f)

      val deadline = model.infer("Assignment submission closes tonight at 11:59 pm, upload PDF now")
      assertNumericParity("deadline", deadline, NotificationIntent.TIME_SENSITIVE, 0.9969577f, 0.9955204f)

      val contextual = model.inferContextual("Please?", listOf("Send me the signed viva form before 5pm"))
      assertNotNull("Expected contextual continuation match", contextual)
      assertTrue(contextual!!.contextual)
      assertNumericParity("contextual", contextual, NotificationIntent.ACTION_REQUIRED, 0.9835251f, 0.9728619f)

      val hinglish = model.infer("Assignment aaj raat tak submit karna hai")
      assertNumericParity("hinglish", hinglish, NotificationIntent.ACTION_REQUIRED, 0.7622235f, 0.5444386f)

      // Gate-boundary numeric parity on-device: confirm ARM64/Android CPU stays aligned near each threshold
      // (confidence >= 0.55, margin >= 0.25, maxSupportSimilarity >= 0.30).
      fun assertDiagnosticParity(
        label: String,
        text: String,
        expectedAccepted: Boolean,
        expectedIntent: NotificationIntent,
        desktopConfidence: Float,
        desktopMargin: Float,
        desktopSupport: Float,
        tolerance: Float = 0.015f
      ) {
        val diag = model.inspectMatch(text)
        assertNotNull("Expected non-null diagnostic for $label", diag)
        val actual = diag!!
        assertEquals("Accepted gate mismatch for $label ($actual)", expectedAccepted, actual.accepted)
        assertEquals("Intent mismatch for $label", expectedIntent, actual.intent)
        assertTrue(
          "$label confidence drift: exp=$desktopConfidence act=${actual.confidence}",
          abs(actual.confidence - desktopConfidence) <= tolerance
        )
        assertTrue(
          "$label margin drift: exp=$desktopMargin act=${actual.margin}",
          abs(actual.margin - desktopMargin) <= tolerance
        )
        assertTrue(
          "$label support drift: exp=$desktopSupport act=${actual.maxSupportSimilarity}",
          abs(actual.maxSupportSimilarity - desktopSupport) <= tolerance
        )
      }

      assertDiagnosticParity(
        "ood_gate_below",
        "The weather is nice today",
        expectedAccepted = false,
        expectedIntent = NotificationIntent.INFORMATIONAL,
        desktopConfidence = 0.99595684f,
        desktopMargin = 0.9944258f,
        desktopSupport = 0.27565095f
      )
      assertDiagnosticParity(
        "margin_gate_below",
        "Check out the sunset photo",
        expectedAccepted = false,
        expectedIntent = NotificationIntent.INFORMATIONAL,
        desktopConfidence = 0.5661085f,
        desktopMargin = 0.14120793f,
        desktopSupport = 0.30036995f
      )
      assertDiagnosticParity(
        "confidence_gate_below",
        "I am feeling dizzy right now",
        expectedAccepted = false,
        expectedIntent = NotificationIntent.SAFETY_CRITICAL,
        desktopConfidence = 0.49234572f,
        desktopMargin = 0.023355067f,
        desktopSupport = 0.31467876f
      )
      assertDiagnosticParity(
        "gates_just_above",
        "Hey check out my cat video",
        expectedAccepted = true,
        expectedIntent = NotificationIntent.INFORMATIONAL,
        desktopConfidence = 0.6724979f,
        desktopMargin = 0.36719966f,
        desktopSupport = 0.35896823f
      )
    } finally {
      model.close()
    }
  }
}

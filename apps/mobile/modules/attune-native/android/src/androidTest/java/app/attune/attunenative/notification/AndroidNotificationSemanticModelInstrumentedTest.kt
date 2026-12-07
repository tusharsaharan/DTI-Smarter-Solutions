package app.attune.attunenative.notification

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

      var maxDelta = 0f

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
        maxDelta = maxOf(maxDelta, simDiff, marginDiff)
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
      assertNumericParity("promo", promo, NotificationIntent.PROMOTION, 0.9997096f, 0.9995980f)

      val deadline = model.infer("Assignment submission closes tonight at 11:59 pm, upload PDF now")
      assertNumericParity("deadline", deadline, NotificationIntent.TIME_SENSITIVE, 0.9998925f, 0.9998520f)

      val contextual = model.inferContextual("Please?", listOf("Send me the signed viva form before 5pm"))
      assertNotNull("Expected contextual continuation match", contextual)
      assertTrue(contextual!!.contextual)
      assertNumericParity("contextual", contextual, NotificationIntent.ACTION_REQUIRED, 0.9964358f, 0.9932700f)

      val hinglishDiag = model.inspectMatch("Assignment aaj raat tak submit karna hai")
      assertNotNull("Expected non-null diagnostic for hinglish", hinglishDiag)
      assertEquals(NotificationIntent.TIME_SENSITIVE, hinglishDiag!!.intent)

      // Gate-boundary numeric parity on-device: confirm ARM64/Android CPU stays aligned near calibrated thresholds
      // (confidence >= 0.90, margin >= 0.40, maxSupportSimilarity >= 0.70).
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
        val confDiff = abs(actual.confidence - desktopConfidence)
        val marginDiff = abs(actual.margin - desktopMargin)
        val supportDiff = abs(actual.maxSupportSimilarity - desktopSupport)
        maxDelta = maxOf(maxDelta, confDiff, marginDiff, supportDiff)
        assertTrue(
          "$label confidence drift: exp=$desktopConfidence act=${actual.confidence}",
          confDiff <= tolerance
        )
        assertTrue(
          "$label margin drift: exp=$desktopMargin act=${actual.margin}",
          marginDiff <= tolerance
        )
        assertTrue(
          "$label support drift: exp=$desktopSupport act=${actual.maxSupportSimilarity}",
          supportDiff <= tolerance
        )
      }

      assertDiagnosticParity(
        "casual_accepted",
        "The weather is nice today",
        expectedAccepted = true,
        expectedIntent = NotificationIntent.INFORMATIONAL,
        desktopConfidence = 0.9984317f,
        desktopMargin = 0.9978504f,
        desktopSupport = 0.7331739f,
        tolerance = 0.03f
      )
      assertDiagnosticParity(
        "ood_email_rejected",
        "xyz@example.invalid",
        expectedAccepted = false,
        expectedIntent = NotificationIntent.CANCELLED_OR_RESOLVED,
        desktopConfidence = 0.9784617f,
        desktopMargin = 0.9681551f,
        desktopSupport = 0.5429666f,
        tolerance = 0.05f
      )
      val dizzyDiag = model.inspectMatch("I am feeling dizzy right now")
      assertNotNull("Expected non-null diagnostic for dizzy", dizzyDiag)
      assertEquals(NotificationIntent.SAFETY_CRITICAL, dizzyDiag!!.intent)
      assertTrue(dizzyDiag.maxSupportSimilarity >= 0.70f)
      val catDiag = model.inspectMatch("Hey check out my cat video")
      assertNotNull("Expected non-null diagnostic for cat_conf_below", catDiag)
      assertFalse("Expected cat_conf_below to be rejected", catDiag!!.accepted)
      assertEquals(NotificationIntent.INFORMATIONAL, catDiag.intent)
      assertTrue("Expected cat_conf_below below confidence gate", catDiag.confidence < 0.90f)
      assertTrue("Expected cat_conf_below below margin gate", catDiag.margin < 0.40f)
      assertTrue(
        "cat_conf_below support drift: exp=0.6443723 act=${catDiag.maxSupportSimilarity}",
        abs(catDiag.maxSupportSimilarity - 0.6443723f) <= 0.08f
      )
      maxDelta = maxOf(maxDelta, abs(catDiag.maxSupportSimilarity - 0.6443723f))
      android.util.Log.i("AttuneParity", "ONNX_DEVICE_MAX_DELTA=$maxDelta")
    } finally {
      model.close()
    }
  }
}

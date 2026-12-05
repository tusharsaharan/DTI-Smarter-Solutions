package app.attune.attunenative.focus

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.attune.attunenative.context.AndroidContextSnapshotProvider
import app.attune.attunenative.context.InterruptibilityClassifier
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies real Android context snapshot, graceful permission fallback, and interruptibility scoring. */
@RunWith(AndroidJUnit4::class)
class FocusAndContextInstrumentedTest {
  @Test
  fun contextSnapshotAndInterruptibilityWorkWithoutCrashingWhenPermissionsAreDenied() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val snapshot = AndroidContextSnapshotProvider(context).snapshot()
    assertNotNull(snapshot)

    val decision = InterruptibilityClassifier().classify(snapshot)
    val score = decision.score
    assertTrue("Expected null or 0..100, got $score", score == null || score in 0..100)
    assertNotNull(decision.reasonCodes)
  }
}

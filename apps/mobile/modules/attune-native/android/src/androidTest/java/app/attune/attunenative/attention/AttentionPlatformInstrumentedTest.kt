package app.attune.attunenative.attention

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies UsageStats fallback and hardware sensor probing on Android 15. */
@RunWith(AndroidJUnit4::class)
class AttentionPlatformInstrumentedTest {
  @Test
  fun usageStatsAndSensorSourcesDegradeSafelyWhenAccessIsNotGranted() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val usageSource = AndroidUsageStatsSource(context)
    val evidence = usageSource.refreshAttentionEvidence()
    assertNotNull(evidence)

    val sensorSource = AndroidAttentionSensorSource(context)
    val snapshot = sensorSource.refreshSnapshot()
    assertNotNull(snapshot)
    assertNotNull(snapshot.posture)
    assertTrue(!snapshot.reliable)
  }
}

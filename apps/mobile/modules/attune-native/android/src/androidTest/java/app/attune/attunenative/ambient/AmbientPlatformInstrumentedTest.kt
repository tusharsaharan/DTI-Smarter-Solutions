package app.attune.attunenative.ambient

import android.content.Context
import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies real Android AudioManager ring-volume bounds and unavailable status fallback. */
@RunWith(AndroidJUnit4::class)
class AmbientPlatformInstrumentedTest {
  @Test
  fun audioManagerRingBoundsAreConsistentAndUnavailableStatusIsHonest() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val minVol = audio.getStreamMinVolume(AudioManager.STREAM_RING)
    val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_RING)
    assertTrue("Expected max ring volume > min ($minVol..$maxVol)", maxVol > minVol)

    val current = audio.getStreamVolume(AudioManager.STREAM_RING)
    assertTrue(current in minVol..maxVol)

    val status = AmbientStatusFactory.unavailable("microphone_permission_denied")
    assertFalse(status.running)
    assertEquals("microphone_permission_denied", status.error)
  }
}

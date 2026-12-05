package app.attune.attunenative.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeApplicationTest {
  @Test
  fun mapsFractionsOntoTheDeviceRingRange() {
    assertEquals(2, VolumeApplication.targetVolume(0.0, 2, 12))
    assertEquals(12, VolumeApplication.targetVolume(1.0, 2, 12))
    assertEquals(7, VolumeApplication.targetVolume(0.5, 2, 12))
  }

  @Test
  fun clampsFractionsNonFiniteValuesAndInvertedRanges() {
    assertEquals(2, VolumeApplication.targetVolume(-1.0, 2, 12))
    assertEquals(12, VolumeApplication.targetVolume(2.0, 2, 12))
    assertEquals(2, VolumeApplication.targetVolume(Double.NaN, 2, 12))
    assertEquals(5, VolumeApplication.targetVolume(0.5, 5, 5))
    assertEquals(7, VolumeApplication.targetVolume(0.5, 9, 5))
  }

  @Test
  fun silentVibrateAndUnknownRingerModesNeverWrite() {
    val silent = VolumeApplication.decide(9, 4, AmbientRingerMode.SILENT, false, true)
    val vibrate = VolumeApplication.decide(9, 4, AmbientRingerMode.VIBRATE, false, true)
    val unknown = VolumeApplication.decide(9, 4, AmbientRingerMode.UNKNOWN, false, true)

    assertFalse(silent.changed)
    assertEquals("ringer_mode_silent", silent.reason)
    assertFalse(vibrate.changed)
    assertEquals("ringer_mode_vibrate", vibrate.reason)
    assertFalse(unknown.changed)
    assertEquals("ringer_mode_unknown", unknown.reason)
    assertEquals(4, silent.targetVolume)
  }

  @Test
  fun headphonesAreRespectedOnlyWhenRequested() {
    val blocked = VolumeApplication.decide(9, 4, AmbientRingerMode.NORMAL, headphonesConnected = true, leaveHeadphonesAlone = true)
    val allowed = VolumeApplication.decide(9, 4, AmbientRingerMode.NORMAL, headphonesConnected = true, leaveHeadphonesAlone = false)

    assertFalse(blocked.changed)
    assertEquals("headphones_connected", blocked.reason)
    assertTrue(allowed.changed)
    assertEquals("scheduled_profile", allowed.reason)
  }

  @Test
  fun alreadyAtTargetIsANoOp() {
    val decision = VolumeApplication.decide(7, 7, AmbientRingerMode.NORMAL, false, true)

    assertFalse(decision.changed)
    assertEquals("already_at_target", decision.reason)
    assertEquals(7, decision.targetVolume)
  }

  @Test
  fun normalModeRequestsTheScheduledTarget() {
    val decision = VolumeApplication.decide(9, 4, AmbientRingerMode.NORMAL, false, true)

    assertTrue(decision.changed)
    assertEquals(9, decision.targetVolume)
    assertEquals("scheduled_profile", decision.reason)
  }

  @Test
  fun appliedWindowKeyChangesWithTargetButIsStableForTheSameTarget() {
    val profile = VolumeProfile(
      id = "p1",
      name = "Morning",
      targetVolumeFraction = 0.5,
      enabled = true,
      weekdays = listOf(1),
      startMinute = 9 * 60,
      endMinute = 17 * 60,
      priority = 0
    )

    val first = VolumeApplication.appliedWindowKey(profile, 1_000L)
    val same = VolumeApplication.appliedWindowKey(profile.copy(targetVolumeFraction = 0.5), 1_000L)
    val updated = VolumeApplication.appliedWindowKey(profile.copy(targetVolumeFraction = 0.8), 1_000L)

    assertEquals(first, same)
    assertNotEquals(first, updated)
  }
}

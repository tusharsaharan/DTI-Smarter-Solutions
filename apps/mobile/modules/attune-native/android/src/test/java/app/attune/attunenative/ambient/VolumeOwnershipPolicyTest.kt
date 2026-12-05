package app.attune.attunenative.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeOwnershipPolicyTest {
  private val noOwnership = VolumeOwnership(originalVolume = null, lastAppliedVolume = null, ownsVolume = false)
  private val owned = VolumeOwnership(originalVolume = 4, lastAppliedVolume = 9, ownsVolume = true)

  @Test
  fun firstSuccessfulWriteCapturesTheOriginalBaseline() {
    val result = VolumeOwnershipPolicy.afterWriteAttempt(
      ownership = noOwnership,
      currentBeforeWrite = 4,
      appliedVolume = 9,
      applied = true
    )

    assertEquals(VolumeOwnership(4, 9, ownsVolume = true), result)
  }

  @Test
  fun noWriteAttemptNeverEstablishesOwnership() {
    val result = VolumeOwnershipPolicy.afterWriteAttempt(
      ownership = noOwnership,
      currentBeforeWrite = 7,
      appliedVolume = 7,
      applied = false
    )

    assertFalse(result.ownsVolume)
    assertEquals(noOwnership, result)
  }

  @Test
  fun consecutiveProfilesKeepTheFirstBaselineAndUpdateLastApplied() {
    val result = VolumeOwnershipPolicy.afterWriteAttempt(
      ownership = owned,
      currentBeforeWrite = 9,
      appliedVolume = 6,
      applied = true
    )

    assertEquals(VolumeOwnership(4, 6, ownsVolume = true), result)
  }

  @Test
  fun restoreIsANoOpWhenOwnershipWasNeverEstablished() {
    val decision = VolumeOwnershipPolicy.restoreDecision(noOwnership, currentVolume = 4, ringerMode = AmbientRingerMode.NORMAL)

    assertEquals(VolumeRestoreDecision.None, decision)
  }

  @Test
  fun silentOrVibrateModesDeferRestoration() {
    val silent = VolumeOwnershipPolicy.restoreDecision(owned, currentVolume = 9, ringerMode = AmbientRingerMode.SILENT)
    val vibrate = VolumeOwnershipPolicy.restoreDecision(owned, currentVolume = 9, ringerMode = AmbientRingerMode.VIBRATE)

    assertEquals(VolumeRestoreDecision.Defer, silent)
    assertEquals(VolumeRestoreDecision.Defer, vibrate)
  }

  @Test
  fun unchangedCurrentVolumeRestoresTheOriginal() {
    val decision = VolumeOwnershipPolicy.restoreDecision(owned, currentVolume = 9, ringerMode = AmbientRingerMode.NORMAL)

    assertEquals(VolumeRestoreDecision.Restore(4), decision)
  }

  @Test
  fun manualChangeRelinquishesOwnershipWithoutOverwriting() {
    val decision = VolumeOwnershipPolicy.restoreDecision(owned, currentVolume = 6, ringerMode = AmbientRingerMode.NORMAL)

    assertEquals(VolumeRestoreDecision.Relinquish, decision)
  }

  @Test
  fun headphonesDeferRestorationWhenThePreferenceLeavesThemAlone() {
    val decision = VolumeOwnershipPolicy.restoreDecision(
      owned,
      currentVolume = 9,
      ringerMode = AmbientRingerMode.NORMAL,
      headphonesConnected = true,
      leaveHeadphonesAlone = true
    )

    assertEquals(VolumeRestoreDecision.Defer, decision)
  }

  @Test
  fun connectedHeadphonesStillRestoreWhenThePreferenceAllowsIt() {
    val decision = VolumeOwnershipPolicy.restoreDecision(
      owned,
      currentVolume = 9,
      ringerMode = AmbientRingerMode.NORMAL,
      headphonesConnected = true,
      leaveHeadphonesAlone = false
    )

    assertEquals(VolumeRestoreDecision.Restore(4), decision)
  }

  @Test
  fun aManualChangeRelinquishesEvenWhenHeadphonesAreConnected() {
    val decision = VolumeOwnershipPolicy.restoreDecision(
      owned,
      currentVolume = 6,
      ringerMode = AmbientRingerMode.NORMAL,
      headphonesConnected = true,
      leaveHeadphonesAlone = true
    )

    assertEquals(VolumeRestoreDecision.Relinquish, decision)
  }

  @Test
  fun missingBaselineRelinquishesInsteadOfGuessing() {
    val decision = VolumeOwnershipPolicy.restoreDecision(
      VolumeOwnership(originalVolume = null, lastAppliedVolume = 9, ownsVolume = true),
      currentVolume = 9,
      ringerMode = AmbientRingerMode.NORMAL
    )

    assertEquals(VolumeRestoreDecision.Relinquish, decision)
  }

  @Test
  fun successfulRestoreClearsOwnership() {
    val result = VolumeOwnershipPolicy.afterRestoreAttempt(
      ownership = owned,
      decision = VolumeRestoreDecision.Restore(4),
      writeSucceeded = true
    )

    assertEquals(noOwnership, result)
  }

  @Test
  fun failedRestoreAttemptRetainsOwnershipForTheNextReconcile() {
    val result = VolumeOwnershipPolicy.afterRestoreAttempt(
      ownership = owned,
      decision = VolumeRestoreDecision.Restore(4),
      writeSucceeded = false
    )

    assertEquals(owned, result)
  }

  @Test
  fun relinquishAndDeferTransitionsMatchTheDecision() {
    val relinquished = VolumeOwnershipPolicy.afterRestoreAttempt(owned, VolumeRestoreDecision.Relinquish, writeSucceeded = false)
    val deferred = VolumeOwnershipPolicy.afterRestoreAttempt(owned, VolumeRestoreDecision.Defer, writeSucceeded = false)
    val none = VolumeOwnershipPolicy.afterRestoreAttempt(owned, VolumeRestoreDecision.None, writeSucceeded = false)

    assertEquals(noOwnership, relinquished)
    assertEquals(owned, deferred)
    assertEquals(owned, none)
    assertTrue(VolumeOwnershipPolicy.cleared().ownsVolume.not())
  }
}

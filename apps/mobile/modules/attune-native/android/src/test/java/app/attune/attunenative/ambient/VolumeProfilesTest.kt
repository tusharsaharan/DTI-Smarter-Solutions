package app.attune.attunenative.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class VolumeProfilesTest {
  private val zone: ZoneId = ZoneId.of("America/New_York")

  private fun profile(
    id: String = "p1",
    name: String = id,
    weekdays: List<Int> = listOf(1, 2, 3, 4, 5),
    startMinute: Int = 9 * 60,
    endMinute: Int = 17 * 60,
    priority: Int = 5,
    enabled: Boolean = true,
    target: Double = 0.5
  ) = VolumeProfile(id, name, target, enabled, weekdays, startMinute, endMinute, priority)

  @Test
  fun sanitizeDropsIncompleteRecordsInsteadOfInventingDefaults() {
    val raw = """
      [
        {"id":"p1","name":"Morning","targetVolumeFraction":0.4,"enabled":true,"weekdays":[1],"startMinute":540,"endMinute":600,"priority":0},
        {"id":"p2","name":"Missing enabled","targetVolumeFraction":0.4,"weekdays":[1],"startMinute":540,"endMinute":600,"priority":0}
      ]
    """.trimIndent()

    val profiles = decodeVolumeProfiles(raw)

    assertEquals(1, profiles.size)
    assertEquals("p1", profiles[0].id)
  }

  @Test
  fun sanitizeNormalizesNamesWeekdaysAndTarget() {
    val raw = """
      [
        {"id":"p1","name":"  Morning  ","targetVolumeFraction":0.555,"enabled":true,"weekdays":[3,1,3],"startMinute":540,"endMinute":600,"priority":0},
        {"id":"p1","name":"Duplicate","targetVolumeFraction":0.5,"enabled":true,"weekdays":[2],"startMinute":600,"endMinute":660,"priority":0}
      ]
    """.trimIndent()

    val profiles = decodeVolumeProfiles(raw)

    assertEquals(1, profiles.size)
    assertEquals("Morning", profiles[0].name)
    assertEquals(listOf(1, 3), profiles[0].weekdays)
    assertEquals(0.56, profiles[0].targetVolumeFraction, 0.0)
  }

  @Test
  fun validateRejectsOutOfRangeFields() {
    assertNotNull(validateVolumeProfile(profile(target = 1.5)))
    assertNotNull(validateVolumeProfile(profile(weekdays = emptyList())))
    assertNotNull(validateVolumeProfile(profile(weekdays = listOf(1, 1))))
    assertNotNull(validateVolumeProfile(profile(startMinute = 600, endMinute = 600)))
    assertNotNull(validateVolumeProfile(profile(priority = 11)))
    assertNull(validateVolumeProfile(profile()))
  }

  @Test
  fun resolvesNormalWindow() {
    val active = VolumeProfileResolver.resolve(listOf(profile(id = "work")), 1767632400000L, zone)

    assertNotNull(active)
    assertEquals("work", active?.profile?.id)
    assertEquals(1767621600000L, active?.startAt)
    assertEquals(1767650400000L, active?.endAt)
  }

  @Test
  fun resolvesOvernightWindowOwnedByStartDay() {
    val active = VolumeProfileResolver.resolve(
      listOf(profile(id = "night", weekdays = listOf(5), startMinute = 22 * 60, endMinute = 2 * 60)),
      1768024800000L,
      zone
    )

    assertNotNull(active)
    assertEquals(1768014000000L, active?.startAt)
    assertEquals(1768028400000L, active?.endAt)
  }

  @Test
  fun highestPriorityWinsOverlappingWindows() {
    val active = VolumeProfileResolver.resolve(
      listOf(
        profile(id = "wide", weekdays = listOf(1), startMinute = 9 * 60, endMinute = 17 * 60, priority = 2),
        profile(id = "narrow", weekdays = listOf(1), startMinute = 10 * 60, endMinute = 11 * 60, priority = 7)
      ),
      1767627000000L,
      zone
    )

    assertEquals("narrow", active?.profile?.id)
    assertEquals(1767625200000L, active?.startAt)
    assertEquals(1767628800000L, active?.endAt)
  }

  @Test
  fun springForwardGapClampsToTransitionInstant() {
    // 02:00 EST jumps to 03:00 EDT on 2026-03-08. The transition instant is 07:00 UTC.
    val start = VolumeProfileResolver.localMinuteInstant(LocalDate.of(2026, 3, 8), 2 * 60 + 30, zone)
    assertEquals(1772953200000L, start)

    val active = VolumeProfileResolver.resolve(
      listOf(profile(id = "spring", weekdays = listOf(7), startMinute = 2 * 60, endMinute = 4 * 60)),
      1772955000000L,
      zone
    )
    assertEquals(1772953200000L, active?.startAt)
    assertEquals(1772956800000L, active?.endAt)
  }

  @Test
  fun fallBackOverlapUsesEarlierOccurrence() {
    // 01:30 happens twice on 2026-11-01; the first occurrence is 05:30 UTC.
    val start = VolumeProfileResolver.localMinuteInstant(LocalDate.of(2026, 11, 1), 1 * 60 + 30, zone)
    assertEquals(1793511000000L, start)

    val active = VolumeProfileResolver.resolve(
      listOf(profile(id = "fall", weekdays = listOf(7), startMinute = 1 * 60, endMinute = 2 * 60)),
      1793511000000L,
      zone
    )
    assertEquals(1793509200000L, active?.startAt)
    assertEquals(1793516400000L, active?.endAt)
  }

  @Test
  fun windowWhollyInsideSpringGapCollapses() {
    val active = VolumeProfileResolver.resolve(
      listOf(profile(id = "gap", weekdays = listOf(7), startMinute = 2 * 60, endMinute = 2 * 60 + 30)),
      1772954100000L,
      zone
    )

    assertNull(active)
  }

  @Test
  fun encodeDecodeRoundTripsCanonicalProfiles() {
    val original = listOf(profile(id = "p1", weekdays = listOf(5, 1), target = 0.555))

    val decoded = decodeVolumeProfiles(encodeVolumeProfiles(original))

    assertEquals(1, decoded.size)
    assertEquals("p1", decoded[0].id)
    assertEquals(listOf(1, 5), decoded[0].weekdays)
    assertEquals(0.56, decoded[0].targetVolumeFraction, 0.0)
  }

  @Test
  fun syncRejectsMalformedPayloadWithoutOverwritingStoredProfiles() {
    val persistence = MemoryPersistence(listOf(profile(id = "keep")))

    val malformed = syncVolumeProfiles("{not json", persistence)
    val nonArray = syncVolumeProfiles("{\"id\":\"p1\"}", persistence)
    val allInvalid = syncVolumeProfiles("[{\"id\":\"p1\"}]", persistence)

    assertFalse(malformed.ok)
    assertEquals("invalid_payload", malformed.error)
    assertFalse(nonArray.ok)
    assertFalse(allInvalid.ok)
    assertEquals("no_valid_profiles", allInvalid.error)
    assertEquals(listOf("keep"), persistence.stored.map { it.id })
    assertEquals(0, persistence.writes)
  }

  @Test
  fun syncPersistsSanitizedProfiles() {
    val persistence = MemoryPersistence()

    val result = syncVolumeProfiles(
      "[{\"id\":\"p1\",\"name\":\" Morning \",\"targetVolumeFraction\":0.555,\"enabled\":true,\"weekdays\":[3,1,3],\"startMinute\":540,\"endMinute\":600,\"priority\":0}]",
      persistence
    )

    assertTrue(result.ok)
    assertEquals(1, result.count)
    assertEquals(1, persistence.writes)
    assertEquals("Morning", persistence.stored[0].name)
    assertEquals(listOf(1, 3), persistence.stored[0].weekdays)
    assertEquals(0.56, persistence.stored[0].targetVolumeFraction, 0.0)
  }

  @Test
  fun instantEqualToStartIsActiveAndEndIsInactive() {
    val scheduled = listOf(profile(id = "work"))

    assertNotNull(VolumeProfileResolver.resolve(scheduled, 1767621600000L, zone))
    assertNull(VolumeProfileResolver.resolve(scheduled, 1767650400000L, zone))
  }

  @Test
  fun equalPriorityPrefersTheLaterStart() {
    val active = VolumeProfileResolver.resolve(
      listOf(
        profile(id = "wide", weekdays = listOf(1), startMinute = 9 * 60, endMinute = 17 * 60, priority = 5),
        profile(id = "narrow", weekdays = listOf(1), startMinute = 10 * 60, endMinute = 11 * 60, priority = 5)
      ),
      1767627000000L,
      zone
    )

    assertEquals("narrow", active?.profile?.id)
    assertEquals(1767625200000L, active?.startAt)
  }

  @Test
  fun equalPriorityAndStartPrefersSmallerId() {
    val active = VolumeProfileResolver.resolve(
      listOf(
        profile(id = "b", weekdays = listOf(1), startMinute = 10 * 60, endMinute = 11 * 60, priority = 5),
        profile(id = "a", weekdays = listOf(1), startMinute = 10 * 60, endMinute = 11 * 60, priority = 5)
      ),
      1767627000000L,
      zone
    )

    assertEquals("a", active?.profile?.id)
  }

  @Test
  fun duplicateIdsAreRemovedDuringSanitization() {
    val sanitized = sanitizeVolumeProfiles(
      listOf(
        profile(id = "p1", name = "First"),
        profile(id = "p1", name = "Second")
      )
    )

    assertEquals(1, sanitized.size)
    assertEquals("First", sanitized[0].name)
  }

  @Test
  fun moreThanMaxProfilesAreCappedAt32() {
    val sanitized = sanitizeVolumeProfiles((0 until 40).map { profile(id = "p$it") })

    assertEquals(MAX_VOLUME_PROFILES, sanitized.size)
    assertEquals("p31", sanitized.last().id)
  }

  @Test
  fun syncingEmptyArrayClearsStoredProfiles() {
    val persistence = MemoryPersistence(listOf(profile(id = "keep")))

    val result = syncVolumeProfiles("[]", persistence)

    assertTrue(result.ok)
    assertEquals(0, result.count)
    assertTrue(persistence.stored.isEmpty())
    assertEquals(1, persistence.writes)
  }

  @Test
  fun mixedValidAndInvalidEntriesMatchTypeScriptSanitizer() {
    val raw = """
      [
        {"id":"p1","name":"Valid","targetVolumeFraction":0.4,"enabled":true,"weekdays":[1],"startMinute":540,"endMinute":600,"priority":0},
        {"id":"p2","name":"BadTarget","targetVolumeFraction":2.0,"enabled":true,"weekdays":[1],"startMinute":540,"endMinute":600,"priority":0},
        {"id":"p1","name":"Duplicate","targetVolumeFraction":0.4,"enabled":true,"weekdays":[1],"startMinute":540,"endMinute":600,"priority":0},
        {"id":"p3","name":"MissingEnabled","targetVolumeFraction":0.4,"weekdays":[1],"startMinute":540,"endMinute":600,"priority":0}
      ]
    """.trimIndent()

    val sanitized = decodeVolumeProfiles(raw)

    assertEquals(1, sanitized.size)
    assertEquals("p1", sanitized[0].id)
    assertEquals("Valid", sanitized[0].name)
  }

  @Test
  fun nextBoundaryReturnsStartThenEndOfTheSameWindow() {
    val profiles = listOf(profile(id = "work"))

    assertEquals(1767621600000L, VolumeProfileResolver.nextBoundary(profiles, 1767618000000L, zone))
    assertEquals(1767650400000L, VolumeProfileResolver.nextBoundary(profiles, 1767632400000L, zone))
  }

  @Test
  fun nextBoundaryAtExactEndMovesToTheFollowingStart() {
    assertEquals(
      1767708000000L,
      VolumeProfileResolver.nextBoundary(listOf(profile(id = "work")), 1767650400000L, zone)
    )
  }

  @Test
  fun nextBoundaryHandlesOvernightWindow() {
    val profiles = listOf(
      profile(id = "night", weekdays = listOf(5), startMinute = 22 * 60, endMinute = 2 * 60)
    )

    assertEquals(1768028400000L, VolumeProfileResolver.nextBoundary(profiles, 1768024800000L, zone))
  }

  @Test
  fun nextBoundaryIsDstSafeAcrossSpringGapAndFallBack() {
    val spring = listOf(
      profile(id = "spring", weekdays = listOf(7), startMinute = 2 * 60, endMinute = 4 * 60)
    )
    assertEquals(1772953200000L, VolumeProfileResolver.nextBoundary(spring, 1772952000000L, zone))
    assertEquals(1772956800000L, VolumeProfileResolver.nextBoundary(spring, 1772955000000L, zone))

    val fall = listOf(
      profile(id = "fall", weekdays = listOf(7), startMinute = 1 * 60, endMinute = 3 * 60)
    )
    assertEquals(1793520000000L, VolumeProfileResolver.nextBoundary(fall, 1793511000000L, zone))
  }

  @Test
  fun nextBoundarySkipsWindowsThatCollapseInTheGap() {
    val gap = listOf(
      profile(id = "gap", weekdays = listOf(7), startMinute = 2 * 60 + 10, endMinute = 2 * 60 + 20)
    )

    // The 2026-03-08 window does not exist, so the next real boundary is the following Sunday.
    assertEquals(1773555000000L, VolumeProfileResolver.nextBoundary(gap, 1772946000000L, zone))
  }

  @Test
  fun nextBoundaryIgnoresDisabledProfilesAndEmptyLists() {
    assertNull(VolumeProfileResolver.nextBoundary(emptyList(), 1767632400000L, zone))
    assertNull(
      VolumeProfileResolver.nextBoundary(
        listOf(profile(id = "work", enabled = false)),
        1767632400000L,
        zone
      )
    )
  }

  @Test
  fun nextBoundaryPicksEarliestUpcomingChangeAcrossProfiles() {
    val profiles = listOf(
      profile(id = "a", weekdays = listOf(1), startMinute = 9 * 60, endMinute = 12 * 60, priority = 1),
      profile(id = "b", weekdays = listOf(1), startMinute = 13 * 60, endMinute = 17 * 60, priority = 1)
    )

    assertEquals(1767632400000L, VolumeProfileResolver.nextBoundary(profiles, 1767625200000L, zone))
  }

  private class MemoryPersistence(var stored: List<VolumeProfile> = emptyList()) : VolumeProfilePersistence {
    var writes = 0

    override fun read(): List<VolumeProfile> = stored

    override fun write(profiles: List<VolumeProfile>): Boolean {
      stored = profiles
      writes += 1
      return true
    }
  }
}

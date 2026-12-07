package app.attune.attunenative.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientQuietContextTest {
  @Test
  fun usesTimetableWhenLocationIsUnknownButRespectsFreshOutsideEvidence() {
    assertEquals("class_time_location_unavailable", ambientQuietContext("class:1", "place:1", SavedPlaceMatch.UNKNOWN)?.reason)
    assertEquals("class_at_saved_place", ambientQuietContext("class:1", "place:1", SavedPlaceMatch.INSIDE)?.reason)
    assertNull(ambientQuietContext("class:1", "place:1", SavedPlaceMatch.OUTSIDE))
    assertNull(ambientQuietContext(null, "place:1", SavedPlaceMatch.UNKNOWN))
    assertNull(ambientQuietContext("class:1", "place:1", SavedPlaceMatch.UNKNOWN, allowTimetableOnly = false))
  }

  @Test
  fun schedulesOnlyEnabledContextAndPicksClassBoundaryOverLaterPlaceCheck() {
    assertNull(nextAmbientContextCheck(1_000, false, 2_000, true))
    assertNull(nextAmbientContextCheck(1_000, true, 900, false))
    assertEquals(2_000L, nextAmbientContextCheck(1_000, true, 2_000, true))
    assertEquals(301_000L, nextAmbientContextCheck(1_000, true, null, true))
  }

  @Test
  fun stopCoversCurrentClassAndVisitAndAllowsANewVisit() {
    val episode = AmbientQuietEpisode()
    val inClass = requireNotNull(ambientQuietContext("class:1", "place:1", SavedPlaceMatch.INSIDE))
    val afterClass = requireNotNull(ambientQuietContext(null, "place:1", SavedPlaceMatch.INSIDE))
    assertTrue(episode.shouldPrompt(inClass))
    episode.finish(inClass)
    assertFalse(episode.shouldPrompt(inClass))
    assertFalse(episode.shouldPrompt(afterClass))
    episode.clearWhenOutside("place:1")
    assertTrue(episode.shouldPrompt(afterClass))
  }

  @Test
  fun aDifferentClassCanPromptAgainWithoutLocation() {
    val episode = AmbientQuietEpisode()
    episode.finish(requireNotNull(ambientQuietContext("class:1", "place:1", SavedPlaceMatch.UNKNOWN)))
    assertTrue(episode.shouldPrompt(requireNotNull(ambientQuietContext("class:2", "place:1", SavedPlaceMatch.UNKNOWN))))
  }

  @Test
  fun restoredEpisodeDoesNotRepeatTheWarningAfterProcessRestart() {
    var saved = emptySet<String>()
    val quiet = requireNotNull(ambientQuietContext("class:1", "place:1", SavedPlaceMatch.INSIDE))
    AmbientQuietEpisode({ saved }, { saved = it }).finish(quiet)
    assertFalse(AmbientQuietEpisode({ saved }, { saved = it }).shouldPrompt(quiet))
  }
}

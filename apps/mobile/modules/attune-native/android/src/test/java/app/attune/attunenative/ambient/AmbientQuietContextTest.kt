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
    episode.clearWhenOutside()
    assertTrue(episode.shouldPrompt(afterClass))
  }

  @Test
  fun aDifferentClassCanPromptAgainWithoutLocation() {
    val episode = AmbientQuietEpisode()
    episode.finish(requireNotNull(ambientQuietContext("class:1", "place:1", SavedPlaceMatch.UNKNOWN)))
    assertTrue(episode.shouldPrompt(requireNotNull(ambientQuietContext("class:2", "place:1", SavedPlaceMatch.UNKNOWN))))
  }
}

package app.attune.attunenative.notification

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationMetaRankerTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun findRepoRoot(): File {
    var dir = File(".").absoluteFile
    while (dir.parentFile != null) {
      if (File(dir, "models/notification/ranker_golden.json").exists()) return dir
      dir = dir.parentFile!!
    }
    error("Could not locate repo root with models/notification/ranker_golden.json")
  }

  @Test
  fun bundledLightGbmMetaRankerMatchesManifestAndPythonGoldenParity() {
    val manifest = JSONObject(
      context.assets.open("notification_semantics/manifest.json").bufferedReader().readText()
    )
    val rankerBytes = context.assets.open("notification_semantics/ranker_head.json").readBytes()
    val info = manifest.getJSONObject("files").getJSONObject("ranker_head.json")
    assertEquals(info.getString("sha256"), sha256(rankerBytes))
    assertEquals(info.getLong("bytes"), rankerBytes.size.toLong())

    val ranker = NotificationMetaRanker.fromJson(rankerBytes.decodeToString())
    val goldenFile = File(findRepoRoot(), "models/notification/ranker_golden.json")
    val golden = JSONObject(goldenFile.readText())
    assertEquals(info.getString("sha256"), golden.getString("ranker_sha256"))

    val cases = golden.getJSONArray("cases")
    assertTrue(cases.length() >= 6)
    for (i in 0 until cases.length()) {
      val item = cases.getJSONObject(i)
      val arr = item.getJSONArray("features")
      val features = FloatArray(arr.length()) { arr.getDouble(it).toFloat() }
      val pred = ranker.predict(features)
      val expectedProb = item.getDouble("expectedProbability")
      assertTrue(
        "${item.getString("id")} prob=${pred.probability} expected=$expectedProb",
        abs(pred.probability - expectedProb) < 1e-4
      )
      assertEquals(item.getString("id"), item.getInt("expectedScore"), pred.score)
    }
  }

  @Test
  fun scorerWithMetaRankerPreservesSafetyFloorsAndUserRules() {
    val rankerBytes = context.assets.open("notification_semantics/ranker_head.json").readBytes()
    val ranker = NotificationMetaRanker.fromJson(rankerBytes.decodeToString())
    val scorer = NotificationScorer { ranker }

    val safetyMeaning = NotificationMeaningEvidence(
      NotificationIntent.SAFETY_CRITICAL,
      UrgencySignals(explicitUrgency = true, timeSensitive = true),
      0.92f,
      false,
      listOf("present_safety_concern")
    )
    val safetyScore = scorer.scoreGuarded(
      safetyMeaning, "I cannot breathe", SenderTier.UNKNOWN, PersonalSignal.NONE,
      ChatRule.QUIET, SourceAppCategory.MESSAGING, NotificationContextSignal(calendarBusy = true)
    )
    assertTrue(safetyScore.points >= 90)
    assertTrue("meta_ranker_gbdt" in safetyScore.reasonCodes)

    val infoMeaning = NotificationMeaningEvidence(
      NotificationIntent.INFORMATIONAL,
      UrgencySignals(),
      0.85f,
      false,
      listOf("routine_acknowledgment")
    )
    val quietScore = scorer.scoreGuarded(
      infoMeaning, "Thanks!", SenderTier.UNKNOWN, PersonalSignal.NONE,
      ChatRule.QUIET, SourceAppCategory.SOCIAL, NotificationContextSignal()
    )
    assertTrue(quietScore.points <= NotificationScorer.QUIET_CEILING)

    val alwaysPriorityScore = scorer.scoreGuarded(
      infoMeaning, "Thanks!", SenderTier.UNKNOWN, PersonalSignal.NONE,
      ChatRule.ALWAYS_PRIORITY, SourceAppCategory.MESSAGING, NotificationContextSignal()
    )
    assertTrue(alwaysPriorityScore.points >= NotificationScorer.ALWAYS_PRIORITY_FLOOR)
  }
}

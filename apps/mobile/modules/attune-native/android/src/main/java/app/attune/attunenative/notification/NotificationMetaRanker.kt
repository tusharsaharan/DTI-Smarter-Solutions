package app.attune.attunenative.notification

import org.json.JSONObject
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Pure Kotlin LightGBM tree-ensemble evaluator for Priority Inbox meta-ranking.
 * Evaluated strictly on-device over derived numeric features (zero raw text).
 */
class NotificationMetaRanker(
  private val featureNames: List<String>,
  private val baseScore: Float,
  private val trees: List<Tree>
) {
  data class Tree(
    val splitFeature: IntArray,
    val threshold: FloatArray,
    val defaultLeft: BooleanArray,
    val leftChild: IntArray,
    val rightChild: IntArray,
    val leafValue: FloatArray
  ) {
    fun evaluate(features: FloatArray, featureContribs: FloatArray? = null): Float {
      var node = 0
      var currentValue = 0f
      // Internal nodes have leftChild[node] >= 0; leaves have leftChild[node] < 0.
      while (leftChild[node] >= 0) {
        val f = splitFeature[node]
        val v = features[f]
        val goLeft = if (!v.isFinite()) defaultLeft[node] else v <= threshold[node]
        val next = if (goLeft) leftChild[node] else rightChild[node]
        if (featureContribs != null) {
          val nextVal = if (leftChild[next] < 0) leafValue[next] else 0f
          if (leftChild[next] < 0) {
            featureContribs[f] += (nextVal - currentValue)
          }
          currentValue = nextVal
        }
        node = next
      }
      return leafValue[node]
    }
  }

  data class Prediction(
    val probability: Double,
    val score: Int,
    val featureContributions: FloatArray
  )

  fun predict(features: FloatArray): Prediction {
    require(features.size == featureNames.size) {
      "Expected ${featureNames.size} features, got ${features.size}"
    }
    var margin = baseScore.toDouble()
    val contribs = FloatArray(features.size)
    for (tree in trees) {
      margin += tree.evaluate(features, contribs).toDouble()
    }
    val clamped = margin.coerceIn(-30.0, 30.0)
    val prob = 1.0 / (1.0 + exp(-clamped))
    return Prediction(
      probability = prob,
      score = (prob * 100.0).roundToInt().coerceIn(0, 100),
      featureContributions = contribs
    )
  }

  companion object {
    val FEATURE_NAMES = listOf(
      "p_action", "p_safety", "p_time", "p_cancelled", "p_info", "p_promo",
      "semantic_confidence", "semantic_margin",
      "rule_is_safety", "rule_is_time", "rule_is_action", "rule_is_low_priority",
      "rule_abstain", "has_deadline_or_urgency", "is_email",
      "sender_tier_norm", "personal_lean_norm", "app_prior_norm"
    )

    fun fromJson(raw: String): NotificationMetaRanker {
      val root = JSONObject(raw)
      val namesJson = root.getJSONArray("featureNames")
      val names = List(namesJson.length()) { namesJson.getString(it) }
      require(names == FEATURE_NAMES) { "Unexpected meta-ranker feature schema" }
      val base = root.getDouble("baseScore").toFloat()
      val treesJson = root.getJSONArray("trees")
      val parsedTrees = List(treesJson.length()) { idx ->
        val t = treesJson.getJSONObject(idx)
        val sf = t.getJSONArray("splitFeature")
        val th = t.getJSONArray("threshold")
        val dl = t.getJSONArray("defaultLeft")
        val lc = t.getJSONArray("leftChild")
        val rc = t.getJSONArray("rightChild")
        val lv = t.getJSONArray("leafValue")
        val n = lc.length()
        Tree(
          splitFeature = IntArray(n) { sf.getInt(it) },
          threshold = FloatArray(n) { th.getDouble(it).toFloat() },
          defaultLeft = BooleanArray(n) { dl.getBoolean(it) },
          leftChild = IntArray(n) { lc.getInt(it) },
          rightChild = IntArray(n) { rc.getInt(it) },
          leafValue = FloatArray(n) { lv.getDouble(it).toFloat() }
        )
      }
      return NotificationMetaRanker(names, base, parsedTrees)
    }

    fun buildFeatures(
      meaning: NotificationMeaningEvidence,
      understanding: MessageUnderstanding,
      tier: SenderTier,
      personal: PersonalSignal,
      app: SourceAppCategory,
      semanticProbs: FloatArray? = null,
      semanticMargin: Float = 0f
    ): FloatArray {
      val probs = if (semanticProbs != null && semanticProbs.size == 6) semanticProbs else FloatArray(6).also {
        if (!meaning.abstain) {
          when (meaning.intent) {
            NotificationIntent.ACTION_REQUIRED -> it[0] = meaning.confidence
            NotificationIntent.SAFETY_CRITICAL -> it[1] = meaning.confidence
            NotificationIntent.TIME_SENSITIVE -> it[2] = meaning.confidence
            NotificationIntent.CANCELLED_OR_RESOLVED -> it[3] = meaning.confidence
            NotificationIntent.INFORMATIONAL -> it[4] = meaning.confidence
            NotificationIntent.PROMOTION -> it[5] = meaning.confidence
            NotificationIntent.UNCERTAIN -> Unit
          }
        }
      }
      val hasDeadlineOrUrgency = meaning.urgency.deadline ||
        meaning.urgency.explicitUrgency ||
        meaning.urgency.timeSensitive ||
        understanding.hasStrongSignal
      return floatArrayOf(
        probs[0], probs[1], probs[2], probs[3], probs[4], probs[5],
        if (meaning.abstain) 0f else meaning.confidence,
        semanticMargin,
        if (!meaning.abstain && meaning.intent == NotificationIntent.SAFETY_CRITICAL) 1f else 0f,
        if (!meaning.abstain && meaning.intent == NotificationIntent.TIME_SENSITIVE) 1f else 0f,
        if (!meaning.abstain && meaning.intent == NotificationIntent.ACTION_REQUIRED) 1f else 0f,
        if (!meaning.abstain && meaning.intent in setOf(NotificationIntent.PROMOTION, NotificationIntent.CANCELLED_OR_RESOLVED)) 1f else 0f,
        if (meaning.abstain) 1f else 0f,
        if (hasDeadlineOrUrgency) 1f else 0f,
        if (app == SourceAppCategory.EMAIL) 1f else 0f,
        (tier.points / 18f).coerceIn(0f, 1f),
        (personal.points / 20f).coerceIn(-1f, 1f),
        (app.points / 10f).coerceIn(-1f, 0f)
      )
    }
  }
}

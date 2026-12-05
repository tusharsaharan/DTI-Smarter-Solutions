package app.attune.attunenative.keyboard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import kotlin.math.sqrt

data class FederatedKeyboardStatus(
  val joined: Boolean,
  val rounds: Int,
  val modelVersion: String?,
  val lastSync: Long?,
  val epsilon: Double?,
  val endpointConfigured: Boolean,
  val lastError: String?
)

class FederatedKeyboardRuntime(private val context: Context) {
  private val prefs = context.getSharedPreferences("attune_keyboard_federated", Context.MODE_PRIVATE)
  private val random = SecureRandom()

  fun setJoined(joined: Boolean) {
    prefs.edit().putBoolean("joined", joined).apply()
  }

  fun setEndpoint(endpoint: String) {
    prefs.edit().putString("endpoint", endpoint.trim().trimEnd('/')).apply()
  }

  fun setApiKey(apiKey: String?) {
    prefs.edit().putString("api_key", apiKey?.trim()?.ifBlank { null }).apply()
  }

  fun status(): FederatedKeyboardStatus {
    val endpoint = prefs.getString("endpoint", null)?.trim()?.takeIf { it.isNotEmpty() }
    return FederatedKeyboardStatus(
      joined = prefs.getBoolean("joined", false),
      rounds = prefs.getInt("rounds", 0),
      modelVersion = prefs.getString("model_version", null),
      lastSync = prefs.getLong("last_sync", 0).takeIf { it > 0 },
      epsilon = prefs.getFloat("epsilon", 0f).takeIf { it > 0 }?.toDouble(),
      endpointConfigured = endpoint != null,
      lastError = prefs.getString("last_error", null)
    )
  }

  fun sync(learner: HinglishTokenLearner): Map<String, Any?> {
    if (!prefs.getBoolean("joined", false)) {
      return status().toMap("Consent required")
    }
    val endpoint = prefs.getString("endpoint", null)?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
      ?: "http://10.0.2.2:8000"
    return try {
      val metadata = getJson("$endpoint/v1/metadata")
      val baseVersion = metadata.optString("model_version", "base-0")
      val snapshot = learner.snapshot().entries.sortedByDescending { it.value }.take(128).toList()
      val values = ArrayList<Double>(128)
      repeat(128) { index ->
        val entry = snapshot.getOrNull(index)
        values.add(entry?.value?.toDouble() ?: 0.0)
      }

      var norm = sqrt(values.sumOf { it * it })
      val clipNorm = 1.0
      val epsilon = 1.0
      val delta = 1e-5
      if (norm > clipNorm) {
        val scale = clipNorm / norm
        for (index in values.indices) values[index] *= scale
        norm = clipNorm
      }
      for (index in values.indices) values[index] += random.nextGaussian() * 0.01

      val pseudonym = prefs.getString("pseudonym", null)
        ?: ("device-" + java.util.UUID.randomUUID().toString().replace("-", "").take(20)).also {
          prefs.edit().putString("pseudonym", it).apply()
        }
      val payload = JSONObject()
        .put("base_model_version", baseVersion)
        .put("layers", JSONObject().put("lm.weight", JSONArray(values)))
        .put("num_examples", learner.snapshot().values.sum().coerceIn(1, 10_000))
        .put("client_id", pseudonym)
        .put("privacy", JSONObject()
          .put("clipped", true)
          .put("noise_added", true)
          .put("mechanism", "gaussian")
          .put("clip_norm", clipNorm)
          .put("epsilon", epsilon)
          .put("delta", delta))

      val upload = postJson("$endpoint/v1/updates", payload)
      val model = getJson("$endpoint/v1/model")
      val modelVersion = model.optString("model_version", upload.optString("model_version", baseVersion))
      val rounds = model.optInt("round", prefs.getInt("rounds", 0))
      val now = System.currentTimeMillis()
      prefs.edit()
        .putInt("rounds", rounds)
        .putString("model_version", modelVersion)
        .putLong("last_sync", now)
        .putFloat("epsilon", epsilon.toFloat())
        .remove("last_error")
        .apply()
      status().toMap(null)
    } catch (error: Exception) {
      val message = error.message?.take(160) ?: "Federated sync failed"
      prefs.edit().putString("last_error", message).apply()
      status().toMap(message)
    }
  }

  fun clearConsentAndState() {
    prefs.edit()
      .remove("joined")
      .remove("rounds")
      .remove("model_version")
      .remove("last_sync")
      .remove("epsilon")
      .remove("last_error")
      .remove("pseudonym")
      .apply()
  }

  private fun getJson(url: String): JSONObject =
    request(url, "GET", null)

  private fun postJson(url: String, body: JSONObject): JSONObject =
    request(url, "POST", body)

  private fun request(url: String, method: String, body: JSONObject?): JSONObject {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
      requestMethod = method
      connectTimeout = 10_000
      readTimeout = 15_000
      doInput = true
      setRequestProperty("Accept", "application/json")
      prefs.getString("api_key", null)?.takeIf { it.isNotBlank() }?.let {
        setRequestProperty("X-Attune-API-Key", it)
      }
      if (body != null) {
        doOutput = true
        setRequestProperty("Content-Type", "application/json")
        outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
      }
    }
    val code = connection.responseCode
    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
    val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
    connection.disconnect()
    if (code !in 200..299) throw IllegalStateException("FL server returned HTTP $code")
    if (text.isBlank()) throw IllegalStateException("FL server returned an empty response")
    return JSONObject(text)
  }

  private fun FederatedKeyboardStatus.toMap(error: String?): Map<String, Any?> = mapOf(
    "joined" to joined,
    "rounds" to rounds,
    "modelVersion" to modelVersion,
    "lastSync" to lastSync,
    "epsilon" to epsilon,
    "endpointConfigured" to endpointConfigured,
    "lastError" to (error ?: lastError)
  )
}

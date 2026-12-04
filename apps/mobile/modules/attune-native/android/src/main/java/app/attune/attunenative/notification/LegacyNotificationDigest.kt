package app.attune.attunenative.notification

import com.google.gson.JsonParser

/** Converts the previous digest format without assigning new urgency or inventing reply handles. */
internal object LegacyNotificationDigest {
  fun parse(json: String, now: Long): List<InboxEntry> {
    val root = JsonParser.parseString(json)
    val rows = if (root.isJsonArray) root.asJsonArray else root.asJsonObject.getAsJsonArray("entries")
    require(rows.size() <= 500)
    return rows.mapNotNull { row ->
      val entry = row.asJsonObject
      val sourceId = entry.get("id").asString
      val packageName = entry.get("packageName").asString
      val postedAt = entry.get("postedAtMs").asLong
      require(sourceId.isNotBlank() && packageName.isNotBlank())
      if (now - postedAt !in 0L..7L * 24 * 60 * 60 * 1000) return@mapNotNull null
      val signature = stableNotificationId("legacy-digest|$sourceId|$postedAt")
      InboxEntry(
        id = InboxEntry.idFor(sourceId, signature), notificationId = sourceId,
        packageName = packageName, appLabel = null, postedAtMs = postedAt, messageAtMs = null,
        chatName = entry.get("title")?.asString?.take(512), sender = null, isGroup = false,
        text = entry.get("text").asString.take(4_096),
        verdict = InboxVerdict.HELD, state = InboxState.ACTIVE,
        score = (entry.get("score")?.asInt ?: 0).coerceIn(0, 100), confidence = 0.0,
        reasonCodes = listOf("migrated_legacy_digest"), explanation = emptyList(), components = null,
        senderKey = null, conversationKey = null, signature = signature, updatedAtMs = now
      )
    }
  }
}

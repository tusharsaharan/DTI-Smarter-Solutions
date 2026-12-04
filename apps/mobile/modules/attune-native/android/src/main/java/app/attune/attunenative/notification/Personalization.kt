package app.attune.attunenative.notification

import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** How the user responded to one message. */
enum class FeedbackKind(val implicitRank: Int) {
  DISMISSED(1),
  OPENED(2),
  REPLIED(3),
  MARKED_IMPORTANT(0),
  MARKED_NOT_IMPORTANT(0);

  val isExplicit: Boolean get() = implicitRank == 0

  companion object {
    fun fromWire(value: String?): FeedbackKind? {
      val normalized = value?.trim()?.replace('-', '_')?.replace(' ', '_')?.uppercase() ?: return null
      return when (normalized) {
        "IMPORTANT" -> MARKED_IMPORTANT
        "NOT_IMPORTANT", "NOTIMPORTANT" -> MARKED_NOT_IMPORTANT
        else -> values().firstOrNull { it.name == normalized }
      }
    }
  }
}

/**
 * The learned outcome for ONE message. Repeated taps update this single row instead of adding
 * new evidence, so pressing "Important" five times counts once, and changing your mind replaces
 * the earlier answer.
 */
data class FeedbackEvent(
  val entryId: String,
  val senderKey: String?,
  val conversationKey: String?,
  /** Best implicit response: REPLIED > OPENED > DISMISSED. */
  val implicit: FeedbackKind?,
  /** +1 important, -1 not important, 0 no explicit answer. Overrides implicit. */
  val explicit: Int,
  val atMs: Long
)

data class ChatProfile(
  val key: String,
  /** "conversation" or "sender". */
  val kind: String,
  val packageName: String?,
  val appLabel: String?,
  val displayName: String?,
  val tier: SenderTier?,
  val rule: ChatRule?,
  val lastSeenAtMs: Long
)

data class PersonalizationState(
  val profiles: Map<String, ChatProfile> = emptyMap(),
  val events: Map<String, FeedbackEvent> = emptyMap()
)

/** Pure learning rules over [PersonalizationState]. */
object PersonalizationModel {
  const val HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000
  const val MAX_EVENTS = 2_000
  const val MAX_PROFILES = 500
  const val EVENT_RETENTION_MS = 180L * 24 * 60 * 60 * 1000

  fun recordFeedback(
    state: PersonalizationState,
    entryId: String,
    senderKey: String?,
    conversationKey: String?,
    kind: FeedbackKind,
    atMs: Long
  ): PersonalizationState {
    val previous = state.events[entryId]
    val next = when {
      kind == FeedbackKind.MARKED_IMPORTANT -> (previous ?: blank(entryId, senderKey, conversationKey, atMs)).copy(explicit = 1, atMs = atMs)
      kind == FeedbackKind.MARKED_NOT_IMPORTANT -> (previous ?: blank(entryId, senderKey, conversationKey, atMs)).copy(explicit = -1, atMs = atMs)
      previous == null -> blank(entryId, senderKey, conversationKey, atMs).copy(implicit = kind)
      (previous.implicit?.implicitRank ?: 0) >= kind.implicitRank -> return state
      else -> previous.copy(implicit = kind, atMs = atMs)
    }
    return state.copy(events = state.events + (entryId to next)).pruned(atMs)
  }

  fun removeEntry(state: PersonalizationState, entryId: String): PersonalizationState =
    state.copy(events = state.events - entryId)

  /** Weight of one event before time decay. */
  fun weight(event: FeedbackEvent): Double = when {
    event.explicit > 0 -> 2.0
    event.explicit < 0 -> -2.0
    event.implicit == FeedbackKind.REPLIED -> 1.0
    event.implicit == FeedbackKind.OPENED -> 0.5
    event.implicit == FeedbackKind.DISMISSED -> -0.5
    else -> 0.0
  }

  fun signalFor(state: PersonalizationState, senderKey: String?, conversationKey: String?, nowMs: Long): PersonalSignal {
    val conversation = conversationKey?.let { key -> stats(state.events.values.filter { it.conversationKey == key }, nowMs) }
    val sender = senderKey?.let { key -> stats(state.events.values.filter { it.senderKey == key }, nowMs) }
    val usable = listOfNotNull(conversation?.takeIf { it.mass > 0.0 }, sender?.takeIf { it.mass > 0.0 })
    if (usable.isEmpty()) return PersonalSignal.NONE

    val combined = if (conversation != null && conversation.mass > 0.0 && sender != null && sender.mass > 0.0) {
      0.6 * conversation.lean + 0.4 * sender.lean
    } else {
      usable.single().lean
    }
    val points = (NotificationScorer.MAX_HISTORY * combined).roundToInt()
    val evidence = (usable.maxOf { it.mass } / 6.0).coerceIn(0.0, 1.0)
    return when {
      points >= 3 -> PersonalSignal(points, evidence, "history_engaged", "You usually open or reply to this chat")
      points <= -3 -> PersonalSignal(points, evidence, "history_ignored", "You usually dismiss or skip this chat")
      else -> PersonalSignal(points, evidence, null, null)
    }
  }

  /** lean in (-1, 1): smoothed balance of positive and negative responses; mass = total evidence. */
  private data class Stats(val lean: Double, val mass: Double)

  private fun stats(events: List<FeedbackEvent>, nowMs: Long): Stats {
    var positive = 0.0
    var negative = 0.0
    events.forEach { event ->
      val age = (nowMs - event.atMs).coerceAtLeast(0L).toDouble()
      val decayed = weight(event) * 0.5.pow(age / HALF_LIFE_MS)
      if (decayed > 0) positive += decayed else negative += abs(decayed)
    }
    val mass = positive + negative
    return Stats(lean = (positive - negative) / (mass + 2.0), mass = mass)
  }

  fun touchProfile(
    state: PersonalizationState,
    key: String?,
    kind: String,
    packageName: String?,
    appLabel: String?,
    displayName: String?,
    nowMs: Long
  ): PersonalizationState {
    if (key == null) return state
    val existing = state.profiles[key]
    val profile = ChatProfile(
      key = key,
      kind = kind,
      packageName = packageName ?: existing?.packageName,
      appLabel = appLabel ?: existing?.appLabel,
      displayName = displayName?.takeIf { it.isNotBlank() }?.take(128) ?: existing?.displayName,
      tier = existing?.tier,
      rule = existing?.rule,
      lastSeenAtMs = nowMs
    )
    return state.copy(profiles = state.profiles + (key to profile)).pruned(nowMs)
  }

  fun setTier(state: PersonalizationState, key: String, tier: SenderTier?): PersonalizationState {
    val existing = state.profiles[key] ?: return state
    val normalized = tier?.takeIf { it != SenderTier.UNKNOWN }
    return state.copy(profiles = state.profiles + (key to existing.copy(tier = normalized)))
  }

  fun setRule(state: PersonalizationState, key: String, rule: ChatRule?): PersonalizationState {
    val existing = state.profiles[key] ?: return state
    val normalized = rule?.takeIf { it != ChatRule.AUTO }
    return state.copy(profiles = state.profiles + (key to existing.copy(rule = normalized)))
  }

  /** A conversation tag wins over a sender tag; both are explicit user choices. */
  fun tierFor(state: PersonalizationState, senderKey: String?, conversationKey: String?): SenderTier =
    conversationKey?.let { state.profiles[it]?.tier }
      ?: senderKey?.let { state.profiles[it]?.tier }
      ?: SenderTier.UNKNOWN

  fun ruleFor(state: PersonalizationState, senderKey: String?, conversationKey: String?): ChatRule =
    conversationKey?.let { state.profiles[it]?.rule }
      ?: senderKey?.let { state.profiles[it]?.rule }
      ?: ChatRule.AUTO

  fun eventCount(state: PersonalizationState, key: String): Int =
    state.events.values.count { it.conversationKey == key || it.senderKey == key }

  private fun blank(entryId: String, senderKey: String?, conversationKey: String?, atMs: Long) =
    FeedbackEvent(entryId, senderKey, conversationKey, implicit = null, explicit = 0, atMs = atMs)

  private fun PersonalizationState.pruned(nowMs: Long): PersonalizationState {
    val events = if (events.size > MAX_EVENTS || events.values.any { nowMs - it.atMs > EVENT_RETENTION_MS }) {
      events.values.filter { nowMs - it.atMs <= EVENT_RETENTION_MS }
        .sortedByDescending { it.atMs }
        .take(MAX_EVENTS)
        .associateBy { it.entryId }
    } else {
      events
    }
    val profiles = if (profiles.size > MAX_PROFILES) {
      val (pinned, rest) = profiles.values.partition { it.tier != null || it.rule != null }
      (pinned + rest.sortedByDescending { it.lastSeenAtMs }.take((MAX_PROFILES - pinned.size).coerceAtLeast(0)))
        .associateBy { it.key }
    } else {
      profiles
    }
    return copy(events = events, profiles = profiles)
  }
}

/** Encrypted on-disk [PersonalizationState]. */
class PersonalizationStore(private val storage: EncryptedJsonFile) {
  private val gson = Gson()
  private val lock = storage.lock

  fun read(): PersonalizationState = synchronized(lock) { load() ?: PersonalizationState() }

  fun update(transform: (PersonalizationState) -> PersonalizationState): PersonalizationState = synchronized(lock) {
    val previous = load() ?: return@synchronized PersonalizationState()
    val next = transform(previous)
    val stored = storage.write(gson.toJson(Envelope(1, next.profiles.values.toList(), next.events.values.toList())))
    if (stored) next else previous
  }

  fun clear(): Boolean = synchronized(lock) { storage.delete() }

  private fun load(): PersonalizationState? = runCatching {
    val raw = storage.read() ?: return@runCatching PersonalizationState()
    val envelope = gson.fromJson(JsonParser.parseString(raw), Envelope::class.java)
    require(envelope.version == 1)
    @Suppress("SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
    PersonalizationState(
      profiles = envelope.profiles.orEmpty().filter { it != null && it.key != null && it.kind != null }.associateBy { it.key },
      events = envelope.events.orEmpty().filter { it != null && it.entryId != null }.associateBy { it.entryId }
    )
  }.getOrNull()

  private data class Envelope(val version: Int, val profiles: List<ChatProfile>?, val events: List<FeedbackEvent>?)
}

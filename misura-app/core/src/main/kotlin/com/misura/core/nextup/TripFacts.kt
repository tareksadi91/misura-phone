package com.misura.core.nextup

import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import com.misura.core.agent.retryBlips
import com.misura.core.agent.schema
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs

/** What the trip's own app can say about a trip, beyond the calendar. [DELAY] is whole minutes late at arrival. */
enum class TripField { PLATFORM, SECTION, COACH, SEAT, GATE, DELAY }

/** One value and the post time of the notification that said it; a null value = the app withdrew it. */
@Serializable data class Stamped(val value: String?, val at: Long)

/**
 * The trip facts kept for one calendar trip (key [tripKey]). Per field the newest notification wins: an older one arriving late
 * changes nothing, a field the new one does not mention keeps its value.
 */
@Serializable data class TripFacts(val fields: Map<TripField, Stamped> = emptyMap()) {
    operator fun get(f: TripField): String? = fields[f]?.value
    val delayMin: Int? get() = get(TripField.DELAY)?.toIntOrNull()?.takeIf { it > 0 }
    fun merge(update: Map<TripField, String?>, at: Long): TripFacts =
        TripFacts(fields + update.filter { (f, _) -> (fields[f]?.at ?: Long.MIN_VALUE) <= at }.mapValues { Stamped(it.value, at) })
}

/** The key trip facts are kept under: one occurrence of one event, like the hidden-tile set. */
fun tripKey(eventId: Long, begin: Long) = "$eventId:$begin"

/** The app whose own notifications may carry facts about a trip of this kind: the app the tile opens for it. None yet for flights (no real samples). */
fun tripApp(kind: NextKind): String? = if (kind == NextKind.TRAIN) DB_PKG else null

/** The tile's facts line: platform · section · coach · seat for a train, gate · seat for a flight; once on the way, where you board drops. Null = no line. */
internal fun factsLine(kind: NextKind, onTheWay: Boolean, f: TripFacts?): String? {
    f ?: return null
    val board = !onTheWay
    val parts = when (kind) {
        NextKind.TRAIN -> {
            val platform = f[TripField.PLATFORM]?.takeIf { board }
            listOfNotNull(platform?.let { "Platform $it" },
                f[TripField.SECTION]?.takeIf { board }?.let { if (platform != null) it else "Section $it" },
                f[TripField.COACH]?.let { "Coach $it" }, f[TripField.SEAT]?.let { "Seat $it" })
        }
        NextKind.FLIGHT -> listOfNotNull(f[TripField.GATE]?.takeIf { board }?.let { "Gate $it" }, f[TripField.SEAT]?.let { "Seat $it" })
        else -> emptyList()
    }
    return parts.joinToString(" · ").ifEmpty { null }
}

/** The service number a trip's notifications name it by (train or flight number), or null. */
fun serviceNumber(e: CalEvent, kind: NextKind): String? = when (kind) {
    NextKind.TRAIN -> trainNumber(e); NextKind.FLIGHT -> flightNumber(e); else -> null
}

private fun squashed(s: String) = s.replace(Regex("\\s+"), "").uppercase()

/**
 * The one calendar trip a notification from [pkg] is about: a trip whose own app is [pkg], not yet over (its kept delay counted),
 * whose number the text names ("ICE 1234" or "ICE1234"; "ICE 12" never matches "ICE 123"). Two trips named, or none: null.
 */
fun tripNamed(pkg: String, text: String, events: List<CalEvent>, now: Long, delayMin: (CalEvent) -> Int = { 0 }): Pair<CalEvent, NextKind>? {
    return events.mapNotNull { e -> classify(e)?.let { e to it } }
        .filter { (e, kind) -> tripApp(kind) == pkg && maxOf(e.end, e.begin) + delayMin(e) * 60_000L > now }
        .filter { (e, kind) ->
            val n = serviceNumber(e, kind)?.let(::squashed) ?: return@filter false
            val digits = n.takeLastWhile { it.isDigit() }
            Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(n.dropLast(digits.length)) + "\\s?" + digits + "(?!\\p{N})", RegexOption.IGNORE_CASE).containsMatchIn(text)
        }
        .distinctBy { it.first.id to it.first.begin }
        .singleOrNull()
}

// ---- extraction: the model reads, code checks ----

const val TRIP_FACTS_TOOL = "trip_facts"
private val FIELDS = listOf("platform", "section", "coach", "seat", "gate", "delay_min", "arrival_time", "departure_time")
internal val TRIP_FACTS = ToolSpec(TRIP_FACTS_TOOL,
    "The facts this notification states about the trip. Each value comes with <field>_phrase: the exact words of the notification it was read from, " +
        "copied character for character, containing the value and the word that says what it is (\"coach 12\", \"Gleis 8\"). Leave out what it does not state.",
    schema(*(FIELDS.flatMap { listOf(it to "string", "${it}_phrase" to "string") } + listOf("withdrawn" to "string", "withdrawn_phrase" to "string")).toTypedArray()))

private fun prompt(number: String) = "You read one notification from the travel app of the owner's trip $number. Report only what it states about $number: " +
    "platform, platform section, coach (car, Wagen), seat (Platz), gate, delay in minutes, new arrival time, new departure time, each as written. " +
    "Never guess, never take a value from a connection, another train or flight, or an earlier trip; marketing or general text gives nothing. " +
    "withdrawn: comma-separated field names the notification explicitly says no longer apply (a cancelled seat reservation), with the phrase saying so. Answer with the tool."

private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
private fun spaced(s: String) = s.replace(Regex("\\s+"), " ").trim()
private fun token(v: String) = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(v) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

/**
 * The value, if the model's phrase is in the notification word for word (spacing and case aside), the value is a whole token of that
 * phrase, and the phrase says more than the value (the label word). Else null: a number the notification does not tie to this field is dropped.
 * It cannot catch a model that swaps both values and phrases (coach and platform): that stays the accepted limit (SYSTEM.md).
 */
internal fun checked(text: String, value: String?, phrase: String?): String? {
    val v = value?.let(::spaced)?.takeIf { it.isNotEmpty() } ?: return null
    val p = phrase?.let(::spaced) ?: return null
    if (!spaced(text).contains(p, ignoreCase = true)) return null
    val r = token(v)
    if (!r.containsMatchIn(p) || r.replace(p, "").none { it.isLetter() }) return null
    return v
}

private val CLOCK = Regex("(\\d{1,2})[:.](\\d{2})\\s*([AaPp])?\\.?\\s?[Mm]?\\.?")

/** Minutes between the scheduled [ref] and a clock time read from the notification ("21:22", "09:22 PM"), on the nearest day. Over 12 h apart = null. */
internal fun minutesFrom(clock: String, ref: Long, zone: ZoneId): Int? {
    val m = CLOCK.find(clock) ?: return null
    var h = m.groupValues[1].toInt(); val min = m.groupValues[2].toInt()
    when (m.groupValues[3].lowercase()) { "p" -> if (h < 12) h += 12; "a" -> if (h == 12) h = 0 }
    if (h > 23 || min > 59) return null
    val at = Instant.ofEpochMilli(ref).atZone(zone)
    val sameDay = at.with(LocalTime.of(h, min)).toInstant().toEpochMilli()
    val best = listOf(sameDay - 86_400_000L, sameDay, sameDay + 86_400_000L).minBy { abs(it - ref) }
    return ((best - ref) / 60_000L).toInt().takeIf { abs(it) <= 12 * 60 }
}

/**
 * The checked facts from one model reply about [trip]. Delay: the stated minutes, else the new arrival against the calendar's end,
 * else the new departure against its start; early counts as on time (0). Withdrawn fields come back as null values.
 */
internal fun factsFrom(reply: JsonObject, text: String, trip: CalEvent, zone: ZoneId): Map<TripField, String?> {
    fun field(k: String) = checked(text, reply.str(k), reply.str("${k}_phrase"))
    val out = LinkedHashMap<TripField, String?>()
    listOf("platform" to TripField.PLATFORM, "section" to TripField.SECTION, "coach" to TripField.COACH, "seat" to TripField.SEAT, "gate" to TripField.GATE)
        .forEach { (k, f) -> field(k)?.let { out[f] = it } }
    val late = field("delay_min")?.let { Regex("\\d{1,3}").find(it)?.value?.toInt() }
        ?: field("arrival_time")?.let { minutesFrom(it, trip.end, zone) }
        ?: field("departure_time")?.let { minutesFrom(it, trip.begin, zone) }
    late?.let { out[TripField.DELAY] = maxOf(0, it).toString() }
    val gone = reply.str("withdrawn_phrase")?.takeIf { spaced(text).contains(spaced(it), ignoreCase = true) }?.let { reply.str("withdrawn") }
    gone?.split(',')?.mapNotNull { name -> TripField.entries.firstOrNull { it.name.equals(name.trim().substringBefore('_'), ignoreCase = true) } }
        ?.forEach { if (it !in out) out[it] = null }
    return out
}

/** Where trip facts are kept (encrypted, on the phone). [read] drops trips that have ended, their delay counted. */
interface TripFactStore {
    suspend fun read(now: Long): Map<String, TripFacts>
    /** Merges [update] (said at [at]) into the trip's facts; the row lives until the scheduled [end] plus the merged delay. */
    suspend fun merge(key: String, end: Long, update: Map<TripField, String?>, at: Long)
}

/**
 * The trip-facts path (13 Dec + 16 Dec trips): a notification from a trip's own app that names exactly one calendar trip goes to one
 * tool-free model read; what survives [checked] is merged into [store]. Each notification is read once per distinct text, even when
 * the app reuses its tag. Nothing here throws: a failed read leaves the facts as they were, and the same text may try again.
 */
class TripFactReader(
    private val brain: Brain,
    private val events: (Long) -> List<CalEvent>,
    private val store: TripFactStore,
    private val clock: () -> Long,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val timeoutMs: Long = 30_000,
    private val log: (String) -> Unit = {},
) {
    private val seen = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 64
    }

    /** One posted notification: its key (Android's, stable across updates), app, post time and visible text (title and body). */
    suspend fun posted(key: String, pkg: String, postTime: Long, text: String) {
        if (text.isBlank()) return
        val hash = text.hashCode()
        if (synchronized(seen) { seen[key] == hash || run { seen[key] = hash; false } }) return
        val done = runCatching { read(pkg, postTime, text) }
        done.exceptionOrNull()?.let { e ->
            synchronized(seen) { if (seen[key] == hash) seen.remove(key) }
            log("trip facts: read failed (${e::class.simpleName})")
        }
    }

    private suspend fun read(pkg: String, postTime: Long, text: String) {
        if (NextKind.entries.none { tripApp(it) == pkg }) return // most notifications: no calendar read, no model call
        val now = clock()
        val all = events(now)
        val kept = store.read(now)
        val (trip, kind) = tripNamed(pkg, text, all, now) { e -> kept[tripKey(e.id, e.begin)]?.delayMin ?: 0 } ?: return
        val number = serviceNumber(trip, kind) ?: return
        val turn = Turn("user", buildJsonObject {
            put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", text) }) })
        })
        val reply = retryBlips { withTimeout(timeoutMs) { brain.next(prompt(number), listOf(turn), listOf(TRIP_FACTS)) } }
        reply.usage?.let { log("trip facts: ${it.line()}") }
        val args = (reply as? BrainReply.Calls)?.calls?.singleOrNull { it.name == TRIP_FACTS_TOOL }?.args ?: return
        val update = factsFrom(args, text, trip, zone())
        log("trip facts: ${update.size} field(s) kept of ${FIELDS.count { args.str(it) != null }} read")
        if (update.isNotEmpty()) store.merge(tripKey(trip.id, trip.begin), maxOf(trip.end, trip.begin), update, postTime)
    }
}

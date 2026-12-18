package com.misura.core.nextup

import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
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

/** What the trip's own app can say about a trip, beyond the calendar. The delays are whole minutes, departure and arrival kept apart. */
enum class TripField { PLATFORM, SECTION, COACH, SEAT, GATE, DEPARTURE_DELAY, ARRIVAL_DELAY }

/** One value and the post time of the notification that said it; a null value = the app withdrew it. */
@Serializable data class Stamped(val value: String?, val at: Long)

/**
 * The trip facts kept for one calendar trip (key [tripKey]). Per field the newest notification wins: an older one arriving late
 * changes nothing, a field the new one does not mention keeps its value.
 */
@Serializable data class TripFacts(val fields: Map<TripField, Stamped> = emptyMap()) {
    operator fun get(f: TripField): String? = fields[f]?.value
    val departureDelay: Int? get() = get(TripField.DEPARTURE_DELAY)?.toIntOrNull()?.takeIf { it > 0 }
    val arrivalDelay: Int? get() = get(TripField.ARRIVAL_DELAY)?.toIntOrNull()?.takeIf { it > 0 }
    fun merge(update: Map<TripField, String?>, at: Long): TripFacts =
        TripFacts(fields + update.filter { (f, _) -> (fields[f]?.at ?: Long.MIN_VALUE) <= at }.mapValues { Stamped(it.value, at) })
}

/**
 * The trip as its app now expects it: the departure moved by the departure delay, the arrival by the arrival delay (never by the
 * other), the arrival never before the departure. Everything that runs on a trip's time (tile window, stage, which occurrence a
 * notification is about, how long facts are kept) uses this, not the calendar's times.
 */
fun estimated(e: CalEvent, f: TripFacts?): CalEvent {
    if (f == null || e.end <= e.begin) return e
    val begin = e.begin + (f.departureDelay ?: 0) * 60_000L
    return e.copy(begin = begin, end = maxOf(e.end + (f.arrivalDelay ?: 0) * 60_000L, begin + 60_000L))
}

/** How long after a trip's estimated arrival it still takes news (a first delay can come after the scheduled arrival), and its facts are kept. */
const val LATE_NEWS_MS = 3 * 3_600_000L
/** How long before a trip's estimated departure a notification can be about it. */
private const val NEWS_AHEAD_MS = 12 * 3_600_000L

/** Until when [f] is kept for [trip]: its estimated arrival plus the late-news window, so a late arrival update still finds the coach and seat. */
fun keepUntil(trip: CalEvent, f: TripFacts): Long = maxOf(estimated(trip, f).end, trip.begin) + LATE_NEWS_MS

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
 * The one calendar trip occurrence a notification from [pkg], posted at [postedAt], is about. Judged by the post time, never by when it
 * is read (a replay the next morning is still about yesterday's train). Candidates: trips whose own app is [pkg] and whose number the
 * text names ("ICE 1234" or "ICE1234"; "ICE 12" never matches "ICE 123"), on their estimated times: posted at most [NEWS_AHEAD_MS]
 * before the departure, or under way, or at most [LATE_NEWS_MS] after the arrival. The nearest wins; two different trips equally near: null.
 */
fun tripNamed(pkg: String, text: String, events: List<CalEvent>, postedAt: Long, kept: (CalEvent) -> TripFacts? = { null }): Pair<CalEvent, NextKind>? {
    val near = events.mapNotNull { e -> classify(e)?.let { e to it } }
        .filter { (_, kind) -> tripApp(kind) == pkg }
        .filter { (e, kind) ->
            val n = serviceNumber(e, kind)?.let(::squashed) ?: return@filter false
            val digits = n.takeLastWhile { it.isDigit() }
            Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(n.dropLast(digits.length)) + "\\s?" + digits + "(?!\\p{N})", RegexOption.IGNORE_CASE).containsMatchIn(text)
        }
        .distinctBy { it.first.id to it.first.begin }
        .mapNotNull { (e, kind) ->
            val t = estimated(e, kept(e))
            val arrives = maxOf(t.end, t.begin)
            when {
                postedAt < t.begin -> (t.begin - postedAt).takeIf { it <= NEWS_AHEAD_MS }
                postedAt <= arrives -> 0L
                else -> (postedAt - arrives).takeIf { it <= LATE_NEWS_MS }
            }?.let { Triple(e, kind, it) }
        }
        .sortedBy { it.third }
    val best = near.firstOrNull() ?: return null
    if (near.getOrNull(1)?.third == best.third) return null
    return best.first to best.second
}

// ---- extraction: the model reads, code checks ----

const val TRIP_FACTS_TOOL = "trip_facts"
private val FIELDS = listOf("platform", "section", "coach", "seat", "gate", "departure_delay_min", "arrival_delay_min", "departure_time", "arrival_time")
internal val TRIP_FACTS = ToolSpec(TRIP_FACTS_TOOL,
    "The facts this notification states about the trip. Each value comes with <field>_phrase: the exact words of the notification it was read from, " +
        "copied character for character, containing the value and the word that says what it is (\"coach 12\", \"Gleis 8\"). Leave out what it does not state.",
    schema(*(FIELDS.flatMap { listOf(it to "string", "${it}_phrase" to "string") } + listOf("withdrawn" to "string", "withdrawn_phrase" to "string")).toTypedArray()))

private fun prompt(number: String) = "You read one notification from the travel app of the owner's trip $number. Report only what it states about $number: " +
    "platform, platform section, coach (car, Wagen), seat (Platz), gate, the delay in minutes at departure and at arrival (kept apart: a delay said of the arrival is the arrival's), new departure time, new arrival time, each as written. " +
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
 * The checked facts from one model reply about [trip]. Departure and arrival delays stay apart, never filled from each other: each is
 * its stated minutes, else its new clock time against the calendar's start or end; early counts as on time (0). Withdrawn fields come
 * back as null values.
 */
internal fun factsFrom(reply: JsonObject, text: String, trip: CalEvent, zone: ZoneId): Map<TripField, String?> {
    fun field(k: String) = checked(text, reply.str(k), reply.str("${k}_phrase"))
    val out = LinkedHashMap<TripField, String?>()
    listOf("platform" to TripField.PLATFORM, "section" to TripField.SECTION, "coach" to TripField.COACH, "seat" to TripField.SEAT, "gate" to TripField.GATE)
        .forEach { (k, f) -> field(k)?.let { out[f] = it } }
    fun minutes(k: String) = field(k)?.let { Regex("\\d{1,3}").find(it)?.value?.toInt() }
    (minutes("departure_delay_min") ?: field("departure_time")?.let { minutesFrom(it, trip.begin, zone) })?.let { out[TripField.DEPARTURE_DELAY] = maxOf(0, it).toString() }
    (minutes("arrival_delay_min") ?: field("arrival_time")?.let { minutesFrom(it, trip.end, zone) })?.let { out[TripField.ARRIVAL_DELAY] = maxOf(0, it).toString() }
    val names = mapOf("platform" to TripField.PLATFORM, "section" to TripField.SECTION, "coach" to TripField.COACH, "seat" to TripField.SEAT,
        "gate" to TripField.GATE, "departure" to TripField.DEPARTURE_DELAY, "arrival" to TripField.ARRIVAL_DELAY)
    val gone = reply.str("withdrawn_phrase")?.takeIf { spaced(text).contains(spaced(it), ignoreCase = true) }?.let { reply.str("withdrawn") }
    gone?.split(',')?.mapNotNull { name -> names.entries.firstOrNull { name.trim().lowercase().startsWith(it.key) }?.value }
        ?.forEach { if (it !in out) out[it] = null }
    return out
}

/** Where trip facts are kept (encrypted, on the phone). [read] drops trips that have ended, their delay counted. */
interface TripFactStore {
    suspend fun read(now: Long): Map<String, TripFacts>
    /** Merges [update] (said at [at]) into [trip]'s facts; the row lives until [keepUntil] of the merged facts. */
    suspend fun merge(key: String, trip: CalEvent, update: Map<TripField, String?>, at: Long)
}

/**
 * The trip-facts path (13 Dec + 16 Dec trips): a notification from a trip's own app that names one calendar trip occurrence goes to one
 * model read; what survives [checked] is merged into [store]. Each notification is read once per distinct text, even when the app reuses
 * its tag. Per trip at most one model call per [windowMs]; a text that comes inside the window waits for its end and is read only if no
 * newer post of the same notification came meanwhile (newer by post time, not by arrival order; other notifications never displace it). A failed read is not retried here: the next post (or replay) tries again, inside the same
 * ceiling. Nothing here throws: a failed read leaves the facts as they were.
 */
class TripFactReader(
    private val brain: Brain,
    private val events: (Long) -> List<CalEvent>,
    private val store: TripFactStore,
    private val clock: () -> Long,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val timeoutMs: Long = 30_000,
    private val log: (String) -> Unit = {},
    // ponytail: the ceiling is one model call per trip per 60 s (at most ~60 an hour for a notification that changes every few seconds,
    // retries included); lower it only with a phone measurement of how often the rail app really updates.
    private val windowMs: Long = 60_000,
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    private val seen = object : LinkedHashMap<String, Int>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 64
    }
    /** Per trip: when its next call may go, and per notification key the newest post time waiting or read. */
    private class Gate { var nextAt = Long.MIN_VALUE; val newest = HashMap<String, Long>() }
    private val gates = HashMap<String, Gate>()

    /** One posted notification: its key (Android's, stable across updates), app, post time and visible text (title and body). */
    suspend fun posted(key: String, pkg: String, postTime: Long, text: String) {
        if (text.isBlank() || NextKind.entries.none { tripApp(it) == pkg }) return // most notifications: no calendar read, no model call
        val hash = text.hashCode()
        if (synchronized(seen) { seen[key] == hash || run { seen[key] = hash; false } }) return
        val done = runCatching { read(key, pkg, postTime, text) }
        done.exceptionOrNull()?.let { e ->
            synchronized(seen) { if (seen[key] == hash) seen.remove(key) }
            log("trip facts: read failed (${e::class.simpleName})")
        }
    }

    /** Waits for this trip's next free call; false = a newer post of this same notification came (it will be read instead). */
    private suspend fun turn(trip: String, note: String, postTime: Long): Boolean {
        val gate = synchronized(gates) { gates.getOrPut(trip, ::Gate).also { g -> g.newest[note] = maxOf(g.newest[note] ?: Long.MIN_VALUE, postTime) } }
        while (true) {
            val wait = synchronized(gates) {
                when {
                    gate.newest.getValue(note) > postTime -> return false
                    clock() >= gate.nextAt -> { gate.nextAt = clock() + windowMs; return true }
                    else -> gate.nextAt - clock()
                }
            }
            sleep(wait)
        }
    }

    private suspend fun read(note: String, pkg: String, postTime: Long, text: String) {
        val now = clock()
        val kept = store.read(now)
        val (trip, kind) = tripNamed(pkg, text, events(now), postTime) { e -> kept[tripKey(e.id, e.begin)] } ?: return
        val number = serviceNumber(trip, kind) ?: return
        val key = tripKey(trip.id, trip.begin)
        if (!turn(key, note, postTime)) return
        val turn = Turn("user", buildJsonObject {
            put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", text) }) })
        })
        val reply = withTimeout(timeoutMs) { brain.next(prompt(number), listOf(turn), listOf(TRIP_FACTS)) }
        reply.usage?.let { log("trip facts: ${it.line()}") }
        val args = (reply as? BrainReply.Calls)?.calls?.singleOrNull { it.name == TRIP_FACTS_TOOL }?.args ?: return
        val update = factsFrom(args, text, trip, zone())
        log("trip facts: ${update.size} field(s) kept of ${FIELDS.count { args.str(it) != null }} read")
        if (update.isNotEmpty()) store.merge(key, trip, update, postTime)
    }
}

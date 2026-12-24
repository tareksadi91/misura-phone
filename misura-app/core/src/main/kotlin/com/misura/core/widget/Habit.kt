package com.misura.core.widget

import com.misura.core.shortcut.Shortcut
import com.misura.core.shortcut.Target
import com.misura.core.shortcut.pkg
import com.misura.core.shortcut.uri
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** The three sizes a widget can take; next-up is always [MEDIUM] (its tile). [SMALL] is a Home line. */
@Serializable enum class Size { @SerialName("small") SMALL, @SerialName("medium") MEDIUM, @SerialName("large") LARGE }

@Serializable enum class WhenDone { @SerialName("tick") TICK, @SerialName("hide") HIDE }

/** When the habit shows, as local "HH:mm" inside the 04:00 accounting day; `until = "04:00"` is the next day's 04:00 (all day). */
@Serializable data class HabitWindow(val from: String, val until: String)

/**
 * Exactly one of [finish] = true (a session of the habit's app was played to the end today: one item's playing time today reached 90 % of
 * its length) or [tap] = true (the owner marks it). [legacyMedia] only reads descriptions from before 18 Dec ("media": {"minutes": N}):
 * [migrated] turns them into [finish]; no minutes rule remains.
 */
@Serializable data class DoneRule(val finish: Boolean = false, val tap: Boolean = false,
    /** Done when the app's own widget says so ([APP_WIDGET_READERS], 23 Dec), after being seen not done since the habit began today. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class) @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val widget: Boolean = false,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class) @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("media") val legacyMedia: kotlinx.serialization.json.JsonElement? = null)

/** A stored description from before the finish rule, read as today's: a minutes rule becomes [DoneRule.finish]. Only the widget store's
 *  row decoder calls this; new descriptions (tool, loader) with minutes are refused. */
fun HabitSpec.migrated(): HabitSpec =
    if (done.legacyMedia == null) this else copy(done = DoneRule(finish = done.finish || done.legacyMedia !is kotlinx.serialization.json.JsonNull, tap = done.tap))

/**
 * A habit widget's rules (spec §6): what the model (Phase 2) or the developer (Phase 1, debug loader) writes. Never holds state:
 * id, on/off, hidden-until and done history live in the store. The app is derived from [target] (one app identity, as shortcuts).
 */
@Serializable data class HabitSpec(
    val kind: String = "habit", val title: String, val target: Target, val window: HabitWindow, val done: DoneRule,
    val whenDone: WhenDone = WhenDone.TICK, val size: Size = Size.MEDIUM,
    /** Shows only after this reviewed app event ([APP_EVENTS]), inside [window]: from the event until done, at most [AFTER_EVENT_MS]. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class) @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val after: AfterEvent? = null,
)

/** A reviewed app event a habit starts after (owner, 23 Dec: the gym check-in), by the app and the event's id. */
@Serializable data class AfterEvent(val pkg: String, val id: String)

/**
 * How long a habit started by an event can show at most when it is never done (a gym visit). ponytail: one length for every event;
 * a per-event length when a second event needs another.
 */
const val AFTER_EVENT_MS = 3 * 60 * 60_000L

val HabitSpec.app: String? get() = target.pkg
/** Whether the tile's button starts the thing itself (a reviewed app action, e.g. Daily Meditation) or only opens the app (owner, 23 Dec). */
val HabitSpec.plays: Boolean get() = (target as? Target.Link)?.let { com.misura.core.shortcut.appActionFor(it.template) } != null

private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }

/** Parses the description; throws on a malformed shape. Content is checked separately by [refusal]. */
fun parseHabit(text: String): HabitSpec = json.decodeFromString(HabitSpec.serializer(), text)
fun HabitSpec.encode(): String = json.encodeToString(HabitSpec.serializer(), this)

private const val DAY_MIN = 24 * 60
/** The accounting day starts at 04:00 local for every habit, so a session after midnight counts for the evening before. */
private val DAY_START: LocalTime = LocalTime.of(4, 0)
private val HHMM = DateTimeFormatter.ofPattern("HH:mm")

/** Minutes after 04:00, or null when [s] is not "HH:mm". */
private fun offset(s: String): Int? = try {
    val t = LocalTime.parse(s, HHMM)
    Math.floorMod(t.hour * 60 + t.minute - DAY_START.hour * 60, DAY_MIN)
} catch (_: DateTimeParseException) { null }

/** Start and end offsets of the window in the accounting day; an end at 04:00 is the day's end. Null = not a window. */
private fun HabitSpec.offsets(): Pair<Int, Int>? {
    val f = offset(window.from) ?: return null
    val u = offset(window.until)?.let { if (it == 0) DAY_MIN else it } ?: return null
    return if (u > f) f to u else null
}

/** Why this description can't be kept, in a sentence the model (Phase 2) can act on, or null when it is fine. */
fun HabitSpec.refusal(installed: (String) -> Boolean): String? {
    if (kind != "habit") return "only habit widgets can be made"
    if (title.isBlank() || title.length > Shortcut.MAX_TITLE) return "the title must be 1 to ${Shortcut.MAX_TITLE} characters"
    val pkg = app ?: return "the target must be an app or a link inside one"
    if (!installed(pkg)) return "$pkg is not installed"
    (target as? Target.Link)?.let { if (it.template.uri(it.param) == null) return "the link is not valid for ${it.template}" }
    if (done.legacyMedia != null) return "done must be finish: true (a session played to the end) or tap: true; minutes are no longer a rule"
    if (listOf(done.finish, done.tap, done.widget).count { it } != 1) return "done must be exactly one of finish: true (a session played to the end), tap: true or widget: true (the app's own widget says done)"
    if (done.widget && appWidgetReader(pkg) == null) return "widget: true needs an app whose own widget Misura reads"
    if (offsets() == null) return "the window must be from and until as HH:mm, until after from (04:00 = the end of the day)"
    after?.let { if (appEvent(it.pkg, it.id) == null) return "after must be one of the reviewed app events (app and id)" }
    return null
}

fun accountingDay(at: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(at).atZone(zone).toLocalDateTime().minusHours(DAY_START.hour.toLong()).toLocalDate()

/** The start (04:00) of the accounting day [now] is in. */
fun dayStart(now: Long, zone: ZoneId): Long = startOf(accountingDay(now, zone), zone)

private fun startOf(day: LocalDate, zone: ZoneId, plusMinutes: Int = 0): Long =
    day.atTime(DAY_START).plusMinutes(plusMinutes.toLong()).atZone(zone).toInstant().toEpochMilli()

/** A time span [start, end). */
data class Span(val start: Long, val end: Long) { operator fun contains(t: Long) = t >= start && t < end }

/** The window on accounting day [day]. A description that failed [refusal] has none (an empty span). */
fun HabitSpec.window(day: LocalDate, zone: ZoneId): Span {
    val (f, u) = offsets() ?: return Span(0, 0)
    return Span(startOf(day, zone, f), startOf(day, zone, u))
}

fun HabitSpec.isDone(evidence: Evidence, marked: Boolean): Boolean = marked || ((done.finish || done.widget) && evidence.finished)

/**
 * When it shows on accounting day [day]: its window, and for a habit started by an event, only the part from [event] (the event's latest
 * time, null = never seen) up to [AFTER_EVENT_MS] after it. An event from another day starts nothing today.
 */
fun HabitSpec.span(day: LocalDate, zone: ZoneId, event: Long?): Span {
    val w = window(day, zone)
    if (after == null) return w
    if (event == null || accountingDay(event, zone) != day) return Span(0, 0)
    val s = Span(maxOf(w.start, event), minOf(w.end, event + AFTER_EVENT_MS))
    return if (s.end > s.start) s else Span(0, 0)
}

/** Inside today's span, and either not done yet or set to show a tick until the span ends. */
fun HabitSpec.shows(now: Long, zone: ZoneId, done: Boolean, event: Long? = null): Boolean =
    now in span(accountingDay(now, zone), zone, event) && (!done || whenDone == WhenDone.TICK)

/**
 * How urgent (sooner = more urgent): the end of today's window; for a habit started by an event, the event's time. It already happened,
 * so while it shows it comes before every widget still waiting for its window to end (owner, 23 Dec: the workout takes the slot).
 */
fun HabitSpec.urgency(now: Long, zone: ZoneId, event: Long? = null): Long =
    span(accountingDay(now, zone), zone, event).let { if (after != null) it.start else it.end }

/** Where a swipe hides it until: the next start of its window after [now]; a habit started by an event, until this event's span ends. */
fun HabitSpec.nextWindowStart(now: Long, zone: ZoneId, event: Long? = null): Long {
    val today = accountingDay(now, zone)
    if (after != null) return maxOf(now, span(today, zone, event).end)
    val start = window(today, zone).start
    return if (now < start) start else window(today.plusDays(1), zone).start
}

/** A day the habit was done: [at] when Misura saw it, [minutes] listened (null for a mark without evidence). [day] is ISO. */
@Serializable data class DoneMark(val day: String, val at: Long, val minutes: Int? = null)

enum class Dot { DONE, TODAY, EMPTY }
/** This week as seven dots, [done] days done out of [of] (the days before today, plus today once done). */
data class Week(val dots: List<Dot>, val done: Int, val of: Int)

/** [since] = the first day that counts (the widget's own first day): days before it are never "not done". */
fun week(doneDays: Set<LocalDate>, today: LocalDate, firstDay: DayOfWeek, since: LocalDate? = null): Week {
    val start = today.minusDays(Math.floorMod(today.dayOfWeek.value - firstDay.value, 7).toLong())
    val days = (0L until 7L).map { start.plusDays(it) }
    val dots = days.map { d -> when { d in doneDays -> Dot.DONE; d == today -> Dot.TODAY; else -> Dot.EMPTY } }
    val past = days.filter { it < today && (since == null || it >= since) }
    return Week(dots, past.count { it in doneDays } + (if (today in doneDays) 1 else 0), past.size + (if (today in doneDays) 1 else 0))
}

/** The done line's parts: the local time already formatted by the app (locale), and minutes when there were any. */
data class DoneLine(val time: String, val minutes: Int?)

/** Text for a playing item with no length: it can't tick by itself (Mark done still works). */
const val NO_AUTO_TICK = "Can't tick this one by itself"

/**
 * The tile's one line, generated from the rule, short enough to sit beside Play on a narrow tile: done → when and how long; large → the
 * week (once there is a day to count); a finish habit → "Today's session" before any play, then "N of M min" (played today of the current
 * or last item's length), or [NO_AUTO_TICK] for an item without a length; a tap habit → "Today".
 */
fun HabitSpec.line(size: Size, done: DoneLine?, week: Week?, evidence: Evidence? = null): String = when {
    done != null -> "Done at ${done.time}" + (done.minutes?.let { " · $it min" } ?: "")
    size == Size.LARGE && week != null && week.of > 0 -> "${week.done} of ${week.of} days"
    this.done.finish && evidence?.played == true -> evidence.durationMs?.let { d -> "${evidence.playedMs / 60_000L} of ${(d + 59_999L) / 60_000L} min" } ?: NO_AUTO_TICK
    this.done.finish -> "Today's session"
    else -> "Today"
}

/** What today's playback of one app says: finished (when, and that item's minutes), else the current or last item's progress. */
data class Evidence(val finishedAt: Long? = null, val finishedMs: Long = 0, val playedMs: Long = 0, val durationMs: Long? = null, val played: Boolean = false) {
    val finished: Boolean get() = finishedAt != null
}

/** An item counts as finished once its playing time in one accounting day reaches this share of its length. */
const val FINISH_SHARE = 0.9

/**
 * Played time per item of one app (spec §4, 18 Dec: "finished a session"). Items are keyed by a hash the app side makes (the media id, else
 * the title; never a title itself, and never the length, so an item whose length arrives late keeps one tally). Callbacks report changes
 * only: an interval opens on PLAYING for the [current] item at [since] (its length, as known so far, in [currentMs]) and closes at the next
 * change, also when the item changes while playing (the time is split between them). The open interval stands alone: it needs no stored
 * entry for its item (a failed write can't leave it dangling); an item's entry is made when its interval closes. An open interval is counted
 * up to "now" when read. Time is per accounting day (split at 04:00). An item is finished on a day once its time that day is at least
 * [FINISH_SHARE] of its known length: checked whenever time is added or the length becomes known; the moment it got there is kept when it
 * is seen crossing, else the item's last play. Seeking adds nothing: only time spent playing counts.
 */
@Serializable data class ItemTally(val items: Map<String, Item> = emptyMap(), val current: String? = null, val since: Long? = null, val currentMs: Long? = null) {
    @Serializable data class Item(val durationMs: Long? = null, val days: Map<String, Long> = emptyMap(), val finishedAt: Map<String, Long> = emptyMap(), val lastAt: Long = 0)

    fun playing(item: String, durationMs: Long?, at: Long, zone: ZoneId): ItemTally {
        if (since != null && current == item) return if (durationMs == null || durationMs == currentMs) this else copy(currentMs = durationMs)
        val closed = stopped(at, zone)
        return closed.copy(current = item, since = at, currentMs = durationMs ?: closed.items[item]?.durationMs)
    }

    fun stopped(at: Long, zone: ZoneId): ItemTally {
        val c = current; val s = since
        if (c == null || s == null) return copy(current = null, since = null, currentMs = null)
        val base = (items[c] ?: Item()).let { i -> i.copy(durationMs = currentMs ?: i.durationMs) }
        return ItemTally(items + (c to add(base, s, at, zone)), null, null, null)
    }

    fun today(day: LocalDate, now: Long, zone: ZoneId): Evidence {
        val view = if (since != null) stopped(now, zone).items else items
        val key = day.toString()
        view.values.mapNotNull { i -> finishedOn(i, key)?.let { at -> Evidence(at, i.days[key] ?: 0L) } }.minByOrNull { it.finishedAt!! }?.let { return it }
        val last = view.values.filter { (it.days[key] ?: 0L) > 0L }.maxByOrNull { it.lastAt } ?: return Evidence()
        return Evidence(playedMs = last.days[key] ?: 0L, durationMs = last.durationMs, played = true)
    }

    /** Keeps the last seven accounting days; items with nothing left go. */
    fun pruned(today: LocalDate): ItemTally {
        fun recent(k: String) = runCatching { LocalDate.parse(k) }.getOrNull()?.let { d -> d > today.minusDays(7) } == true
        val kept = items.mapValues { (_, i) -> i.copy(days = i.days.filterKeys(::recent), finishedAt = i.finishedAt.filterKeys(::recent)) }
            .filter { (_, i) -> i.days.isNotEmpty() }
        return copy(items = kept)
    }
}

/** When [i] was finished on [day]: the seen crossing, else (its length came after the time) its last play; null when it wasn't. */
private fun finishedOn(i: ItemTally.Item, day: String): Long? {
    i.finishedAt[day]?.let { return it }
    val d = i.durationMs ?: return null
    return if ((i.days[day] ?: 0L) >= (d * FINISH_SHARE).toLong()) i.lastAt else null
}

/** Adds the playing interval [from, to) to [item], split at each 04:00, noting when a day's time first reached the finish share. */
private fun add(item: ItemTally.Item, from: Long, to: Long, zone: ZoneId): ItemTally.Item {
    val days = item.days.toMutableMap(); val finished = item.finishedAt.toMutableMap()
    var t = from
    while (t < to) {
        val day = accountingDay(t, zone).toString()
        val end = minOf(to, startOf(accountingDay(t, zone).plusDays(1), zone))
        val before = days[day] ?: 0L
        days[day] = before + (end - t)
        item.durationMs?.let { d ->
            val need = (d * FINISH_SHARE).toLong()
            if (day !in finished && before < need && before + (end - t) >= need) finished[day] = t + (need - before)
        }
        t = end
    }
    return item.copy(days = days, finishedAt = finished, lastAt = maxOf(item.lastAt, to))
}

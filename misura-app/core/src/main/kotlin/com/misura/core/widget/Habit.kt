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

@Serializable data class MediaRule(val minutes: Int)
/** Exactly one of [media] (audio from the habit's app played N minutes today) or [tap] = true (the owner marks it). */
@Serializable data class DoneRule(val media: MediaRule? = null, val tap: Boolean = false)

/**
 * A habit widget's rules (spec §6): what the model (Phase 2) or the developer (Phase 1, debug loader) writes. Never holds state:
 * id, on/off, hidden-until and done history live in the store. The app is derived from [target] (one app identity, as shortcuts).
 */
@Serializable data class HabitSpec(
    val kind: String = "habit", val title: String, val target: Target, val window: HabitWindow, val done: DoneRule,
    val whenDone: WhenDone = WhenDone.TICK, val size: Size = Size.MEDIUM,
)

val HabitSpec.app: String? get() = target.pkg

private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true }

/** Parses the description; throws on a malformed shape. Content is checked separately by [refusal]. */
fun parseHabit(text: String): HabitSpec = json.decodeFromString(HabitSpec.serializer(), text)
fun HabitSpec.encode(): String = json.encodeToString(HabitSpec.serializer(), this)

const val MIN_MINUTES = 1
const val MAX_MINUTES = 180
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
    if ((done.media != null) == done.tap) return "done must be exactly one of media {minutes} or tap: true"
    done.media?.let { if (it.minutes !in MIN_MINUTES..MAX_MINUTES) return "minutes must be $MIN_MINUTES to $MAX_MINUTES" }
    if (offsets() == null) return "the window must be from and until as HH:mm, until after from (04:00 = the end of the day)"
    return null
}

fun accountingDay(at: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(at).atZone(zone).toLocalDateTime().minusHours(DAY_START.hour.toLong()).toLocalDate()

private fun startOf(day: LocalDate, zone: ZoneId, plusMinutes: Int = 0): Long =
    day.atTime(DAY_START).plusMinutes(plusMinutes.toLong()).atZone(zone).toInstant().toEpochMilli()

/** A time span [start, end). */
data class Span(val start: Long, val end: Long) { operator fun contains(t: Long) = t >= start && t < end }

/** The window on accounting day [day]. A description that failed [refusal] has none (an empty span). */
fun HabitSpec.window(day: LocalDate, zone: ZoneId): Span {
    val (f, u) = offsets() ?: return Span(0, 0)
    return Span(startOf(day, zone, f), startOf(day, zone, u))
}

fun HabitSpec.isDone(playedMs: Long, marked: Boolean): Boolean =
    marked || done.media?.let { playedMs >= it.minutes * 60_000L } == true

/** Inside today's window, and either not done yet or set to show a tick until the window ends. */
fun HabitSpec.shows(now: Long, zone: ZoneId, done: Boolean): Boolean =
    now in window(accountingDay(now, zone), zone) && (!done || whenDone == WhenDone.TICK)

/** How urgent: the end of today's window (sooner = more urgent). */
fun HabitSpec.urgency(now: Long, zone: ZoneId): Long = window(accountingDay(now, zone), zone).end

/** Where a swipe hides it until: the next start of its window after [now]. */
fun HabitSpec.nextWindowStart(now: Long, zone: ZoneId): Long {
    val today = accountingDay(now, zone)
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

/** The tile's one line, generated from the rule: done → when and how long; large → the week; else what today asks. */
fun HabitSpec.line(size: Size, done: DoneLine?, week: Week?): String = when {
    done != null -> "Done today at ${done.time}" + (done.minutes?.let { " · $it min" } ?: "")
    // Short enough to sit beside Play on a narrow tile at large text (phone round, 18 Dec).
    // No day to count yet (its first day): the day's own line, never "0 of 0".
    size == Size.LARGE && week != null && week.of > 0 -> "${week.done} of ${week.of} days"
    this.done.media != null -> "${this.done.media.minutes} min today"
    else -> "Today"
}

/**
 * Listened time for one app (spec §4): callbacks only report state changes, so a playing interval starts at [since] and is closed by the
 * next change; an open interval is counted up to "now" when read. Time is kept per accounting day (ISO date → ms), split at 04:00.
 */
@Serializable data class MediaTally(val days: Map<String, Long> = emptyMap(), val since: Long? = null) {
    fun playing(at: Long): MediaTally = if (since != null) this else copy(since = at)
    fun stopped(at: Long, zone: ZoneId): MediaTally = since?.let { MediaTally(add(days, it, at, zone), null) } ?: this
    fun playedOn(day: LocalDate, now: Long, zone: ZoneId): Long =
        (since?.let { add(days, it, now, zone) } ?: days)[day.toString()] ?: 0L
    /** Keeps the last seven accounting days (the large tile's week needs no more). */
    fun pruned(today: LocalDate): MediaTally = copy(days = days.filterKeys { runCatching { LocalDate.parse(it) }.getOrNull()?.let { d -> d > today.minusDays(7) } == true })
}

/** Adds the playing interval [from, to) to [days], split at each 04:00. */
private fun add(days: Map<String, Long>, from: Long, to: Long, zone: ZoneId): Map<String, Long> {
    val out = days.toMutableMap()
    var t = from
    while (t < to) {
        val day = accountingDay(t, zone)
        val end = minOf(to, startOf(day.plusDays(1), zone))
        out[day.toString()] = (out[day.toString()] ?: 0L) + (end - t)
        t = end
    }
    return out
}

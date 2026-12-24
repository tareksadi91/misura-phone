package com.misura.core.widget

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

/** Done days kept: two weeks covers this week's dots with room to spare. */
private const val KEEP_DONE = 14

/** A kept habit: the model-written [spec] plus the owner's state, which never goes into the description (spec §6). */
@Serializable data class HabitRecord(
    val id: String, val spec: HabitSpec, val enabled: Boolean = true, val hiddenUntil: Long = 0,
    val done: List<DoneMark> = emptyList(), val createdAt: Long,
)

/** The habit right now: done today (and the mark that says when), whether it shows, and its urgency. */
data class HabitToday(val done: Boolean, val mark: DoneMark?, val shows: Boolean, val urgency: Long)

/** [event] = the latest time of the habit's [HabitSpec.after] event (null = none seen, or the habit has none). */
fun HabitRecord.today(evidence: Evidence, now: Long, zone: ZoneId, event: Long? = null): HabitToday {
    val mark = done.lastOrNull { it.day == accountingDay(now, zone).toString() }
    val isDone = spec.isDone(evidence, mark != null)
    return HabitToday(isDone, mark, enabled && now >= hiddenUntil && spec.shows(now, zone, isDone, event), spec.urgency(now, zone, event))
}

/** Today marked done at [at] ([minutes] listened, or none for the owner's own mark). */
fun HabitRecord.markDone(at: Long, zone: ZoneId, minutes: Int? = null): HabitRecord {
    val day = accountingDay(at, zone).toString()
    return copy(done = (done.filter { it.day != day } + DoneMark(day, at, minutes)).takeLast(KEEP_DONE))
}

/** Records today's done once a session was finished: at the moment it reached the finish share, with that item's minutes; unchanged otherwise. */
fun HabitRecord.withEvidence(evidence: Evidence, now: Long, zone: ZoneId): HabitRecord {
    val t = today(evidence, now, zone)
    return if (t.mark == null && spec.isDone(evidence, false)) markDone(evidence.finishedAt!!, zone, if (spec.done.finish) ((evidence.finishedMs + 30_000L) / 60_000L).toInt() else null) else this
}

/** Swiped away: hidden until its next window. */
fun HabitRecord.hide(now: Long, zone: ZoneId, event: Long? = null): HabitRecord = copy(hiddenUntil = spec.nextWindowStart(now, zone, event))

/** This week since the widget was made (days before it existed don't count against it). */
fun HabitRecord.week(now: Long, zone: ZoneId, firstDay: DayOfWeek): Week =
    week(done.mapNotNull { runCatching { LocalDate.parse(it.day) }.getOrNull() }.toSet(), accountingDay(now, zone), firstDay, accountingDay(createdAt, zone))

/** The tile's line at its chosen size, today. */
fun HabitRecord.line(now: Long, zone: ZoneId, firstDay: DayOfWeek, done: DoneLine?, evidence: Evidence? = null): String =
    spec.line(spec.size, done, week(now, zone, firstDay), evidence)

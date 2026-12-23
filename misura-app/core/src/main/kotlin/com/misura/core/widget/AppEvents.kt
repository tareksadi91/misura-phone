package com.misura.core.widget

import java.time.LocalDateTime
import java.time.LocalTime
import java.time.MonthDay
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Something an app shows on its own screen that a widget can start after (owner, 23 Dec: "after I check in at the gym"). Reviewed per app,
 * as data like [com.misura.core.shortcut.APP_ACTIONS]: the model names an event by [pkg] and [id], code owns how it is recognised. Every
 * event is read the same way: a text equal to [label], then the next text is when it happened, in [pattern] (English month names). The
 * time is the one the app shows, so reopening the same screen later gives the same event, never a new one.
 */
data class AppEvent(val pkg: String, val id: String, val does: String, val label: String, val pattern: String)

/** Urban Sports Club's check-in pass (phone, 23 Dec): "Check-in:", then "Dec 23, 15:55", then a running timer; it is the screen shown
 *  right after the scan and stays up for hours (owner). */
val APP_EVENTS: List<AppEvent> = listOf(
    AppEvent("com.urbansportsclub", "check_in", "your Urban Sports Club check-in", "Check-in:", "MMM d, HH:mm"),
)

fun appEvent(pkg: String, id: String): AppEvent? = APP_EVENTS.firstOrNull { it.pkg == pkg && it.id == id }

/**
 * When [event] happened according to [texts] (an app window's texts in tree order), epoch ms, or null when the screen doesn't show it.
 * A shown date without a year is the latest such date not after [now] (a pass from 31 Dec read on 1 Jan is last year's); a minute of
 * clock difference between the app's server and this phone is not "the future". ponytail: one label language per event; an app shown
 * in another language shows no event (fails closed: the widget doesn't appear).
 */
fun AppEvent.seenIn(texts: List<String>, now: Long, zone: ZoneId): Long? {
    val i = texts.indexOfFirst { it.trim() == label }
    if (i < 0) return null
    val parsed = try { DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).parse(texts.getOrNull(i + 1)?.trim() ?: return null) } catch (_: DateTimeParseException) { return null }
    val day = MonthDay.from(parsed); val time = LocalTime.from(parsed)
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    for (year in listOf(today.year, today.year - 1)) {
        if (!day.isValidYear(year)) continue
        val at = LocalDateTime.of(day.atYear(year), time).atZone(zone).toInstant().toEpochMilli()
        if (at <= now + 60_000L) return at
    }
    return null
}

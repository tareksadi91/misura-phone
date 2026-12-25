package com.misura.core.widget

import kotlinx.serialization.Serializable

/**
 * An app's own home-screen widget that Misura hosts out of sight and reads for a habit tile (owner, 23 Dec: Freeletics' workout of the
 * day, with its picture). Reviewed per app as data, like [APP_EVENTS]: which of the app's widgets ([provider], its receiver class) and the
 * text it shows once today's session is done ([doneText]). Every reader reads the same way: the widget's texts give the tile's line, its
 * pictures (drawn without its texts) the tile's cover.
 */
data class AppWidgetReader(val pkg: String, val provider: String, val doneText: String)

/** Freeletics' Coach widget (phone, 23 Dec): "Well done" and "1 of 3 sessions" once trained, today's workout before. */
val APP_WIDGET_READERS: List<AppWidgetReader> = listOf(
    AppWidgetReader("com.freeletics.lite", "com.freeletics.feature.widget.GlanceLargeWidgetReceiver", "Well done"),
)

fun appWidgetReader(pkg: String?): AppWidgetReader? = APP_WIDGET_READERS.firstOrNull { it.pkg == pkg }

/** The widget says today's session is done. */
fun AppWidgetReader.isDone(texts: List<String>): Boolean = texts.any { it.trim().equals(doneText, ignoreCase = true) }

/**
 * The tile's line from the widget's texts: its first two words-bearing texts (not the done text, not a lone separator), joined as the
 * tiles join parts. ponytail: first two in tree order; a per-widget pick if a widget's order reads badly.
 */
fun AppWidgetReader.line(texts: List<String>): String? =
    texts.map { it.trim() }.filter { t -> t.any(Char::isLetterOrDigit) && !t.equals(doneText, ignoreCase = true) }.take(2).joinToString(" · ").ifEmpty { null }

/**
 * What the hosted widget was last seen saying about done (Astra, 23 Dec: a "Well done" left from yesterday must never close today's tile).
 * [notDoneAt] = the latest time it was seen not done; [doneAt] = when it was first seen done after that.
 */
@Serializable data class WidgetSeen(val notDoneAt: Long? = null, val doneAt: Long? = null) {
    fun saw(done: Boolean, at: Long): WidgetSeen = when {
        !done -> WidgetSeen(notDoneAt = at)
        notDoneAt != null && doneAt == null -> copy(doneAt = at)
        else -> this
    }

    /** When it became done, if it was seen not done at or after [since] first: the change happened after [since]. */
    fun doneAfter(since: Long): Long? = doneAt?.takeIf { notDoneAt != null && notDoneAt >= since }
}

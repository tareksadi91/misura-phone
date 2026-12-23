package com.misura.phone

import com.misura.core.widget.plays
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import com.misura.core.widget.DoneLine
import com.misura.core.widget.Size
import com.misura.core.widget.app
import com.misura.core.widget.line
import com.misura.core.widget.week
import com.misura.phone.widget.HabitActions
import com.misura.phone.widget.HabitNow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.WeekFields

/** A habit's key in Home's allocator, menu and rename state (a shortcut id never starts with it). */
internal const val WIDGET_KEY = "widget:"
internal fun widgetKey(h: HabitNow) = WIDGET_KEY + h.record.id

/**
 * One habit on Home at the size the allocator gave it: a tile (medium, large) or a line (small). Swipe hides it until its next window,
 * long-press opens the menu (Rename, Change size, Mark done when not done, Remove), the shortcut lines' own pattern; Rename turns it into
 * the same one-line field in place. [cover] loads the app's kept cover off the main thread ([coverTick] = a new one may be there).
 */
@Composable
internal fun HomeHabit(
    h: HabitNow, size: Size, now: Long, actions: HabitActions, menuOpen: Boolean, renaming: Boolean,
    onMenu: (String?) -> Unit, onEdit: (String?) -> Unit, onField: (Rect) -> Unit,
    cover: (String) -> android.graphics.Bitmap?, coverTick: Int,
    /** Home's scope, not this widget's: a save must outlive the line or tile it was started from (leaving edit mode moves it). */
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val ctx = LocalContext.current
    val spec = h.record.spec
    val key = widgetKey(h)
    val pkg = spec.app
    val appName = pkg?.let { com.misura.phone.screen.rememberAppName(it) }
    val mark = pkg?.let { com.misura.phone.screen.rememberAppMark(it) }
    val coverImage by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, pkg, coverTick) {
        value = pkg?.let { p -> withContext(Dispatchers.IO) { runCatching { cover(p)?.asImageBitmap() }.getOrNull() } }
    }
    val zone = ZoneId.systemDefault()
    val locale = java.util.Locale.getDefault()
    val firstDay = WeekFields.of(locale).firstDayOfWeek
    val week = h.record.week(now, zone, firstDay)
    // Done always has today's mark (Widgets.current records it when a session is finished): the time it was finished and that item's minutes.
    val done = h.today.mark?.let { m -> DoneLine(android.text.format.DateFormat.getTimeFormat(ctx).format(java.util.Date(m.at)), m.minutes) }
    // Not done yet: the app's own widget's words when it has some (today's workout), else the rule's line.
    val face = com.misura.phone.screen.HabitFace(spec.title, appName, h.shown?.takeIf { done == null } ?: spec.line(size, done, week, h.evidence), h.today.done, week,
        (0L until 7L).map { firstDay.plus(it).getDisplayName(TextStyle.NARROW, locale) }, coverImage, mark, spec.plays)
    fun run(block: suspend () -> Unit) = scope.launch { try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { } }
    var sizes by remember { mutableStateOf(false) }
    val menuActions = buildList {
        add(CustomAccessibilityAction("Rename") { onEdit(key); true })
        add(CustomAccessibilityAction("Change size") { onMenu(key); sizes = true; true })
        if (!h.today.done) add(CustomAccessibilityAction("Mark done") { run { actions.markDone(h) }; true })
        add(CustomAccessibilityAction("Remove") { run { actions.remove(h) }; true })
    }
    Box {
        if (renaming) RenameLine(spec.title, { ShortcutSign(pkg) }, "Widget name", onField) { title ->
            onEdit(null)
            if (title.isNotEmpty() && title != spec.title) run { actions.rename(h, title) }
        } else androidx.compose.runtime.key(key, h.record.hiddenUntil) {
            // A failed write throws inside SwipeTaskLine: the widget springs back and stays.
            com.misura.phone.screen.SwipeTaskLine("Hide", { actions.hide(h) }) { m ->
                if (size == Size.SMALL) com.misura.phone.screen.HabitLine(face, { actions.open(h) }, { sizes = false; onMenu(key) }, menuActions, m)
                else com.misura.phone.screen.HabitTile(face, size == Size.LARGE, { actions.open(h) }, { sizes = false; onMenu(key) }, menuActions, m)
            }
        }
        if (menuOpen) com.misura.phone.screen.MenuPopup(onDismiss = { onMenu(null); sizes = false }) {
            if (sizes) Size.entries.forEach { s ->
                com.misura.phone.screen.MenuItem((if (s == spec.size) "✓ " else "") + s.name.lowercase().replaceFirstChar { it.uppercase() }) {
                    onMenu(null); sizes = false; if (s != spec.size) run { actions.size(h, s) }
                }
            } else {
                com.misura.phone.screen.MenuItem("Rename") { onMenu(null); onEdit(key) }
                com.misura.phone.screen.MenuItem("Change size") { sizes = true }
                if (!h.today.done) com.misura.phone.screen.MenuItem("Mark done") { onMenu(null); run { actions.markDone(h) } }
                com.misura.phone.screen.MenuItem("Remove") { onMenu(null); run { actions.remove(h) } }
            }
        }
    }
}

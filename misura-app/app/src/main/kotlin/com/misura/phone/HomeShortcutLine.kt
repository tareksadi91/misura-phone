package com.misura.phone

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.misura.core.shortcut.Shortcut
import com.misura.phone.cards.M
import com.misura.phone.cards.ST
import com.misura.phone.cards.u
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The menu's corner radius (AppSheet.kt MenuPopup): a held or renamed line takes the same surface. */
private val LINE_CARD = RoundedCornerShape(14.dp)

/** The line being held: which one, how far the finger has pulled it from where it sat, and how tall a line is. */
internal class LineDrag {
    var id by mutableStateOf<String?>(null)
    var offset by mutableFloatStateOf(0f)
    var rowPx by mutableFloatStateOf(0f)
}

/** The place (of [count] lines) a line that started at [from] and was pulled [offsetPx] down (up is negative) would drop into. */
internal fun dropIndex(from: Int, offsetPx: Float, rowPx: Float, count: Int): Int =
    if (from < 0 || rowPx <= 0f) from else (from + (offsetPx / rowPx).roundToInt()).coerceIn(0, maxOf(count - 1, 0))

/** Which way line [i] steps aside (-1 up, +1 down, 0 stays) while the line at [from] is held over place [to]. */
internal fun roomShift(i: Int, from: Int, to: Int): Int = when {
    i == from -> 0
    from < to && i in (from + 1)..to -> -1
    to < from && i in to until from -> 1
    else -> 0
}

/**
 * One kept shortcut as a Home line: tap opens it, a swipe removes it, a long-press opens the menu (Rename, Remove from Home), and holding on
 * after the long-press and moving the finger up or down lifts the line (the menu closes) so it can be dropped in another place.
 * [renaming] turns the line into a text field in place. [shown] is every shortcut line on Home, in order; [onMove] puts the line at the place
 * of the one it is given. A failure comes back as an [onFail] note under the line, never as a changed line.
 */
@Composable
internal fun ShortcutLine(
    sc: Shortcut, index: Int, shown: List<Shortcut>, drag: LineDrag, menuOpen: Boolean, renaming: Boolean,
    onMenu: (String?) -> Unit, onEdit: (String?) -> Unit, onOpen: () -> Unit,
    onRemove: suspend () -> Unit, onRename: suspend (String) -> Unit, onMove: suspend (Shortcut) -> Unit,
    onFail: (String) -> Unit, onField: (Rect) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val held = drag.id == sc.id
    val appName = sc.app?.let { com.misura.phone.screen.rememberAppName(it) }
    var heightPx by remember { mutableFloatStateOf(0f) }
    val menuNow by rememberUpdatedState(menuOpen)
    val shownNow by rememberUpdatedState(shown)
    // The gesture handler outlives a drop, so every place it needs is read from the current list, never from the first composition.
    val indexNow by rememberUpdatedState(index)
    // Where the held line would drop, and how far this line steps aside to make room (a short slide).
    val over by remember { derivedStateOf { drag.id?.let { id -> dropIndex(shownNow.indexOfFirst { it.id == id }, drag.offset, drag.rowPx, shownNow.size) } } }
    val room = remember { Animatable(0f) }
    LaunchedEffect(over) {
        val to = over
        val id = drag.id
        if (to == null || id == null) room.snapTo(0f)
        else room.animateTo(roomShift(indexNow, shownNow.indexOfFirst { it.id == id }, to) * drag.rowPx, tween(160, easing = M.ease))
    }
    suspend fun move(over: Shortcut) {
        try { onMove(over) } catch (e: CancellationException) { throw e } catch (_: Exception) { onFail("Couldn't move. Try again.") }
    }
    suspend fun drop() {
        val from = indexNow
        val to = dropIndex(from, drag.offset, drag.rowPx, shownNow.size)
        try {
            animate(drag.offset, (to - from) * drag.rowPx, animationSpec = tween(140, easing = M.ease)) { v, _ -> drag.offset = v }
            if (to != from) try { onMove(shownNow[to]) } catch (e: CancellationException) { throw e } catch (_: Exception) {
                animate(drag.offset, 0f, animationSpec = tween(140, easing = M.ease)) { v, _ -> drag.offset = v }
                onFail("Couldn't move. Try again.")
            }
        } finally { drag.id = null; drag.offset = 0f }
    }
    val actions = buildList {
        add(CustomAccessibilityAction("Rename") { onEdit(sc.id); true })
        if (index > 0) add(CustomAccessibilityAction("Move up") { scope.launch { move(shown[index - 1]) }; true })
        if (index < shown.lastIndex) add(CustomAccessibilityAction("Move down") { scope.launch { move(shown[index + 1]) }; true })
    }
    Column(Modifier.zIndex(if (held) 1f else 0f)
        // Seen first, consumed only once the line is lifted: after the long-press, the holding finger's first real move up or down lifts it.
        .pointerInput(sc.id) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val threshold = maxOf(8.dp.toPx(), viewConfiguration.touchSlop)
                var last = down.position
                var origin: Offset? = null
                var lifted = false
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) { if (lifted) change.consume(); break }
                    if (lifted) drag.offset += change.position.y - last.y
                    else if (menuNow) {
                        // A wobble of the holding finger counts from where it was when the menu opened.
                        val o = origin ?: last.also { origin = it }
                        if (abs(change.position.y - o.y) > threshold) {
                            lifted = true
                            drag.rowPx = heightPx; drag.offset = change.position.y - o.y; drag.id = sc.id
                            onMenu(null)
                        }
                    }
                    if (lifted) change.consume()
                    last = change.position
                }
                if (lifted) scope.launch { drop() }
            }
        }
        .graphicsLayer {
            if (drag.id == null) return@graphicsLayer
            if (held) { translationY = drag.offset; scaleX = 1.03f; scaleY = 1.03f } else translationY = room.value
        }) {
        Box(Modifier.onSizeChanged { heightPx = it.height.toFloat() }) {
            // The menu's own surface behind a lifted or renamed line, reaching a little past the text so the text does not touch its edge.
            if (held || renaming) Box(Modifier.matchParentSize().layout { m, c ->
                val extra = 6.u.roundToPx()
                val p = m.measure(Constraints.fixed(c.maxWidth + 2 * extra, c.maxHeight))
                layout(c.maxWidth, c.maxHeight) { p.place(-extra, 0) }
            }.then(if (held) Modifier.shadow(18.dp, LINE_CARD) else Modifier).background(M.surface, LINE_CARD))
            if (renaming) RenameLine(sc.title, { ShortcutSign(sc.app) }, "Shortcut name", onField) { title ->
                onEdit(null)
                if (title.isNotEmpty() && title != sc.title) scope.launch {
                    try { onRename(title) } catch (e: CancellationException) { throw e } catch (_: Exception) { onFail("Couldn't rename. Try again.") }
                }
            } else TaskLine(sc.title, com.misura.phone.screen.shortcutSays(sc.title, appName) + ", shortcut", { ShortcutSign(sc.app) }, action = "Remove", onRemove = onRemove,
                onLongClick = { onMenu(sc.id) }, longLabel = "Rename, move or remove", moreActions = actions) { onOpen() }
            if (menuOpen) com.misura.phone.screen.MenuPopup(onDismiss = { onMenu(null) }) {
                com.misura.phone.screen.MenuItem("Rename") { onMenu(null); onEdit(sc.id) }
                com.misura.phone.screen.MenuItem("Remove from Home") {
                    onMenu(null)
                    scope.launch {
                        try { onRemove() } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { onFail("Couldn't remove. Try again.") }
                    }
                }
            }
        }
    }
}

/** A line as a one-line text field in the line's own place and type: the title selected, the keyboard up; Done hands over the trimmed text. Shortcuts and habit widgets. */
@Composable
internal fun RenameLine(title: String, sign: @Composable () -> Unit, label: String, onField: (Rect) -> Unit, onDone: (String) -> Unit) {
    val state = rememberTextFieldState(title, TextRange(0, title.length))
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus(); keyboard?.show() }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).onGloballyPositioned { onField(it.boundsInWindow()) }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.u)) {
        Box(Modifier.width(14.u), contentAlignment = Alignment.Center) { sign() }
        CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(M.orange, M.orange.copy(alpha = .45f))) {
            BasicTextField(state, Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = label },
                textStyle = ST.step, cursorBrush = SolidColor(M.orange), lineLimits = TextFieldLineLimits.SingleLine,
                inputTransformation = InputTransformation { if (length > Shortcut.MAX_TITLE) revertAllChanges() },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                onKeyboardAction = KeyboardActionHandler { keyboard?.hide(); onDone(state.text.toString().trim()) })
        }
    }
}

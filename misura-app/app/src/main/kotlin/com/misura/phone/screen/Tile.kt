package com.misura.phone.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.misura.core.widget.Dot
import com.misura.core.widget.Week
import com.misura.phone.cards.Hanken
import com.misura.phone.cards.Kind
import com.misura.phone.cards.LocalRadii
import com.misura.phone.cards.Looks
import com.misura.phone.cards.M
import com.misura.phone.cards.MButton
import com.misura.phone.cards.ST
import com.misura.phone.cards.T
import com.misura.phone.cards.s
import com.misura.phone.cards.u

/**
 * What one widget shows, in the parts every widget use shares (design-system §13 "Home widget spot: one tile, every use"). [Tile] draws
 * Medium and Large, [TileLine] draws Small. Neither knows which use made the face: a new use maps onto these parts, or the design system
 * changes first. Done and on-image are not fields: done = [End.Done], on-image = a [cover].
 */
data class TileFace(
    val top: Top, val title: String,
    /** At most one middle row. */
    val middle: Middle? = null,
    /** The one line: beside the button, or above the strip while [progress] is set. */
    val line: String,
    /** 0..1: next-up's 14-segment strip in the button row (a trip under way, a delivery). Independent of [middle]. */
    val progress: Float? = null,
    val end: End,
    /** The app's own picture behind everything, faded from the text side; drained to grey once done. */
    val cover: ImageBitmap? = null,
) {
    sealed interface Top {
        /** An app is the subject (habit, live): its mark on the left, its name as the label. */
        data class App(val name: String, val mark: ImageBitmap?) : Top
        /** An event is the subject (next-up): its label on the left, the mark of the app that opens it on the right. */
        data class Event(val label: String, val mark: (@Composable () -> Unit)?) : Top
    }
    sealed interface Middle {
        data class Facts(val text: String) : Middle
        data class Week(val week: com.misura.core.widget.Week, val labels: List<String>) : Middle
    }
    sealed interface End {
        data class Button(val word: String) : End
        data object Done : End
    }
    val done: Boolean get() = end == End.Done
}

const val PROGRESS_SEGMENTS = 14

/** The drawn colour of a strip segment, for tests. */
internal val SegmentColor = androidx.compose.ui.semantics.SemanticsPropertyKey<androidx.compose.ui.graphics.Color>("SegmentColor")

/** Segments before the current position are done; this one is "now" (the strip never shows as finished while on the way). */
internal fun nowSegment(progress: Float): Int = (progress.coerceIn(0f, 1f) * PROGRESS_SEGMENTS).toInt().coerceAtMost(PROGRESS_SEGMENTS - 1)

/** 9 Dec: the line is quieter than card body (12, not 14) so the time and the station fit beside the button. Home's fit check reads it too. */
internal fun detail() = T.line.copy(fontSize = 12.s)

/** The facts line: the card line type (13) in the text colour, a step above the line (12, quiet); Home's fit check reads it too. */
internal fun factsStyle() = T.line.copy(color = M.text)

/** The compact button's padding, top plus bottom (MButton compact: 6 u each); Home's fit check reads it. */
internal val TILE_BUTTON_PAD = 12.u

/** The week's row: a label above each dot; Home's fit check reads these sizes. */
internal val WEEK_GAP = 10.u
internal val WEEK_DOT = 12.u
internal val WEEK_LABEL_GAP = 6.u

private val PAD = 12.u
private val ROW_GAP = 4.u
private val BOTTOM_TOP = 6.u
private val MARK = 16.u
/** Home's gap above the tile, counted once in [tileHeight] (the allocator's tile heights include it). */
private val TILE_GAP = 12.u

private val textShadow get() = Shadow(M.scrim.copy(alpha = .5f), Offset(0f, 1f), 8f)
private val labelStyle get() = if (Looks.nothing) T.src else T.src.copy(fontFamily = Hanken)
private fun label(text: String) = if (Looks.nothing) text.uppercase() else text

/**
 * A widget at Medium or Large (Large = the face carries this week as its middle). Only the button taps; long-press, accessibility actions
 * and swipe are the caller's [modifier]. Anatomy and paddings: label row, title, the middle row, the line (above the strip while under
 * way), then the line or strip beside one button.
 */
@Composable
fun Tile(face: TileFace, onButton: () -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(LocalRadii.current.card)
    val cover = face.cover
    val onCover = M.onImage
    fun TextStyle.read() = if (cover != null) copy(shadow = textShadow) else this
    Box(modifier.fillMaxWidth().clip(shape).background(M.surface, shape)) {
        if (cover != null) {
            Image(cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop,
                colorFilter = if (face.done) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null)
            // The mockup's fade: rgba(0,0,0,.55) on the text side to .08 on the far side; once done a little flatter (.5 → .2).
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                if (face.done) listOf(M.scrim.copy(alpha = .5f), M.scrim.copy(alpha = .2f)) else listOf(M.scrim.copy(alpha = .55f), M.scrim.copy(alpha = .08f)))))
        }
        Column(Modifier.padding(PAD), verticalArrangement = Arrangement.spacedBy(ROW_GAP)) {
            // The label row is always at least the mark's height, with or without a mark, as [tileHeight] counts it; the label stays centred in it.
            Row(Modifier.heightIn(min = MARK), verticalAlignment = Alignment.CenterVertically) {
                when (val top = face.top) {
                    is TileFace.Top.App -> {
                        top.mark?.let { Image(it, null, Modifier.size(MARK), colorFilter = ColorFilter.tint(if (cover != null) onCover else M.text2)) }
                        Text(label(top.name), style = labelStyle.read(), color = if (cover != null) onCover else M.tileLabel, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(start = if (top.mark != null) 8.u else 0.dp).testTag("tile-label"))
                    }
                    is TileFace.Top.Event -> {
                        Text(label(top.label), style = labelStyle, color = M.tileLabel, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).testTag("tile-label"))
                        top.mark?.let { m -> Box(Modifier.padding(start = 8.u)) { m() } }
                    }
                }
            }
            Text(face.title, style = T.who.read(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("tile-title"))
            when (val mid = face.middle) {
                // 16 Dec: the trip facts get their own full-width line, in the text colour (read at a glance in a busy station), never beside the button.
                is TileFace.Middle.Facts -> Text(mid.text, style = factsStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("tile-facts"))
                is TileFace.Middle.Week -> WeekRow(mid.week, mid.labels, cover != null)
                null -> Unit
            }
            val line = @Composable { Text(face.line, style = detail().copy(color = if (cover != null) onCover else M.text2).read(), maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("tile-detail")) }
            if (face.progress != null) line()
            Row(Modifier.padding(top = BOTTOM_TOP), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(end = 10.u)) { face.progress?.let { Strip(it) } ?: line() }
                when (val end = face.end) {
                    TileFace.End.Done -> DoneMark(onTile = true, color = if (cover != null) onCover else M.text)
                    // On a cover the outline would not read, so the button is filled white in both looks (owner 23 Dec: orange fights the picture).
                    is TileFace.End.Button -> MButton(end.word, if (cover != null) Kind.OnImage else Kind.Forward, compact = true, onClick = onButton)
                }
            }
        }
    }
}

/**
 * The height [Tile] takes on Home, its top gap included, from only what changes it: the measured label, title, line and button heights
 * (one line each), this week's label height when Large, and whether a strip shows. The facts line is not counted: Home adds it from the
 * room left after allocation. One place with [Tile]'s own spacing, so the two never drift apart.
 */
internal fun tileHeight(label: Dp, title: Dp, line: Dp, button: Dp, weekLabel: Dp? = null, progress: Boolean = false): Dp {
    val rows = listOfNotNull(maxOf(MARK, label), title, weekLabel?.let { WEEK_GAP + it + WEEK_LABEL_GAP + WEEK_DOT }, if (progress) line else null,
        BOTTOM_TOP + if (progress) button else maxOf(line, button))
    return TILE_GAP + PAD * 2 + rows.fold(0.dp) { a, h -> a + h } + ROW_GAP * (rows.size - 1)
}

@Composable
private fun Strip(progress: Float) {
    val now = nowSegment(progress)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.u)) {
        repeat(PROGRESS_SEGMENTS) { i ->
            val (tag, color) = when {
                i < now -> "seg-done" to M.text
                i == now -> "seg-now" to M.orange
                else -> "seg-rest" to M.barOff
            }
            Box(Modifier.weight(1f).height(8.u).background(color, androidx.compose.foundation.shape.RoundedCornerShape(2.u)).testTag(tag).semantics { this[SegmentColor] = color })
        }
    }
}

@Composable
private fun WeekRow(week: Week, labels: List<String>, onImage: Boolean) {
    Row(Modifier.fillMaxWidth().padding(top = WEEK_GAP), horizontalArrangement = Arrangement.SpaceBetween) {
        week.dots.forEachIndexed { i, d ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(WEEK_LABEL_GAP)) {
                Text(label(labels.getOrElse(i) { "" }), style = labelStyle.copy(shadow = if (onImage) textShadow else null),
                    color = if (onImage) M.onImage else M.text2, maxLines = 1)
                val dot = Modifier.size(WEEK_DOT)
                Box(when (d) {
                    Dot.DONE -> dot.background(M.text, CircleShape)
                    Dot.TODAY -> dot.border(2.dp, M.text, CircleShape)
                    Dot.EMPTY -> dot.background(M.barOff, CircleShape)
                }.testTag("week-" + d.name.lowercase()))
            }
        }
    }
}

/**
 * A widget at Small: a Home line like a shortcut (mark, title, a ring at the end); done = title in text-2 and the [DoneMark]. Tap opens,
 * [openLabel] is what the tap does (it stays when done: a ticked habit still plays), long-press opens the caller's menu ([menuLabel] says what it holds); the swipe is the caller's ([SwipeTaskLine]). The ring is quiet text-2
 * (never the orange "ready for your go" ring).
 */
@Composable
fun TileLine(face: TileFace, onOpen: () -> Unit, openLabel: String, onMenu: () -> Unit, menuLabel: String, menuActions: List<CustomAccessibilityAction>, modifier: Modifier = Modifier) {
    val mark = (face.top as? TileFace.Top.App)?.mark
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp)
        .combinedClickable(role = Role.Button, onClickLabel = openLabel, onLongClickLabel = menuLabel, onLongClick = onMenu, onClick = onOpen)
        .semantics(mergeDescendants = true) { contentDescription = face.title + if (face.done) ", done today" else ""; customActions = menuActions }
        .padding(vertical = 12.dp).testTag("tile-row"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.u)) {
        Box(Modifier.width(14.u), contentAlignment = Alignment.Center) {
            mark?.let { Image(it, null, Modifier.size(MARK), colorFilter = ColorFilter.tint(M.text2)) } ?: LineIcon(Icon.Pin)
        }
        Text(face.title, style = ST.step, color = if (face.done) M.text2 else M.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (face.done) DoneMark(onTile = false)
        else Box(Modifier.size(14.u).border(1.5.dp, M.text2, CircleShape))
    }
}

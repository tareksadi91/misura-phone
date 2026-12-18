package com.misura.phone.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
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
import com.misura.phone.cards.u

/** What a habit tile or line shows, already worked out from its rules (core `line`, `week`) and the phone (app name, mark, cover). */
data class HabitFace(
    val title: String, val appName: String?, val line: String, val done: Boolean, val week: Week?, val weekLabels: List<String>,
    val cover: ImageBitmap?, val mark: ImageBitmap?,
)

/** The button's label: the same glyph-and-word as the approved mockup. */
const val HABIT_PLAY = "▶ Play"

/** The tile's label type on a cover, and the soft shadow that keeps text readable over any picture. */
private val textShadow get() = Shadow(M.scrim.copy(alpha = .5f), Offset(0f, 1f), 8f)
private val onCover get() = M.onImage

/** The week's row: a label above each dot; Home's fit check reads these sizes. */
internal val WEEK_GAP = 10.u
internal val WEEK_DOT = 12.u
internal val WEEK_LABEL_GAP = 6.u

/**
 * A habit tile (spec §2, design-system §13): the app's cover as background with a dark fade from the text side, or the plain card surface
 * without one; app mark and name (label), title, (large: this week's seven dots), then the one line beside Play, which only opens.
 * Done: the same tile, cover drained to grey, a ✓ in place of the button. Same anatomy and paddings as [NextUpTile].
 */
@Composable
fun HabitTile(face: HabitFace, large: Boolean, onPlay: () -> Unit, onMenu: () -> Unit, menuActions: List<CustomAccessibilityAction>, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(LocalRadii.current.card)
    val cover = face.cover
    fun TextStyle.read() = if (cover != null) copy(shadow = textShadow) else this
    Box(modifier.fillMaxWidth().clip(shape).background(M.surface, shape)
        .pointerInput(Unit) { detectTapGestures(onLongPress = { onMenu() }) }
        .semantics { customActions = menuActions }.testTag("habit-tile")) {
        if (cover != null) {
            Image(cover, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop,
                colorFilter = if (face.done) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null)
            // The mockup's fade: rgba(0,0,0,.55) on the text side to .08 on the far side; once done a little flatter (.5 → .2).
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                if (face.done) listOf(M.scrim.copy(alpha = .5f), M.scrim.copy(alpha = .2f)) else listOf(M.scrim.copy(alpha = .55f), M.scrim.copy(alpha = .08f)))))
        }
        Column(Modifier.padding(12.u), verticalArrangement = Arrangement.spacedBy(4.u)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                face.mark?.let { Image(it, null, Modifier.size(16.u).padding(end = 0.dp), colorFilter = ColorFilter.tint(if (cover != null) onCover else M.text2)) }
                val label = face.appName.orEmpty()
                Text(if (Looks.nothing) label.uppercase() else label, style = (if (Looks.nothing) T.src else T.src.copy(fontFamily = Hanken)).read(),
                    color = if (cover != null) onCover else M.tileLabel, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = if (face.mark != null) 8.u else 0.dp).heightIn(min = 16.u).testTag("habit-label"))
            }
            Text(face.title, style = T.who.read(), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("habit-title"))
            if (large && face.week != null) WeekRow(face.week, face.weekLabels, cover != null)
            Row(Modifier.padding(top = 6.u), verticalAlignment = Alignment.CenterVertically) {
                Text(face.line, style = detail().copy(color = if (cover != null) onCover else M.text2).read(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 10.u).testTag("habit-line"))
                if (face.done) Text("✓", style = T.who.read(), color = M.text, modifier = Modifier.semantics { contentDescription = "Done" }.testTag("habit-done"))
                // On a cover the outline would not read, so Play is filled (Misura orange, Nothing white, as the approved mockup); it still only opens.
                else MButton(HABIT_PLAY, if (cover != null) Kind.Commit else Kind.Forward, compact = true, onClick = onPlay)
            }
        }
    }
}

@Composable
private fun WeekRow(week: Week, labels: List<String>, onImage: Boolean) {
    Row(Modifier.fillMaxWidth().padding(top = WEEK_GAP), horizontalArrangement = Arrangement.SpaceBetween) {
        week.dots.forEachIndexed { i, d ->
            Column(Modifier.width(30.u), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(WEEK_LABEL_GAP)) {
                Text(labels.getOrElse(i) { "" }.let { if (Looks.nothing) it.uppercase() else it }, style = (if (Looks.nothing) T.src else T.src.copy(fontFamily = Hanken)).copy(shadow = if (onImage) textShadow else null),
                    color = if (onImage) onCover else M.text2, maxLines = 1)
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
 * The small size: a Home line like a shortcut (mark, title, a ring at the end); done = title in text-2 and a ✓. Tap opens, long-press
 * opens the menu; the swipe is the caller's ([SwipeTaskLine]). The ring is quiet text-2 (never the orange "ready for your go" ring).
 */
@Composable
fun HabitLine(face: HabitFace, onOpen: () -> Unit, onMenu: () -> Unit, menuActions: List<CustomAccessibilityAction>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp)
        .combinedClickable(role = Role.Button, onClickLabel = "Open", onLongClickLabel = "Rename, change size, mark done or remove", onLongClick = onMenu, onClick = onOpen)
        .semantics(mergeDescendants = true) { contentDescription = face.title + if (face.done) ", done today" else ""; customActions = menuActions }
        .padding(vertical = 12.dp).testTag("habit-row"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.u)) {
        Box(Modifier.width(14.u), contentAlignment = Alignment.Center) {
            face.mark?.let { Image(it, null, Modifier.size(16.u), colorFilter = ColorFilter.tint(M.text2)) } ?: LineIcon(Icon.Pin)
        }
        Text(face.title, style = ST.step, color = if (face.done) M.text2 else M.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (face.done) Text("✓", style = ST.step, color = M.text)
        else Box(Modifier.size(14.u).border(1.5.dp, M.text2, CircleShape))
    }
}

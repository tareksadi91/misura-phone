package com.misura.phone.screen

import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalDensity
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
    /** The button starts it (a reviewed app action) instead of only opening the app: "▶ Play" vs "Open". */
    val plays: Boolean,
)

/** The button's label: the same glyph-and-word as the approved mockup, only when the tap starts it; otherwise it says it opens (owner, 23 Dec). */
const val HABIT_PLAY = "▶ Play"
const val HABIT_OPEN = "Open"

/** The same tile and line every widget uses ([Tile], [TileLine]), filled from a habit; [large] adds this week as the middle row. */
fun HabitFace.toTile(large: Boolean) = TileFace(
    top = TileFace.Top.App(appName.orEmpty(), mark), title = title,
    middle = if (large && week != null) TileFace.Middle.Week(week, weekLabels) else null,
    line = line, end = if (done) TileFace.End.Done else TileFace.End.Button(if (plays) HABIT_PLAY else HABIT_OPEN), cover = cover,
)

/** A habit at Medium or Large: the shared [Tile]; long-press opens its menu, the menu's entries are TalkBack actions too. */
@Composable
fun HabitTile(face: HabitFace, large: Boolean, onPlay: () -> Unit, onMenu: () -> Unit, menuActions: List<CustomAccessibilityAction>, modifier: Modifier = Modifier) =
    Tile(face.toTile(large), onPlay, modifier.pointerInput(Unit) { detectTapGestures(onLongPress = { onMenu() }) }
        .semantics { customActions = menuActions }.testTag("habit-tile"))

/** A habit at Small: the shared [TileLine]. */
@Composable
fun HabitLine(face: HabitFace, onOpen: () -> Unit, onMenu: () -> Unit, menuActions: List<CustomAccessibilityAction>, modifier: Modifier = Modifier) =
    TileLine(face.toTile(false), onOpen, if (face.plays) "Play" else "Open", onMenu, "Rename, change size, mark done or remove", menuActions, modifier)

/**
 * A habit's done mark, drawn per look (design-system §13, owner-approved 18 Dec), never a font glyph: Misura = the cut tick (flat-cut ends,
 * heavier short arm) in the accent, on the line and the tile; Nothing = "DONE" in the label's dot capitals on the line and the dot tick on
 * the tile, both in [color]. Sized to the line's text, a little larger on the tile. TalkBack reads "Done".
 */
@Composable
fun DoneMark(onTile: Boolean, color: androidx.compose.ui.graphics.Color = M.text) {
    val tag = Modifier.testTag("habit-done").clearAndSetSemantics { contentDescription = "Done" }
    if (Looks.nothing && !onTile) { Text("DONE", style = T.src.copy(fontSize = ST.step.fontSize), color = color, maxLines = 1, modifier = tag); return }
    val side = with(LocalDensity.current) { (if (onTile) T.who.fontSize * 1.4f else ST.step.fontSize * 1.3f).toDp() }
    val accent = M.orange
    Canvas(tag.size(side)) {
        if (Looks.nothing) {
            // N1: seven dots on a 7 × 7 grid, radius 0.42 of the step.
            val g = size.width / 7
            for ((x, y) in DOT_TICK) drawCircle(color, g * .42f, Offset((x + .5f) * g, (y + .5f) * g))
        } else {
            // M1: the polygon in a 40-unit box, centred on its own bounds (x −18…22, y −18…16).
            val k = size.width / 40
            val path = Path().apply {
                CUT_TICK.forEachIndexed { i, (x, y) -> val px = (x - 2 + 20) * k; val py = (y + 1 + 20) * k; if (i == 0) moveTo(px, py) else lineTo(px, py) }
                close()
            }
            drawPath(path, accent)
        }
    }
}

private val CUT_TICK = listOf(-18f to 2f, -10f to -6f, -3f to 2f, 14f to -18f, 22f to -10f, -3f to 16f)
private val DOT_TICK = listOf(0 to 3, 1 to 4, 2 to 5, 3 to 4, 4 to 3, 5 to 2, 6 to 1)

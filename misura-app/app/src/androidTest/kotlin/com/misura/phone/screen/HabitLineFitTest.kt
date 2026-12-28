package com.misura.phone.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.misura.core.shortcut.Target
import com.misura.core.widget.DoneRule
import com.misura.core.widget.HabitSpec
import com.misura.core.widget.HabitWindow
import com.misura.core.widget.Size
import com.misura.core.widget.Week
import com.misura.core.widget.line
import com.misura.phone.screen.HabitFace
import com.misura.phone.screen.HabitTile
import org.junit.Assert.assertFalse
import org.junit.Test

/** Real text measurement (Robolectric has none). Phone round (task 71): the tile's one line fits beside Play on a narrow tile (310 dp: a pick card page on a 411 dp phone, previews scaled only in drawing), both tile sizes, both looks. */
class HabitLineFitTest {
    @get:org.junit.Rule val rule = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val spec = HabitSpec(title = "Daily meditation", target = Target.App("com.example.audio"), window = HabitWindow("04:00", "04:00"), done = DoneRule(finish = true))

    private fun fits(size: Size) {
        val week = Week(List(7) { com.misura.core.widget.Dot.EMPTY }, 3, 4)
        val face = HabitFace(spec.title, "Audio", spec.line(size, null, week.copy(of = if (size == Size.LARGE) 4 else 0),
            com.misura.core.widget.Evidence(playedMs = 12 * 60_000L, durationMs = 20 * 60_000L, played = true)), false, week, List(7) { "M" }, null, null, plays = true) // the wider label
        rule.setContent { com.misura.phone.cards.MisuraSurface { 
            // The phone's default text size.
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(androidx.compose.ui.platform.LocalDensity.current.density, 1.0f)) {
                Box(Modifier.width(310.dp)) { HabitTile(face, size == Size.LARGE, {}, {}, emptyList()) } }  } }
        val results = mutableListOf<TextLayoutResult>()
        rule.onNode(hasTestTag("tile-detail"), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        assertFalse("${face.line} is cut at 310 dp", results.single().let { it.hasVisualOverflow || it.isLineEllipsized(0) })
    }

    @Test fun mediumLineFits() = fits(Size.MEDIUM)
    @Test fun largeLineFits() = fits(Size.LARGE)
    @Test fun nothingLookLinesFit() {
        com.misura.phone.cards.Looks.use(com.misura.phone.cards.Look.NOTHING)
        try { fits(Size.MEDIUM) } finally { com.misura.phone.cards.Looks.use(com.misura.phone.cards.Look.MISURA) }
    }
}

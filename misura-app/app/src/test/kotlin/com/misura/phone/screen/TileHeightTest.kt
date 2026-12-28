package com.misura.phone.screen

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.misura.core.nextup.NextKind
import com.misura.core.nextup.NextOpen
import com.misura.core.nextup.NextUp
import com.misura.core.widget.Dot
import com.misura.core.widget.Week
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.cards.T
import com.misura.phone.cards.u
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * Home allocates tile room from [tileHeight], never from the drawn tile, so the two must agree: every face the uses produce, drawn by the
 * real [Tile] in both looks, is as tall as [tileHeight] says (top gap aside; the facts line on top, as Home adds it after allocation; a
 * done tile may be shorter, its room keeps the button's height).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class TileHeightTest {
    @get:Rule val compose = createComposeRule()
    private val systemFonts = Looks.fontDir
    @After fun reset() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    @Test fun drawnHeightIsTheAllocatedHeightMisura() = check(Look.MISURA)
    @Test fun drawnHeightIsTheAllocatedHeightNothing() = check(Look.NOTHING)

    private fun next(progress: Float? = null, facts: String? = null) =
        NextUp(1, 0, NextKind.TRAIN, progress != null, "Next · train", "ICE 1234 09:14 → Berlin", "in 40 min · Platform 7", progress, "Open trip",
            NextOpen.Event(1), null, facts = facts)
    private fun habit(done: Boolean = false) = HabitFace("Daily Meditation", "Waking Up", "Today's session", done,
        Week(List(7) { if (it < 3) Dot.DONE else Dot.EMPTY }, 3, 7), listOf("M", "T", "W", "T", "F", "S", "S"), null, null, plays = true)

    private fun check(look: Look) {
        Looks.fontDir = NextUpTileTest.fonts; Looks.use(look)
        data class Case(val name: String, val face: TileFace, val expect: (h: (String, TextStyle) -> Dp) -> Dp, val atMost: Boolean = false)
        val wk = "M"
        val cases = listOf(
            Case("event", next().toTile(null), { h -> tileHeight(h("Next · train", T.src), h("x", T.who), h("in 40 min", detail()), h("Open trip", T.btn) + TILE_BUTTON_PAD) }),
            Case("event under way", next(.4f).toTile(null), { h -> tileHeight(h("Next · train", T.src), h("x", T.who), h("in 40 min", detail()), h("Open trip", T.btn) + TILE_BUTTON_PAD, progress = true) }),
            Case("event under way with facts", next(.4f, "Coach 12 · Seat 45").toTile(null), { h ->
                tileHeight(h("Next · train", T.src), h("x", T.who), h("in 40 min", detail()), h("Open trip", T.btn) + TILE_BUTTON_PAD, progress = true) + h("Coach", factsStyle()) + 4.u }),
            Case("habit medium", habit().toTile(false), { h -> tileHeight(h("Waking Up", T.src), h("x", T.who), h("Today", detail()), h(HABIT_PLAY, T.btn) + TILE_BUTTON_PAD) }),
            Case("habit large", habit().toTile(true), { h -> tileHeight(h("Waking Up", T.src), h("x", T.who), h("Today", detail()), h(HABIT_PLAY, T.btn) + TILE_BUTTON_PAD, weekLabel = h(wk, T.src)) }),
            Case("habit done", habit(done = true).toTile(true), { h -> tileHeight(h("Waking Up", T.src), h("x", T.who), h("Today", detail()), h(HABIT_PLAY, T.btn) + TILE_BUTTON_PAD, weekLabel = h(wk, T.src)) }, atMost = true),
        )
        val expected = mutableMapOf<String, Dp>()
        var gap = 0
        compose.setContent {
            val measure = rememberTextMeasurer()
            val base = LocalTextStyle.current
            val density = LocalDensity.current
            fun h(text: String, style: TextStyle): Dp = with(density) {
                measure.measure(AnnotatedString(text), base.merge(style), maxLines = 1, constraints = Constraints(maxWidth = 1000)).size.height.toDp()
            }
            gap = with(density) { 12.u.roundToPx() }
            androidx.compose.foundation.layout.Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                cases.forEach { c ->
                    expected[c.name] = c.expect(::h)
                    Tile(c.face, {}, Modifier.width(360.dp).testTag(c.name))
                }
            }
        }
        compose.waitForIdle()
        val density = compose.density
        cases.forEach { c ->
            val drawn = compose.onNodeWithTag(c.name).fetchSemanticsNode().size.height + gap
            val want = with(density) { expected.getValue(c.name).roundToPx() }
            if (c.atMost) assertTrue("${look.name} ${c.name}: drawn $drawn > allocated $want", drawn <= want + 1)
            else assertTrue("${look.name} ${c.name}: drawn $drawn, allocated $want", abs(drawn - want) <= 1)
        }
        assertEquals(cases.size, expected.size)
    }
}

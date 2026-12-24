package com.misura.phone.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.unit.dp
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import org.junit.After
import org.junit.Test

/** The habit's done mark per look (owner-approved 18 Dec): drawn, never the stock ✓; TalkBack reads "Done" (design-system §13). */
class DoneMarkTest {
    @get:org.junit.Rule val rule = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val face = HabitFace("Daily meditation", "Audio", "Done at 7:40 · 12 min", true, null, emptyList(), null, null, false)
    @After fun reset() = Looks.use(Look.MISURA)

    private fun show() = rule.setContent { com.misura.phone.cards.MisuraSurface {
        Column(Modifier.width(360.dp)) { HabitTile(face, false, {}, {}, emptyList()); Box { HabitLine(face, {}, {}, emptyList()) } }
    } }
    private val marks get() = rule.onAllNodes(hasTestTag("habit-done"), useUnmergedTree = true)
    private fun pixels(i: Int) = marks[i].captureToImage().asAndroidBitmap().let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) } }
    private fun descriptions(i: Int) = marks[i].fetchSemanticsNode().config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }

    @Test fun misuraDrawsTheOrangeCutTickOnTileAndLine() {
        show()
        rule.onAllNodes(hasText("✓"), useUnmergedTree = true).fetchSemanticsNodes().size shouldBe 0
        marks.fetchSemanticsNodes().size shouldBe 2
        for (i in 0..1) {
            descriptions(i) shouldBe listOf("Done")
            // Misura's accent #F47B30: a clearly orange pixel (red high, blue low).
            check(pixels(i).any { android.graphics.Color.red(it) > 200 && android.graphics.Color.blue(it) < 90 && android.graphics.Color.green(it) in 90..160 }) { "no orange tick in mark $i" }
        }
    }

    @Test fun nothingSaysDoneInDotCapsOnTheLineAndDrawsTheDotTickOnTheTile() {
        Looks.use(Look.NOTHING)
        show()
        rule.onAllNodes(hasText("✓"), useUnmergedTree = true).fetchSemanticsNodes().size shouldBe 0
        marks.fetchSemanticsNodes().size shouldBe 2
        // Tile first (drawn dots, white, no word), then the line's word.
        rule.onAllNodes(hasText("DONE"), useUnmergedTree = true).fetchSemanticsNodes().size shouldBe 0 // cleared: TalkBack reads "Done", not the letters
        check(pixels(0).any { android.graphics.Color.red(it) > 230 && android.graphics.Color.green(it) > 230 && android.graphics.Color.blue(it) > 230 }) { "no white dot tick on the tile" }
        check(pixels(0).none { android.graphics.Color.red(it) > 180 && android.graphics.Color.green(it) < 60 }) { "the tile's tick is not red" }
        check(pixels(1).any { android.graphics.Color.red(it) > 200 && android.graphics.Color.green(it) > 200 }) { "no white DONE on the line" }
        for (i in 0..1) descriptions(i) shouldBe listOf("Done")
    }

    private infix fun <T> T.shouldBe(expected: T) = check(this == expected) { "expected $expected, was $this" }
}

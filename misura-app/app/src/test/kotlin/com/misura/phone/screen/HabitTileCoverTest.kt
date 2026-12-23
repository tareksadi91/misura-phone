package com.misura.phone.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A habit tile's button on its cover is filled white in both looks (owner, 23 Dec: the Misura orange fought the pictures). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class HabitTileCoverTest {
    @get:Rule val compose = createComposeRule()
    private val systemFonts = Looks.fontDir
    @After fun reset() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    /** A plain blue picture as the cover. */
    private val cover = ImageBitmap(64, 32).also { b -> androidx.compose.ui.graphics.Canvas(b).drawRect(0f, 0f, 64f, 32f, androidx.compose.ui.graphics.Paint().apply { color = Color(0xFF1F4E8C) }) }

    private fun buttonFill(look: Look): Color {
        if (look == Look.NOTHING) Looks.fontDir = NextUpTileTest.fonts
        Looks.use(look)
        compose.setContent { Box(Modifier.width(360.dp)) { HabitTile(HabitFace("Training Day", "Workout", "Lower body", false, null, emptyList(), cover, null, false), false, {}, {}, emptyList()) } }
        val b = compose.onNodeWithText(HABIT_OPEN).fetchSemanticsNode().boundsInRoot
        val px = compose.onRoot().captureToImage().toPixelMap()
        // Inside the button, left of its word: the fill.
        return px[(b.left + 6).toInt(), (b.top + b.height / 2).toInt()]
    }

    private fun Color.isWhite() = red > .9f && green > .9f && blue > .9f

    @Test fun misuraLookButtonOnACoverIsWhite() { val c = buttonFill(Look.MISURA); assertTrue("fill was ${Integer.toHexString(c.toArgb())}", c.isWhite()) }
    @Test fun nothingLookButtonOnACoverIsWhite() { val c = buttonFill(Look.NOTHING); assertTrue("fill was ${Integer.toHexString(c.toArgb())}", c.isWhite()) }
}

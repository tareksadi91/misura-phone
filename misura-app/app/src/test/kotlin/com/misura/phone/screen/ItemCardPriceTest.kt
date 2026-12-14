package com.misura.phone.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.misura.core.agent.ItemFact
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.cards.MisuraSurface
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Codex re-check, 14 Dec: a checked price range ("EUR 129,99 bis EUR 249,99") had one line beside PICK and was cut; it wraps instead, in both looks. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class ItemCardPriceTest {
    @get:Rule val compose = createComposeRule()
    private val systemFonts = Looks.fontDir
    @After fun reset() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    @Test fun aLongPriceBesidePickWrapsMisura() = wraps(Look.MISURA)
    @Test fun aLongPriceBesidePickWrapsNothing() = wraps(Look.NOTHING)

    private fun wraps(look: Look) {
        Looks.fontDir = NextUpTileTest.fonts; Looks.use(look)
        val price = "EUR 129,99 bis EUR 249,99"
        val item = ItemFact("w1", "Fixture lamp", price, url = "https://market.example.test/l/1", source = "market.example.test")
        compose.setContent { MisuraSurface { Box(Modifier.width(240.dp)) { ItemCard(item, isPick = true, photo = false) {} } } }
        val out = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(price, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(out)
        val layout = out.single { it.layoutInput.text.text == price }
        assertFalse("price cut: ${layout.lineCount} line(s)", layout.hasVisualOverflow)
    }
}

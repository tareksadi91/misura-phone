package com.misura.phone.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.misura.core.agent.ItemFact
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.cards.MisuraSurface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Owner, 24 Dec: content found in one app (episodes, no prices) shows as plain lines on the screen, cover left, title and detail right,
 * under the app's name (design-system §6 content rows); products with a price keep their cards. Both looks.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class ContentRowsTest {
    @get:Rule val compose = createComposeRule()
    private val systemFonts = Looks.fontDir
    @After fun reset() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    private val episodes = listOf(
        ItemFact("e1", "First episode", detail = "Show one · Yesterday · 54 min", app = "Spotify", pkg = "com.example.music"),
        ItemFact("e2", "Second episode", detail = "Show two · Today · 1 h 8 min", app = "Spotify", pkg = "com.example.music"),
        ItemFact("e3", "Third episode", detail = "Show three · Yesterday · 1 h 43 min", app = "Spotify", pkg = "com.example.music"),
    )

    @Test fun pricelessAppFindsAreRowsMisura() = rows(Look.MISURA, "Spotify")
    @Test fun pricelessAppFindsAreRowsNothing() = rows(Look.NOTHING, "SPOTIFY")

    private fun rows(look: Look, label: String) {
        Looks.fontDir = NextUpTileTest.fonts; Looks.use(look)
        var opened: String? = null
        compose.setContent { MisuraSurface { Box(Modifier.width(360.dp).height(800.dp)) { ItemScreen(episodes, "e1", "Start with the first.", 0, {}, { opened = it.id }) } } }
        compose.onAllNodesWithTag(CONTENT_ROW_TAG).assertCountEquals(3)
        compose.onAllNodesWithTag(ITEM_PHOTO_TAG).assertCountEquals(0)
        compose.onNodeWithText(label).assertExists()
        compose.onNodeWithText("PICK", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Second episode", useUnmergedTree = true).performClick()
        assertEquals("e2", opened)
    }

    @Test fun pricedFindsKeepTheirCards() {
        val lamps = listOf(ItemFact("l1", "Blue lamp", "40 €", app = "Shop", pkg = "com.example.shop"),
            ItemFact("l2", "Red lamp", app = "Shop", pkg = "com.example.shop"))
        compose.setContent { MisuraSurface { Box(Modifier.width(360.dp).height(800.dp)) { ItemScreen(lamps, "l1", null, 0, {}, {}) } } }
        compose.onAllNodesWithTag(CONTENT_ROW_TAG).assertCountEquals(0)
    }

    /** Near-me finds keep their decision screen, and the predicate Home uses to pin "it" says the same (Codex re-check). */
    @Test fun nearMeFindsAreNotRows() {
        assertEquals(false, contentRows(episodes.map { it.copy(near = true) }))
        assertEquals(true, contentRows(episodes))
    }
}

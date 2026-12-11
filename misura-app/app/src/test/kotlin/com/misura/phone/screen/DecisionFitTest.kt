package com.misura.phone.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import com.misura.core.agent.Photo
import com.misura.core.agent.PlaceFact
import com.misura.phone.cards.MisuraSurface
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Codex review (11 Dec): a task opened with its card already docked gave the café screen less room than the cards need
 * from the first frame. That squeezed height was taken for the cards' full height, so the photos never gave way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DecisionFitTest {
    @get:Rule val rule = createComposeRule()
    private val places = listOf("a", "b").map { PlaceFact(it, "Café $it", "Quiet, good coffee", photos = listOf(Photo("p$it"))) }

    private fun photoHeight(screen: Int): Float {
        rule.setContent { MisuraSurface { Box(Modifier.width(411.dp).height(screen.dp)) {
            DecisionScreen(places, "a", null, 0, {}, {}, photos = { _, _ -> null })
        } } }
        rule.waitForIdle()
        return rule.onAllNodesWithTag(MOSAIC_TAG, useUnmergedTree = true).fetchSemanticsNodes().first().let { n ->
            with(rule.density) { n.boundsInRoot.height.toDp().value } }
    }

    @Test fun photosGiveWayWhenTheScreenStartsTooShort() {
        // The full card (≈366 dp at K) does not fit in 300 dp: its photo must shrink so the card's text stays whole.
        val photo = photoHeight(300)
        assert(photo < 150f) { "photo stayed $photo dp in a 300 dp screen" }
    }

    /** Codex re-check: with less room than the card's text alone (keyboard + large text), its title must stay inside the screen. */
    @Test fun aTooShortScreenKeepsTheTitleInside() {
        rule.setContent { MisuraSurface { Box(Modifier.width(411.dp).height(120.dp)) {
            DecisionScreen(places, "a", null, 0, {}, {}, photos = { _, _ -> null })
        } } }
        rule.waitForIdle()
        val top = rule.onAllNodesWithText("Café a", useUnmergedTree = true).fetchSemanticsNodes().first().boundsInRoot.top
        assert(top >= 0f) { "title drawn at $top px, above the screen" }
    }
}

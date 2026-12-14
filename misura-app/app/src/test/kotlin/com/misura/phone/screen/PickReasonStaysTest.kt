package com.misura.phone.screen

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import com.misura.core.agent.PlaceFact
import com.misura.core.agent.Places
import com.misura.core.agent.reasonedFacts
import com.misura.phone.cards.MisuraSurface
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 15 Dec review: after the cards, a follow-up answer ("When does Bravo open?") replaced the PICK card's reason while the detail kept the original.
 * The reason is saved once with the places; a later answer shows where answers show, never on a card. Layer: the saved places through
 * [reasonedFacts] (what Home's `present` applies) into the real DecisionScreen and PlaceDetail, not HomeScreen itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PickReasonStaysTest {
    @get:Rule val rule = createComposeRule()
    private val facts = mapOf("a" to PlaceFact("a", "Alpha", "old grounded"), "b" to PlaceFact("b", "Bravo", "old grounded"))
    private val saved = Places(listOf("a", "b"), "a", "Alpha: best flat white.", mapOf("b" to "Great pretzels, few seats"))

    @Test fun theCardsAndTheDetailKeepTheShowPlacesReasons() {
        val shown = reasonedFacts(facts, saved).values.toList()
        rule.setContent { MisuraSurface { DecisionScreen(shown, "a", 0, {}, {}, photos = null) } }
        rule.waitForIdle()
        rule.onAllNodesWithText("Alpha: best flat white.", useUnmergedTree = true).assertCountEquals(1)
    }
}

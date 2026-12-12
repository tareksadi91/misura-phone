package com.misura.phone.setup

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.misura.core.shortcut.Shortcut
import com.misura.core.shortcut.Target
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.cards.NothingCardsTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Side key group in both looks (§13): the picked shortcut shows by title, the menu offers Off and every kept shortcut, a pick is saved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SideKeyGroupTest {
    @get:Rule val compose = createComposeRule()
    private val systemFonts = Looks.fontDir
    @After fun reset() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    private val kept = listOf(
        Shortcut("a", "Start notes", null, null, Target.App("com.example.notes"), 1L),
        Shortcut("b", "Route home", "route home", null, null, 2L))

    private fun pickOffThenRoute(groupName: String) {
        var chosen by mutableStateOf<String?>("a")
        compose.setContent { SideKeyGroup(kept, chosen) { chosen = it } }
        compose.onNodeWithText(groupName).assertExists()
        compose.onNodeWithText("Talk to Misura").assertExists()
        compose.onNodeWithText("Start notes").assertExists()
        compose.onNodeWithText("Double press").performClick()
        compose.onNodeWithText("Off").performClick()
        compose.runOnIdle { assertEquals(null, chosen) }
        compose.onNodeWithText("Off").assertExists() // the row now says Off
        compose.onNodeWithText("Double press").performClick()
        compose.onNodeWithText("Route home").performClick()
        compose.runOnIdle { assertEquals("b", chosen) }
    }

    @Test fun misurasLook() { Looks.use(Look.MISURA); pickOffThenRoute("Side key") }

    @Test fun nothingsLook() { Looks.fontDir = NothingCardsTest.fonts; Looks.use(Look.NOTHING); pickOffThenRoute("SIDE KEY") }
}

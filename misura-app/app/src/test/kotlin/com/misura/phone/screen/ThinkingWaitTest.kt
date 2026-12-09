package com.misura.phone.screen

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 9 Dec: a model wait past 15 s says so with the seconds, in both looks; a short one stays the working sign alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ThinkingWaitTest {
    @get:Rule val compose = createComposeRule()
    @After fun reset() = Looks.use(Look.MISURA)

    @Test fun misura() = waits(Look.MISURA)
    @Test fun nothing() = waits(Look.NOTHING)

    private fun waits(look: Look) {
        Looks.use(look)
        compose.mainClock.autoAdvance = false
        compose.setContent { Thinking() }
        compose.mainClock.advanceTimeBy(10_000)
        compose.onAllNodesWithText("Waiting for the model", substring = true).assertCountEquals(0)
        compose.mainClock.advanceTimeBy(8_000)
        compose.onNodeWithText("Waiting for the model", substring = true).assertExists()
    }
}

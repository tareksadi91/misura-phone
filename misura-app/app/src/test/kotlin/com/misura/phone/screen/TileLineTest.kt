package com.misura.phone.screen

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.misura.core.widget.Week
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** TalkBack says what a Small widget's tap does, done or not: a habit whose tap plays says "Play" even once ticked (Codex, 27 Dec). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TileLineTest {
    @get:Rule val compose = createComposeRule()

    private fun face(done: Boolean, plays: Boolean) = HabitFace("Daily Meditation", "Waking Up", "Today", done, null, emptyList(), null, null, plays)
    private fun label(done: Boolean, plays: Boolean): String? {
        compose.setContent { HabitLine(face(done, plays), {}, {}, emptyList()) }
        return compose.onNodeWithTag("tile-row").fetchSemanticsNode().config[SemanticsActions.OnClick].label
    }

    @Test fun aDonePlayingHabitStillSaysPlay() = assertEquals("Play", label(done = true, plays = true))
}

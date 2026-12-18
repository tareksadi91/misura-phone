package com.misura.phone.widget

import android.app.Application
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.misura.core.shortcut.Target
import com.misura.core.widget.DoneRule
import com.misura.core.widget.HabitSpec
import com.misura.core.widget.HabitWindow
import com.misura.core.widget.MediaRule
import com.misura.core.widget.Size
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The pick card alone: it opens on the size the model suggested, a swipe moves it, Add hands over the size in front. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp")
class WidgetPickCardTest {
    @get:org.junit.Rule val rule = androidx.compose.ui.test.junit4.createComposeRule()
    private val spec = HabitSpec(title = "Daily practice", target = Target.App("com.example.audio"), window = HabitWindow("04:00", "04:00"), done = DoneRule(media = MediaRule(10)))

    @Test fun opensOnTheSuggestedSizeAndAddsTheOneInFront() {
        var added: Size? = null
        rule.setContent { com.misura.phone.cards.MisuraSurface { com.misura.phone.screen.WidgetPickCard(spec, { null }, { added = it }, {}) } }
        rule.onNodeWithText("Medium · cover, title and Play").assertExists()
        rule.onNode(hasTestTag("widget-pick")).performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Large · plus this week").assertExists()
        rule.onNodeWithText("Add to Home").performClick()
        assertEquals(Size.LARGE, added)
    }
}

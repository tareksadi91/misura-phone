package com.misura.phone.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.misura.core.agent.ItemFact
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.cards.MisuraSurface
import com.misura.phone.cards.ST
import com.misura.phone.cards.T
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 14 Dec (owner, from a mockup on real screenshots): the answer above cards is the caption of the results, so it takes the card body
 * size whatever its length; and the cards keep their height whatever the answer's (phone: a long reply in the Nothing look made the
 * carousel 68 px shorter and cut the detail line).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class ReplyAboveCardsTest {
    @get:Rule val rule = createComposeRule()
    private val systemFonts = Looks.fontDir
    companion object {
        val fonts: File by lazy {
            kotlin.io.path.createTempDirectory("nothing-fonts").toFile().also { d ->
                listOf("NDot55Caps.otf", "Ndot-57.otf", "NType82-Headline.otf", "NType82-Regular.otf").forEach { File(d, it).writeText("x") }
                d.deleteOnExit()
            }
        }
    }
    @Before fun fontsFolder() { Looks.fontDir = fonts }
    @After fun reset() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    private val items = listOf("a", "b").map { ItemFact(it, "Item $it", "€${it.length}9", "A detail line that wraps over two lines of the card, long enough to need both", "/none/$it.jpg", "Shop") }
    private val reply = "Here are the closest matches I found for you, with the pick first because it ships fastest."
    private val longReply = "Here are the closest matches I found. ".repeat(8)

    private fun sizeOf(text: String): Float {
        val node = rule.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().first()
        val layout = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(layout)
        return layout.first().layoutInput.style.fontSize.value
    }

    private fun answerWithCardsUsesBodySize() {
        rule.setContent { MisuraSurface { Box(Modifier.width(411.dp).height(800.dp)) { ItemScreen(items, null, reply, 0, {}, {}) } } }
        rule.waitForIdle()
        assertEquals(T.msg.fontSize.value, sizeOf(reply), 0f)
        // The same sentence with no cards after it keeps today's rule.
    }
    private fun answerWithoutCardsKeepsItsRule() {
        rule.setContent { MisuraSurface { AnswerText(reply) } }
        rule.waitForIdle()
        assertEquals(ST.said.fontSize.value, sizeOf(reply), 0f)
    }

    @Test fun answerAboveCardsUsesBodySize_misura() { Looks.use(Look.MISURA); answerWithCardsUsesBodySize() }
    @Test fun answerAboveCardsUsesBodySize_nothing() { Looks.use(Look.NOTHING); answerWithCardsUsesBodySize() }
    @Test fun answerWithoutCardsKeepsItsRule_misura() { Looks.use(Look.MISURA); answerWithoutCardsKeepsItsRule() }
    @Test fun answerWithoutCardsKeepsItsRule_nothing() { Looks.use(Look.NOTHING); answerWithoutCardsKeepsItsRule() }

    /** One card set under a short reply on a tall screen (its natural size), one under a long reply on a short screen: the photos must match. */
    private fun cardsKeepTheirHeight() {
        rule.setContent { MisuraSurface { Column(Modifier.verticalScroll(rememberScrollState())) {
            Box(Modifier.width(411.dp).height(1400.dp)) { ItemScreen(items, null, "Done.", 0, {}, {}) }
            // 400 dp: a card fits under a short reply but not under a long one.
            Box(Modifier.width(411.dp).height(400.dp)) { ItemScreen(items, null, longReply, 0, {}, {}) }
        } } }
        rule.waitForIdle()
        val carousels = rule.onAllNodesWithTag(CAROUSEL_TAG, useUnmergedTree = true).fetchSemanticsNodes().map { it.size.height }
        assertEquals("card row height with a long reply", carousels[0], carousels[1])
        // The detail line (two lines) is never cut.
        val details = rule.onAllNodesWithText(items[0].detail!!, useUnmergedTree = true).fetchSemanticsNodes().map { it.size.height }
        assertEquals("detail line cut", details[0], details[2])
    }

    @Test fun longReplyDoesNotShrinkTheCard_misura() { Looks.use(Look.MISURA); cardsKeepTheirHeight() }
    @Test fun longReplyDoesNotShrinkTheCard_nothing() { Looks.use(Look.NOTHING); cardsKeepTheirHeight() }
}

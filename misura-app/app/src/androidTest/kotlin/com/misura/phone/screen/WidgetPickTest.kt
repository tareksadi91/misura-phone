package com.misura.phone.screen

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import com.misura.core.agent.Agent
import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.ToolCall
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import com.misura.core.agent.TurnOrigin
import com.misura.core.widget.Size
import com.misura.phone.ASK_FIELD
import com.misura.phone.CardGates
import com.misura.phone.GateOwner
import com.misura.phone.HomeScreen
import com.misura.phone.OpenRequest
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.nextup.NextUpHidden
import com.misura.phone.shortcut.ShortcutStore
import com.misura.phone.store.MisuraDb
import com.misura.phone.store.RoomSessionStore
import com.misura.phone.widget.CoverArt
import com.misura.phone.widget.MakeWidgetTool
import com.misura.phone.widget.MediaTallies
import com.misura.phone.widget.RoomWidgetStore
import com.misura.phone.widget.Widgets
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.cancelAndJoin
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The widget pick card on the real Home (Phase 2, frames 1–3 of the approved mockup): a scripted model calls the registered make_widget,
 * the card shows the three sizes as real tiles, a swipe changes the size, Add keeps it through the app's card routing, and Home shows the
 * tile. Change gives the owner the field; what they type makes the model call again and the card is replaced. The app is Misura itself.
 */
class WidgetPickTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbName = "widget-pick-test.db"
    private lateinit var db: MisuraDb
    private lateinit var sessions: RoomSessionStore
    private lateinit var widgets: Widgets
    private lateinit var agent: Agent
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val replies = ArrayDeque<BrainReply>()
    private val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
    /** Every model call's whole history, as one string each (what the model reads on that call). */
    private val histories = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val brain = object : Brain {
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
            seen += turns.last().content.toString(); histories += turns.joinToString("\n") { it.content.toString() }
            return replies.removeFirstOrNull() ?: text("Done.")
        }
    }
    private fun description(title: String) =
        """{"title":"$title","target":{"type":"app","pkg":"${ctx.packageName}"},"window":{"from":"04:00","until":"04:00"},"done":{"finish":true},"whenDone":"tick","size":"medium"}"""
    private fun call(desc: String) = BrainReply.Calls(buildJsonObject {
        put("role", "model")
        put("parts", buildJsonArray { add(buildJsonObject { putJsonObject("functionCall") { put("name", "make_widget"); putJsonObject("args") { put("description", kotlinx.serialization.json.Json.parseToJsonElement(desc)) } } }) })
    }, listOf(ToolCall(null, "make_widget", buildJsonObject { put("description", kotlinx.serialization.json.Json.parseToJsonElement(desc)) })))
    private fun text(t: String) = BrainReply.Text(buildJsonObject { put("role", "model"); put("parts", buildJsonArray { add(buildJsonObject { put("text", t) }) }) }, t)

    @Before fun open() {
        ctx.deleteDatabase(dbName); db = MisuraDb.open(ctx, dbName); sessions = RoomSessionStore(db)
        ctx.getSharedPreferences("first-use", 0).edit().putBoolean("apps-opened", true).commit()
        val store = RoomWidgetStore(db)
        widgets = Widgets(store, MediaTallies(ctx), CoverArt(ctx))
        val tool = MakeWidgetTool(store, installed = { it == ctx.packageName })
        val none = GateOwner({ _, _ -> }, {})
        val gates = CardGates(none, none, none, none, tool)
        agent = Agent(sessions, brain, listOf(tool), System::currentTimeMillis, scope, onChoose = gates.onChoose, chooseNote = gates.chooseNote)
    }
    @After fun close() {
        Looks.use(Look.MISURA); ctx.getSharedPreferences("first-use", 0).edit().clear().commit()
        runBlocking { scope.coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.cancelAndJoin() } } // the agent's turn ends before its database closes
        db.close()
    }

    private fun show(open: String?) = rule.runOnUiThread { rule.activity.setContent {
        HomeScreen(agent, sessions, null, open?.let { OpenRequest(it, 1) }, shortcutStore = ShortcutStore(ctx), openTarget = { true }, installedApps = { emptySet() },
            openEvent = {}, nextUpHidden = NextUpHidden(ctx), widgets = widgets)
    } }
    private fun count(m: SemanticsMatcher) = rule.onAllNodes(m).fetchSemanticsNodes().size
    private fun waitFor(m: SemanticsMatcher, ms: Long = 10_000) = rule.waitUntil(ms) { count(m) > 0 }
    private fun start(): String { replies += call(description("Daily meditation")); return runBlocking { agent.start("make me a widget for my daily meditation", TurnOrigin.OWNER) } }

    @Test fun swipeToLargeAddAndHomeShowsTheTile() {
        val id = start(); show(id)
        waitFor(hasText("Pick a size"))
        waitFor(hasText("Medium · cover, title and Play"))
        rule.onNode(hasTestTag("widget-pick")).performTouchInput { swipeLeft() }
        waitFor(hasText("Large · plus this week"))
        rule.onNodeWithText("Add to Home").performClick()
        rule.waitUntil(10_000) { runBlocking { widgets.store.all() }.size == 1 }
        runBlocking { widgets.store.all() }.single().spec.size shouldBe Size.LARGE
        // Back to Home (the nav line's ‹ Home): the tile is there by the phase 1 rules.
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        waitFor(hasTestTag("habit-tile"))
        waitFor(hasText("Daily meditation"))
    }

    @Test fun theHeadlineStaysStillWhileSwipingSizes() {
        val id = start(); show(id)
        waitFor(hasText("Pick a size"))
        fun top() = rule.onNodeWithText("Pick a size").getUnclippedBoundsInRoot().top
        fun dots() = rule.onNodeWithTag("pick-size").getUnclippedBoundsInRoot().top
        while (count(hasText("Small · a line, like a shortcut")) == 0) { rule.onNode(hasTestTag("widget-pick")).performTouchInput { swipeRight() }; rule.waitForIdle() }
        val smallTop = top(); val smallName = dots()
        while (count(hasText("Large · plus this week")) == 0) { rule.onNode(hasTestTag("widget-pick")).performTouchInput { swipeLeft() }; rule.waitForIdle() }
        top() shouldBe smallTop
        dots() shouldBe smallName
    }

    @Test fun changeGivesTheFieldAndTheNewCardReplacesTheOld() {
        val id = start(); show(id)
        waitFor(hasText("Pick a size"))
        rule.onNodeWithText("Change").performClick()
        rule.onNode(hasContentDescription(ASK_FIELD)).assertIsFocused()
        // What the owner then types goes to this conversation (Home's field → followUp, covered by HomeFlowTest); here it is sent directly.
        replies += call(description("Morning sit"))
        runBlocking { agent.followUp(id, "call it Morning sit").join() }
        rule.waitUntil(10_000) { runBlocking { (sessions.load(id)!!.say as? com.misura.core.agent.Say.Question)?.widget?.contains("Morning sit") == true } }
        waitFor(hasContentDescription("Morning sit, medium widget")) // the previews redrew
        rule.onNodeWithText("Add to Home").performClick()
        rule.waitUntil(10_000) { runBlocking { widgets.store.all() }.size == 1 }
        runBlocking { widgets.store.all() }.single().spec.title shouldBe "Morning sit"
    }

    @Test fun nothingLookShowsTheSameCard() {
        Looks.use(Look.NOTHING)
        val id = start(); show(id)
        waitFor(hasText("Pick a size"))
        waitFor(hasTestTag("pick-medium"))
        rule.onNodeWithText("Add to Home").assertExists()
    }

    /** Review round (Codex P2): with the keyboard up after Change, Ask stays on screen and the typed words reach this same conversation. */
    @Test fun changeTypedThroughTheFieldReplacesTheCard() {
        val id = start(); show(id)
        waitFor(hasText("Pick a size"))
        val before = rule.onNodeWithText("Add to Home").fetchSemanticsNode().boundsInRoot
        rule.onNodeWithText("Change").performClick()
        replies += call(description("Morning sit"))
        rule.onNode(hasContentDescription(ASK_FIELD)).performTextInput("call it Morning sit")
        // Measured only once the keyboard is really up (its insets visible): the buttons stay whole above the field.
        rule.waitUntil(10_000) { androidx.core.view.ViewCompat.getRootWindowInsets(rule.activity.window.decorView)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true }
        rule.waitForIdle(); Thread.sleep(500); rule.waitForIdle()
        val add = rule.onNodeWithText("Add to Home").fetchSemanticsNode().boundsInRoot
        val change = rule.onNodeWithText("Change").fetchSemanticsNode().boundsInRoot
        val field = rule.onNode(hasContentDescription(ASK_FIELD)).fetchSemanticsNode().boundsInRoot
        check(kotlin.math.abs(add.height - before.height) < 1.5f && kotlin.math.abs(change.height - before.height) < 1.5f) { "buttons cut: $before → $add, $change" }
        check(add.bottom <= field.top) { "Add $add overlaps the field $field" }
        rule.onNodeWithText("Ask").assertIsDisplayed().performClick()
        rule.waitUntil(10_000) { runBlocking { (sessions.load(id)!!.say as? com.misura.core.agent.Say.Question)?.widget?.contains("Morning sit") == true } }
        runBlocking { sessions.recent(5) }.size shouldBe 1 // the same conversation, no new one
        waitFor(hasContentDescription("Morning sit, medium widget"))
    }

    /** Phone round (task 71): after Change, what the owner types reaches the model as a change to this card, not as a new request. */
    @Test fun wordsAfterChangeReachTheModelAsAChangeToTheCard() {
        val id = start(); show(id)
        waitFor(hasText("Pick a size"))
        rule.onNodeWithText("Change").performClick()
        replies += call(description("Daily meditation"))
        rule.onNode(hasContentDescription(ASK_FIELD)).performTextInput("show my week")
        rule.onNodeWithText("Ask").performClick()
        rule.waitUntil(10_000) { seen.any { "show my week" in it } }
        val turn = seen.first { "show my week" in it }
        check("widget card" in turn) { "the change went to the model as a plain request: $turn" }
        waitFor(hasText("Pick a size"))
    }


    /** Round 3 (Codex P2): a Change lives as long as its card: after Add, the next unrelated words carry no change note. */
    @Test fun aChangeEndsWithItsCard() {
        val id = start(); show(id)
        waitFor(hasText("Pick a size"))
        rule.onNodeWithText("Change").performClick()
        rule.onNodeWithText("Add to Home").performClick()
        rule.waitUntil(10_000) { runBlocking { widgets.store.all() }.size == 1 }
        rule.waitUntil(10_000) { count(hasText("Pick a size")) == 0 }
        rule.onNode(hasContentDescription(ASK_FIELD)).performTextInput("what time is it")
        rule.onNodeWithText("Ask").performClick()
        rule.waitUntil(10_000) { seen.any { "what time is it" in it } }
        check("widget card" !in seen.first { "what time is it" in it }) { "an old Change tagged a new request" }
    }

    /** Round 3 (Codex P2): a change note belongs to its own turn; later requests in the conversation don't resend it to the model. */
    @Test fun aChangeNoteIsNotResentOnLaterTurns() {
        val id = start(); show(id)
        waitFor(hasText("Pick a size"))
        rule.onNodeWithText("Change").performClick()
        replies += call(description("Morning sit"))
        rule.onNode(hasContentDescription(ASK_FIELD)).performTextInput("call it Morning sit")
        rule.onNodeWithText("Ask").performClick()
        waitFor(hasContentDescription("Morning sit, medium widget"))
        rule.onNode(hasContentDescription(ASK_FIELD)).performTextInput("thanks")
        rule.onNodeWithText("Ask").performClick()
        rule.waitUntil(10_000) { seen.any { "thanks" in it } }
        val later = histories.last { "thanks" in it }
        check("widget card" !in later) { "the old change note went to the model again" }
    }
}

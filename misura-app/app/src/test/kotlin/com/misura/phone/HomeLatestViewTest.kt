package com.misura.phone

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.*
import com.misura.phone.screen.CAROUSEL_TAG
import com.misura.phone.store.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import io.kotest.matchers.shouldBe
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/**
 * 14 Dec (owner, option B): the latest view wins. After the cards, a typed follow-up ("when does it open?") is answered on its own screen;
 * the cards are one tap back ("‹ 2 places") and the pick card still says what show_places said. Before, the answer was saved and never drawn
 * (or, one step earlier, it overwrote the pick card's reason). Real Home, real Agent and stores, scripted model.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeLatestViewTest {
    // Outer rule: scope and database close only after Home's composition is gone, so no read of Home's lands on a closed database.
    @get:Rule(order = 0) val closeLast = object : org.junit.rules.ExternalResource() { override fun after() { closers.forEach { it() } } }
    @get:Rule(order = 1) val rule = createComposeRule()
    private val closers = mutableListOf<() -> Unit>()
    private fun waitFor(text: String) = rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun carousel() = rule.onAllNodesWithTag(CAROUSEL_TAG).fetchSemanticsNodes().isNotEmpty()

    /** What the model was sent as the owner's words, one entry per follow-up (the "Looking at" note rides in the same text). */
    private val said = mutableListOf<String>()
    private var gate: CompletableDeferred<Unit>? = null
    private val LOOKUP = "11111111-2222-3333-4444-555555555555"
    private class Env(val agent: Agent, val id: String)

    private fun env(): Env {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(app, MisuraDb::class.java).build()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val sessions = RoomSessionStore(db, cipher = StorageCipher({ key }, {}))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val found = buildJsonObject { putJsonArray("places") {
            addJsonObject { put("placeId", "cafe"); put("label", "Test Café") }
            addJsonObject { put("placeId", "bar"); put("label", "Other Café") }
        } }
        val findPlaces = object : Tool {
            override val spec = ToolSpec(FIND_PLACES, "find places", buildJsonObject { put("type", "object") })
            override suspend fun run(args: JsonObject) = found
            override fun label(args: JsonObject) = "Searching cafés"
            override fun summary(result: JsonObject) = "2 places"
        }
        fun calls(vararg c: Pair<String, JsonObject>) = BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") {
            c.forEach { (n, a) -> addJsonObject { putJsonObject("functionCall") { put("name", n); put("args", a) } } } } }, c.map { ToolCall(null, it.first, it.second) })
        var step = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply = when {
                "gated question" in turns.last().content.toString() -> { gate!!.await(); BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "Gated answer.") } } }, "Gated answer.") }
                "source question" in turns.last().content.toString() -> calls("look_up" to buildJsonObject { put("question", "when") })
                "lookup_id" in turns.last().content.toString() -> calls("answer" to buildJsonObject { put("lookup_id", LOOKUP) })
                "when does it open" in turns.last().content.toString() || "sunday" in turns.last().content.toString() || "again" in turns.last().content.toString() ->
                    turns.last().content.toString().also { said += it }.let { t -> (if ("sunday" in t) "Closed on Sunday." else "Opens at 8.").let { a -> BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", a) } } }, a) } }
                step++ == 0 -> calls(FIND_PLACES to buildJsonObject { put("query", "cafés") })
                else -> calls("show_places" to buildJsonObject { putJsonArray("placeIds") { add("cafe"); add("bar") }; put("pick", "cafe"); put("line", "Test Café has the best flat white.")
                    putJsonArray("reasons") { addJsonObject { put("placeId", "bar"); put("reason", "Big tables, but loud") } } })
            }
        }
        val lookUp = object : Tool {
            override val spec = ToolSpec("look_up", "look up", buildJsonObject { put("type", "object") })
            override suspend fun run(args: JsonObject) = buildJsonObject { put("status", "complete"); put("lookup_id", LOOKUP); put("provider", "Exa"); put("answer", "Opens at 8, says the source.")
                putJsonArray("citations") { addJsonObject { put("title", "Source"); put("url", "https://example.org/hours"); put("start", 0); put("end", 5) } } }
            override fun label(args: JsonObject) = "Looking up"
            override fun summary(result: JsonObject) = "Looked up"
        }
        val agent = Agent(sessions, brain, listOf(findPlaces, lookUp), System::currentTimeMillis, scope)
        val id = runBlocking {
            val id = agent.start("a café near me", TurnOrigin.OWNER)
            withTimeout(10_000) { while (sessions.load(id)?.status != SessionStatus.IDLE) delay(10) }
            id
        }
        rule.setContent { HomeScreen(agent, sessions, null, OpenRequest(id, 1)) }
        closers += { scope.cancel(); db.close() }
        return Env(agent, id)
    }

    @Test fun aLaterAnswerIsInFrontAndTheCardsAreOneTapBackWithThePicksReason() {
        val (agent, id) = env().let { it.agent to it.id }
        waitFor("Test Café has the best flat white.")
        waitFor("Big tables, but loud")
        assert(carousel())

        runBlocking { agent.followUp(id, "when does it open").join() }
        waitFor("Opens at 8.") // the answer is what renders
        assert(!carousel()) { "the latest view is the answer, not the cards" }
        rule.onNodeWithText("‹ 2 places").performClick() // one tap back
        waitFor("Test Café has the best flat white.")
        assert(carousel())
        rule.onAllNodesWithText("Opens at 8.").assertCountEquals(0) // the answer never sits on a card
    }

    private fun ask(text: String) {
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performClick()
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextInput(text)
        rule.onNodeWithText("Ask").performClick()
    }

    // 14 Dec review: with the answer screen in front, "it" still meant the card that is now hidden.
    @Test fun theLookedAtPlaceIsSentOnlyWhileItsCardIsInFront() {
        val e = env()
        waitFor("Test Café has the best flat white.")
        ask("when does it open")
        waitFor("Opens at 8.")
        rule.waitUntil(5_000) { said.size == 1 }
        said[0].contains("(Looking at:") shouldBe true // the cards were in front
        rule.waitUntil(5_000) { !carousel() }
        ask("is it open sunday")
        rule.waitUntil(5_000) { said.size == 2 }
        waitFor("Closed on Sunday.")
        said[1].contains("(Looking at:") shouldBe false // the answer screen is in front: no hidden card is "it"
        rule.onNodeWithText("‹ 2 places").performClick()
        waitFor("Test Café has the best flat white.")
        ask("and again")
        rule.waitUntil(5_000) { said.size == 3 }
        said[2].contains("(Looking at:") shouldBe true // back on the cards
    }

    // 14 Dec review: back to the cards, ask about one: the running turn shows its working card; the previous answer must not jump in front.
    @Test fun aNewQuestionFromTheCardsKeepsTheWorkingCardUntilItsAnswerIsReady() {
        val e = env()
        waitFor("Test Café has the best flat white.")
        ask("when does it open")
        waitFor("Opens at 8.")
        rule.onNodeWithText("‹ 2 places").performClick()
        waitFor("Test Café has the best flat white.")
        gate = CompletableDeferred()
        ask("gated question")
        waitFor("Working on") // the docked card of what is being asked about
        rule.onAllNodesWithText("‹ 2 places").assertCountEquals(0) // still the root: the old answer did not push itself over the working screen
        gate!!.complete(Unit)
        waitFor("Gated answer.") // settled: the newer turn's answer is its own screen
        rule.onNodeWithText("‹ 2 places").performClick()
        waitFor("Test Café has the best flat white.")
        assert(carousel())
    }

    // 14 Dec review: a sourced answer is a later view like any other: cards one tap back, and the hidden cards are never "it".
    @Test fun aSourcedAnswerIsAScreenOverTheCardsAndNothingHiddenIsLookedAt() {
        val e = env()
        waitFor("Test Café has the best flat white.")
        ask("source question")
        rule.waitUntil(10_000) { rule.onAllNodesWithText("says the source", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assert(!carousel())
        ask("is it open sunday")
        rule.waitUntil(5_000) { said.size == 1 }
        waitFor("Closed on Sunday.")
        said[0].contains("(Looking at:") shouldBe false
        rule.onNodeWithText("‹ 2 places").performClick()
        waitFor("Test Café has the best flat white.")
        assert(carousel())
        ask("and again")
        rule.waitUntil(5_000) { said.size == 2 }
        said[1].contains("(Looking at:") shouldBe true
    }
}

package com.misura.phone

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.*
import com.misura.phone.screen.CAROUSEL_TAG
import com.misura.phone.store.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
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
    @get:Rule val rule = createComposeRule()
    private fun waitFor(text: String) = rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun carousel() = rule.onAllNodesWithTag(CAROUSEL_TAG).fetchSemanticsNodes().isNotEmpty()

    @Test fun aLaterAnswerIsInFrontAndTheCardsAreOneTapBackWithThePicksReason() {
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
                "when does it open" in turns.last().content.toString() -> BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "Opens at 8.") } } }, "Opens at 8.")
                step++ == 0 -> calls(FIND_PLACES to buildJsonObject { put("query", "cafés") })
                else -> calls("show_places" to buildJsonObject { putJsonArray("placeIds") { add("cafe"); add("bar") }; put("pick", "cafe"); put("line", "Test Café has the best flat white.")
                    putJsonArray("reasons") { addJsonObject { put("placeId", "bar"); put("reason", "Big tables, but loud") } } })
            }
        }
        val agent = Agent(sessions, brain, listOf(findPlaces), System::currentTimeMillis, scope)
        val id = runBlocking {
            val id = agent.start("a café near me", TurnOrigin.OWNER)
            withTimeout(10_000) { while (sessions.load(id)?.status != SessionStatus.IDLE) delay(10) }
            id
        }
        rule.setContent { HomeScreen(agent, sessions, null, OpenRequest(id, 1)) }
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
        scope.cancel(); db.close()
    }
}

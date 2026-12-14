package com.misura.phone

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.*
import com.misura.core.exec.Controller
import com.misura.core.exec.Hand
import com.misura.core.exec.HandResult
import com.misura.core.task.Payload
import com.misura.core.task.TaskState
import com.misura.phone.hands.ChatDrafter
import com.misura.phone.notify.Chat
import com.misura.phone.screen.CAROUSEL_TAG
import com.misura.phone.store.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/**
 * Phone, 11 Dec (M0 51): "look for cafés and message Instinct hi". The cafés and the message came in one reply, but the
 * message card took the whole screen while it waited, and the cafés never came back after the send. Now the cafés stay
 * in front, the card docks under them, and after the send a sent line sits above the cafés.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomePlacesAndCardTest {
    @get:Rule val rule = createComposeRule()
    private fun waitFor(text: String) = rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun carousel() = rule.onAllNodesWithTag(CAROUSEL_TAG).fetchSemanticsNodes().isNotEmpty()

    private val systemFonts = com.misura.phone.cards.Looks.fontDir
    @org.junit.After fun reset() { com.misura.phone.cards.Looks.fontDir = systemFonts; com.misura.phone.cards.Looks.use(com.misura.phone.cards.Look.MISURA) }

    @Test fun cafesStayInFrontWhileTheMessageWaitsAndAfterItsSend() = route()
    @Test fun sameInTheNothingLook() {
        // Same stand-in font files as NothingCardsTest: the look's own fonts live on Nothing phones only.
        com.misura.phone.cards.Looks.fontDir = kotlin.io.path.createTempDirectory("nothing-fonts").toFile().also { d ->
            listOf("NDot55Caps.otf", "Ndot-57.otf", "NType82-Headline.otf", "NType82-Regular.otf").forEach { java.io.File(d, it).writeText("x") }; d.deleteOnExit() }
        com.misura.phone.cards.Looks.use(com.misura.phone.cards.Look.NOTHING); route()
    }

    private fun route() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(app, MisuraDb::class.java).build()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = StorageCipher({ key }, {})
        val tasks = RoomTaskStore(db, cipher); val sessions = RoomSessionStore(db, cipher = cipher)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val commits = java.util.concurrent.CopyOnWriteArrayList<String>()
        val hand = object : Hand {
            override val id = "fixture"; override val channel = "reply"; override val lock: String? = null
            override suspend fun prepare(p: Payload) = HandResult.Prepared(p)
            override suspend fun commit(attemptId: String, p: Payload): HandResult { commits += p["content"]!!; return HandResult.Ok("fixture sent") }
            override suspend fun check(attemptId: String, p: Payload, dispatchedAt: Long) = HandResult.Ok("fixture confirmed")
            override suspend fun cancel(attemptId: String) = HandResult.Unavailable("fixture")
        }
        val controller = Controller(tasks, listOf(hand), System::currentTimeMillis, scope)
        val drafter = ChatDrafter({ listOf(Chat("fixture-chat", "Recipient", "example.chat", 100)) }, { "Test chat" }, tasks,
            controller, System::currentTimeMillis, { listOf("example.chat") })
        // No coordinates: no MapView under Robolectric; the rule is the same with or without a map.
        val found = buildJsonObject { putJsonArray("places") {
            addJsonObject { put("placeId", "cafe"); put("label", "Test Café"); put("why", "Quiet, good coffee") }
            addJsonObject { put("placeId", "bar"); put("label", "Other Café"); put("why", "Big tables") }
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
                SENT_GO in turns.last().content.toString() -> calls("answer" to buildJsonObject { put("quiet", true) })
                "is it open" in turns.last().content.toString() -> BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "Open till 18:00.") } } }, "Open till 18:00.")
                step++ == 0 -> calls(FIND_PLACES to buildJsonObject { put("query", "cafés") })
                else -> calls("show_places" to buildJsonObject { putJsonArray("placeIds") { add("cafe"); add("bar") }; put("line", "Test Café is closest") },
                    DRAFT_MESSAGE to buildJsonObject { put("to", "Recipient"); put("text", "hi") })
            }
        }
        val agent = Agent(sessions, brain, listOf(findPlaces), System::currentTimeMillis, scope, drafter = drafter)
        controller.onSent = { t -> scope.launch { agent.taskSent(t.id) { tasks.load(it)?.state == TaskState.DONE } } }
        try {
            val id = runBlocking {
                val id = agent.start("look for cafés and message Recipient hi", TurnOrigin.OWNER)
                withTimeout(10_000) { while (sessions.load(id)?.status != SessionStatus.IDLE) delay(10) }
                id
            }
            rule.setContent { HomeScreen(agent, sessions, null, null, sends = Sends(tasks, controller, scope)) }
            waitFor("Message to Recipient")
            rule.onNodeWithText("Message to Recipient").performClick()
            // Waiting: the cafés in front, the message docked under them.
            waitFor("“hi”")
            waitFor("Send")
            assert(carousel()) { "the cafés stay in front while the message waits" }
            waitFor("Test Café is closest")
            // Codex review: a question about a café while the message waits keeps the card; its answer shows in the café's detail.
            rule.onNodeWithText("Test Café").performClick()
            runBlocking { agent.followUp(id, "is it open") .join() }
            waitFor("Open till 18:00.")
            waitFor("Send")
            rule.onNodeWithText("‹ 2 places").performClick()
            rule.onNodeWithText("Send").performClick()
            // Sent: the card leaves, the cafés stay, a sent line above them.
            waitFor("✓ Sent to Recipient.")
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Send").fetchSemanticsNodes().isEmpty() }
            assert(carousel()) { "the cafés stay in front after the send" }
            assertEquals(listOf("hi"), commits.toList())
            runBlocking { assertEquals(Places(listOf("cafe", "bar"), "cafe", "Test Café is closest"), sessions.load(id)!!.places?.copy(turn = null)) }
        } finally { scope.cancel(); db.close() }
    }
}

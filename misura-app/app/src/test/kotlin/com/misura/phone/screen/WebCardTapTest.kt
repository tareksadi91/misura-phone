package com.misura.phone.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.misura.core.agent.*
import com.misura.phone.cards.MisuraSurface
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Codex re-check 14 Dec: a web card whose page no app would open did nothing at all. Now the card says so and stays the tap target;
 * the next tap tries the same page again; the task is never rerun (no model call) and its approvals are left alone.
 * Route: a tool result's items -> itemFacts -> ItemScreen (wired as HomeScreen wires it) -> Agent.openItem -> the opener.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WebCardTapTest {
    @get:Rule val rule = createComposeRule()

    private class Store : SessionStore {
        val sessions = java.util.concurrent.ConcurrentHashMap<String, Session>(); val history = java.util.concurrent.ConcurrentHashMap<String, MutableList<Turn>>()
        override suspend fun load(id: String) = sessions[id]
        override suspend fun save(s: Session) { sessions[s.id] = s }
        override suspend fun turns(id: String) = history[id].orEmpty().toList()
        override suspend fun append(id: String, t: Turn) { history.getOrPut(id) { CopyOnWriteArrayList() }.add(t) }
        override suspend fun delete(id: String) { sessions.remove(id); history.remove(id) }
        override suspend fun recent(limit: Int) = sessions.values.take(limit)
    }

    @Test fun aWebCardThatCannotOpenSaysSoAndTheNextTapTriesThePageAgain() {
        val found = buildJsonObject { putJsonArray("items") { addJsonObject {
            put("id", "w1"); put("title", "Fixture lamp"); put("price", "60 € VB"); put("url", "https://market.example.test/l/1"); put("source", "market.example.test") } } }
        val tool = object : Tool {
            override val spec = ToolSpec("read_listings", "x", buildJsonObject { put("type", "object") })
            override suspend fun run(args: JsonObject) = found
            override fun label(args: JsonObject) = "Reading"
            override fun summary(result: JsonObject): String? = null
        }
        var calls = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                calls++
                val args = buildJsonObject { put("url", "https://market.example.test/s/k0") }
                return if (calls == 1) BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") { add(com.misura.phone.brain.callPart(null, "read_listings", args)) } }, listOf(ToolCall(null, "read_listings", args)))
                else BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "done") } } }, "done")
            }
        }
        val opened = CopyOnWriteArrayList<String>()
        val store = Store()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val agent = Agent(store, brain, listOf(tool), System::currentTimeMillis, scope,
            openUrl = { url -> opened += url; if (opened.size == 1) throw SecurityException("every app that opens this link is blocked for Misura") })
        val id = runBlocking { agent.start("find me a used floor lamp", TurnOrigin.OWNER) }
        runBlocking { withTimeout(10_000) { while (store.load(id)?.status == SessionStatus.THINKING) delay(10) } }
        val items = runBlocking { itemFacts(store.turns(id)).values.toList() }
        val modelCalls = calls

        rule.setContent { MisuraSurface { Box(Modifier.fillMaxSize()) {
            val cantOpen by agent.cantOpen.collectAsState()
            ItemScreen(items, null, null, 0, {}, { item -> agent.openItem(id, item); Unit }, cantOpen = cantOpen)
        } } }
        val says = "Can't open it: every app that opens this link is blocked for Misura. Tap to try again."
        rule.onNodeWithText("Fixture lamp").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText(says).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Fixture lamp").performClick()   // still the tap target
        rule.waitUntil(5_000) { opened.size == 2 && rule.onAllNodesWithText(says).fetchSemanticsNodes().isEmpty() }
        assertEquals(listOf("https://market.example.test/l/1", "https://market.example.test/l/1"), opened.toList())
        assertEquals(modelCalls, calls)   // the task was never rerun
        scope.cancel()
    }

    // Codex P3 (rebuild review): one near-me find in the set sends every card through the near layout, which dropped the web card's open error.
    @Test fun aWebCardsOpenErrorShowsInTheNearLayoutToo() {
        val near = ItemFact("a1", "Fixture café", app = "Fixture maps", pkg = "com.example.maps", near = true)
        val web = ItemFact("w1", "Fixture lamp", "60 € VB", url = "https://market.example.test/l/1", source = "market.example.test")
        rule.setContent { MisuraSurface { Box(Modifier.fillMaxSize()) {
            ItemScreen(listOf(web, near), null, null, 0, {}, {}, onDirections = {}, cantOpen = mapOf("w1" to "no app opened it"))
        } } }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Can't open it: no app opened it. Tap to try again.").fetchSemanticsNodes().isNotEmpty() }
    }
}

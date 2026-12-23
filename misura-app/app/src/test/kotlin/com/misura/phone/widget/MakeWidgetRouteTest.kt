package com.misura.phone.widget

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.Agent
import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.Say
import com.misura.core.agent.ToolCall
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import com.misura.core.agent.TurnOrigin
import com.misura.core.widget.Size
import com.misura.core.widget.parseHabit
import com.misura.phone.CardGates
import com.misura.phone.GateOwner
import com.misura.phone.store.MisuraDb
import com.misura.phone.store.RoomSessionStore
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.crypto.KeyGenerator

/**
 * Phase 2 through the route production takes: the Agent → the registered make_widget tool (scripted model) → the pick card in the
 * session → a tap through the app's card routing ([CardGates], as MisuraGraph wires it) → the encrypted widget store → how Home reads it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MakeWidgetRouteTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.systemDefault()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ key }, { })
    private val app = "com.example.audio"
    private lateinit var db: MisuraDb
    private lateinit var store: RoomWidgetStore
    private lateinit var tool: MakeWidgetTool
    private lateinit var sessions: RoomSessionStore
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val replies = ArrayDeque<BrainReply>()
    private val seen = mutableListOf<List<Turn>>()
    private val brain = object : Brain {
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply { synchronized(seen) { seen += turns }; return replies.removeFirst() }
    }

    private fun description(title: String = "Daily meditation", pkg: String = app, until: String = "04:00", done: String = """{"finish":true}""",
                            target: String = """{"type":"app","pkg":"$pkg"}""") =
        """{"title":"$title","target":$target,"window":{"from":"04:00","until":"$until"},"done":$done,"whenDone":"tick","size":"medium"}"""
    private fun call(desc: String) = BrainReply.Calls(buildJsonObject {
        put("role", "model")
        put("parts", buildJsonArray { add(buildJsonObject { putJsonObject("functionCall") { put("name", "make_widget"); putJsonObject("args") { put("description", desc) } } }) })
    }, listOf(ToolCall(null, "make_widget", buildJsonObject { put("description", desc) })))
    private fun text(t: String) = BrainReply.Text(buildJsonObject { put("role", "model"); put("parts", buildJsonArray { add(buildJsonObject { put("text", t) }) }) }, t)

    private lateinit var agent: Agent
    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, MisuraDb::class.java).allowMainThreadQueries().build()
        store = RoomWidgetStore(db, cipher)
        tool = MakeWidgetTool(store, installed = { it == app || it == ACTION_APP })
        sessions = RoomSessionStore(db, cipher = cipher)
        val none = GateOwner({ _, _ -> }, {})
        val gates = CardGates(none, none, none, none, tool)
        agent = Agent(sessions, brain, listOf(tool), System::currentTimeMillis, scope, onChoose = gates.onChoose, chooseNote = gates.chooseNote, onStopped = gates.onStopped)
    }
    @After fun tearDown() { db.close() }

    private fun settle(id: String) = runBlocking {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) { val s = sessions.load(id); if (s != null && s.status.name == "IDLE") break; Thread.sleep(20) }
    }
    private fun card(id: String) = runBlocking { sessions.load(id)!!.say as Say.Question }

    /** Log review 20 Dec: stopping one conversation (here: deleting it) voided every other conversation's waiting card. B's own card must die, A's must live. */
    @Test fun stoppingOneConversationKeepsTheOthersPickCard() {
        replies += call(description()); replies += call(description(title = "Evening stretch")); replies += text("Added.")
        val a = runBlocking { agent.start("make me a widget for my daily meditation", TurnOrigin.OWNER) }; settle(a)
        val b = runBlocking { agent.start("make me a widget for my evening stretch", TurnOrigin.OWNER) }; settle(b)
        val bGate = card(b).gate!!
        runBlocking { agent.delete(b).await() }
        tool.answered(bGate, Size.SMALL.ordinal, card(a).widget) // B's card is void: its id adds nothing
        assertTrue(runBlocking { store.all() }.isEmpty())
        assertTrue(runBlocking { agent.choose(a, Size.MEDIUM.ordinal, sessions.load(a)!!.revision).await() }); settle(a)
        val kept = runBlocking { store.all() }.single()
        assertEquals(Size.MEDIUM, kept.spec.size)
        assertEquals("Daily meditation", kept.spec.title)
    }

    @Test fun addFromThePickCardKeepsTheHabitAndHomeShowsIt() {
        replies += call(description()); replies += text("Added.")
        val id = runBlocking { agent.start("make me a widget for my daily meditation", TurnOrigin.OWNER) }; settle(id)
        val q = card(id)
        assertEquals("Pick a size", q.title)
        assertEquals(PICK_CHOICES, q.choices)
        assertEquals("Daily meditation", parseHabit(q.widget!!).title)
        assertTrue(runBlocking { agent.choose(id, Size.LARGE.ordinal, sessions.load(id)!!.revision).await() }); settle(id)
        val kept = runBlocking { store.all() }.single()
        assertEquals(Size.LARGE, kept.spec.size)
        assertEquals(app, (kept.spec.target as com.misura.core.shortcut.Target.App).pkg)
        // The model hears what the tap did.
        assertTrue(seen.last().last().content.toString().contains("Added to Home: Daily meditation, large"))
        // Home's read: it shows now (all-day window), by the phase 1 rules.
        val now = ZonedDateTime.now(zone).toInstant().toEpochMilli()
        val home = runBlocking { Widgets(store, MediaTallies(ctx, cipher), CoverArt(ctx, cipher)).current(now, zone) }.single()
        assertTrue(home.today.shows)
    }

    @Test fun aRefusedDescriptionShowsNothingAndTheModelHearsWhy() {
        replies += call(description(pkg = "not.installed")); replies += text("That app isn't on your phone.")
        val id = runBlocking { agent.start("make me a widget for my daily meditation", TurnOrigin.OWNER) }; settle(id)
        assertFalse(runBlocking { sessions.load(id)!!.say } is Say.Question)
        assertTrue(seen.last().toString().contains("not.installed is not installed"))
        assertEquals(emptyList<Any>(), runBlocking { store.all() })
    }

    @Test fun aChangeReplacesTheCardAndTheOldTapAddsNothing() {
        replies += call(description()); replies += call(description(title = "Morning sit", until = "12:00")); replies += text("Added.")
        val id = runBlocking { agent.start("make me a widget for my daily meditation", TurnOrigin.OWNER) }; settle(id)
        val first = card(id); val firstRevision = runBlocking { sessions.load(id)!!.revision }
        runBlocking { agent.followUp(id, "call it Morning sit, 20 minutes").join() }; settle(id)
        val second = card(id)
        assertNotEquals(first.gate, second.gate)
        assertEquals("Morning sit", parseHabit(second.widget!!).title)
        // A tap on the card as it was before the change: the session refuses the stale revision, and the gate the replaced card.
        assertFalse(runBlocking { agent.choose(id, Size.MEDIUM.ordinal, firstRevision).await() })
        tool.answered(first.gate!!, Size.MEDIUM.ordinal, first.widget)
        assertEquals(emptyList<Any>(), runBlocking { store.all() })
        assertTrue(runBlocking { agent.choose(id, Size.SMALL.ordinal, sessions.load(id)!!.revision).await() }); settle(id)
        runBlocking { store.all() }.single().let { assertEquals("Morning sit", it.spec.title); assertEquals(Size.SMALL, it.spec.size) }
    }

    @Test fun aTapCarryingAnotherDescriptionAddsNothing() {
        replies += call(description()); replies += text("Not added.")
        val id = runBlocking { agent.start("make me a widget for my daily meditation", TurnOrigin.OWNER) }; settle(id)
        val q = card(id)
        tool.answered(q.gate!!, Size.MEDIUM.ordinal, description(until = "11:00"))
        assertEquals(emptyList<Any>(), runBlocking { store.all() })
    }

    // Review round (Codex P2): the model passes the description as the JSON object the tool asks for, tap habits as "tap": true.
    @Test fun theObjectFormTheToolAsksForMakesTheCard() {
        val obj = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"title":"Stretch","target":{"type":"app","pkg":"$app"},"window":{"from":"18:00","until":"04:00"},"done":{"tap":true},"whenDone":"hide","size":"small"}""")
        replies += BrainReply.Calls(buildJsonObject {
            put("role", "model")
            put("parts", buildJsonArray { add(buildJsonObject { putJsonObject("functionCall") { put("name", "make_widget"); putJsonObject("args") { put("description", obj) } } }) })
        }, listOf(ToolCall(null, "make_widget", buildJsonObject { put("description", obj) })))
        replies += text("Added.")
        val id = runBlocking { agent.start("a widget to tick off stretching in the evening", TurnOrigin.OWNER) }; settle(id)
        val q = card(id)
        assertTrue(parseHabit(q.widget!!).done.tap)
        assertTrue(runBlocking { agent.choose(id, Size.SMALL.ordinal, sessions.load(id)!!.revision).await() }); settle(id)
        assertEquals("Stretch", runBlocking { store.all() }.single().spec.title)
    }

    // Finish rule review: the tool takes no minutes rule (not even an empty one); only stored old rows are read as finish.
    @Test fun aMinutesDescriptionFromTheModelIsRefused() {
        replies += call(description(done = """{"media":{}}""")); replies += text("Let me ask again.")
        val id = runBlocking { agent.start("make me a widget for my daily meditation", TurnOrigin.OWNER) }; settle(id)
        assertFalse(runBlocking { sessions.load(id)!!.say } is Say.Question)
        assertTrue(seen.last().toString().contains("minutes are no longer a rule"))
    }

    /** Owner, 23 Dec: Play on a meditation widget only opened the app. A reviewed app action (as Home shortcuts have) is kept as its fixed link. */
    @Test fun aReviewedActionIsKeptAsItsFixedLink() {
        replies += call(description(target = """{"type":"action","pkg":"$ACTION_APP","id":"daily_meditation"}""")); replies += text("Added.")
        val id = runBlocking { agent.start("make me a widget that plays my daily meditation", TurnOrigin.OWNER) }; settle(id)
        val q = card(id)
        assertEquals(com.misura.core.shortcut.Target.Link(com.misura.core.shortcut.LinkTemplate.WAKING_UP_DAILY, ""), parseHabit(q.widget!!).target)
        assertTrue(runBlocking { agent.choose(id, Size.MEDIUM.ordinal, sessions.load(id)!!.revision).await() }); settle(id)
        assertEquals(com.misura.core.shortcut.Target.Link(com.misura.core.shortcut.LinkTemplate.WAKING_UP_DAILY, ""), runBlocking { store.all() }.single().spec.target)
        // The model is told how to ask for one.
        assertTrue(tool.spec.description.contains("\"type\":\"action\""))
    }

    /** Astra, 23 Dec: the model picks a reviewed action by id; it never writes a link (or a template) itself. */
    @Test fun aLinkOrAnUnknownActionFromTheModelIsRefused() {
        replies += call(description(target = """{"type":"link","template":"WAKING_UP_DAILY","param":""}"""))
        replies += call(description(target = """{"type":"action","pkg":"$app","id":"daily_meditation"}"""))
        replies += call(description(target = """{"type":"shortcut","pkg":"$app","id":"some_shortcut"}"""))
        replies += text("Let me ask again.")
        val id = runBlocking { agent.start("make me a widget that plays my daily meditation", TurnOrigin.OWNER) }; settle(id)
        assertFalse(runBlocking { sessions.load(id)!!.say } is Say.Question)
        val heard = seen.last().toString()
        assertTrue(heard, heard.contains("pick a reviewed action"))
        assertTrue(heard, heard.contains("no reviewed action"))
        assertEquals(2, Regex("never a link").findAll(heard).count()) // the shortcut too
        assertEquals(emptyList<Any>(), runBlocking { store.all() })
    }

    /** Codex P2: an app the owner blocked in App control gets no widget, as every other tool refuses it. */
    @Test fun aBlockedAppGetsNoWidget() {
        tool = MakeWidgetTool(store, installed = { it == ACTION_APP }, refusal = { "Misura doesn't work with that app" })
        val none = GateOwner({ _, _ -> }, {})
        agent = Agent(sessions, brain, listOf(tool), System::currentTimeMillis, scope, onChoose = CardGates(none, none, none, none, tool).onChoose)
        replies += call(description(target = """{"type":"action","pkg":"$ACTION_APP","id":"daily_meditation"}""")); replies += text("Can't.")
        val id = runBlocking { agent.start("make me a widget that plays my daily meditation", TurnOrigin.OWNER) }; settle(id)
        assertFalse(runBlocking { sessions.load(id)!!.say } is Say.Question)
        assertTrue(seen.last().toString().contains("Misura doesn't work with that app"))
    }

    private companion object { const val ACTION_APP = "org.wakingup.android" }
}

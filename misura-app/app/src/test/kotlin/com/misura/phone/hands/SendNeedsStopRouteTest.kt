package com.misura.phone.hands

import android.app.Application
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.ToolCall
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import com.misura.phone.hidden.DisplaySession
import com.misura.phone.hidden.HiddenInput
import com.misura.phone.hidden.HiddenSize
import com.misura.phone.hidden.MisuraAccessibility
import com.misura.phone.hidden.ShizukuHiddenScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Walk 15 Dec: a message send through an app (draft_message's "can't be reached by a quick reply" path, goal `send exactly "…" to …`)
 * typed the words and called done: the run "succeeded" with nothing sent and no card. A send run now ends only at the commit gate's
 * stop (the prepared message card) or as a failure; other runs keep their done. Route: the real [UseApp.run] (prompt, tool list,
 * round loop, tap check, commit gate, prepared message) over a fake chat screen read through [MisuraAccessibility]; only the shell
 * display and the gestures are stand-ins.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SendNeedsStopRouteTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()
    private val display = 7
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logs = mutableListOf<String>()
    private val sessions = mutableListOf<String?>()

    // The chat screen: the open chat's name in the top bar, the message field, the Send button.
    private val field: AccessibilityNodeInfo = node(Rect(40, 2200, 900, 2300), editable = true)
    private val root = node(Rect(0, 0, 1080, 2400)).also { r ->
        shadowOf(r).addChild(node(Rect(100, 60, 500, 140), text = "FriendB"))
        shadowOf(r).addChild(field)
        shadowOf(r).addChild(node(Rect(920, 2200, 1060, 2300), desc = "Send", clickable = true))
    }

    private fun node(b: Rect, text: String? = null, desc: String? = null, editable: Boolean = false, clickable: Boolean = false): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().apply {
        val me = this
        setBoundsInScreen(b); this.text = text; contentDescription = desc; isEditable = editable; isClickable = clickable; isVisibleToUser = true
        if (editable) shadowOf(this).setOnPerformActionListener { action, args ->
            if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) me.text = args?.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
            true
        }
    }

    /** The hidden display without Shizuku: open, launch and close only. */
    private inner class Screen : ShizukuHiddenScreen(ctx) {
        override suspend fun open(widthPx: Int, heightPx: Int, dpi: Int) = DisplaySession("s", display, 0)
        override suspend fun launch(s: DisplaySession, pkg: String, activity: String?, deepLink: String?) = true
        override suspend fun close(s: DisplaySession) = Unit
    }

    /** The hand's model: plays [replies] in order and keeps which tools each round offered. */
    private class Script(vararg replies: ToolCall) : Brain {
        val queue = ArrayDeque(replies.toList()); val offered = mutableListOf<List<String>>(); val prompts = mutableListOf<String>()
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
            offered += tools.map { it.name }; prompts += turns.last().content.toString()
            return BrainReply.Calls(buildJsonObject {}, listOf(queue.removeFirstOrNull() ?: ToolCall(null, "wait", buildJsonObject {})))
        }
    }
    private fun call(name: String, vararg a: Pair<String, Any>) = ToolCall(null, name, buildJsonObject {
        a.forEach { (k, v) -> when (v) { is Int -> put(k, v); is Boolean -> put(k, v); else -> put(k, v.toString()) } }
    })
    // Element numbers as flatten numbers this screen: 0 = the root (no words, not clickable: left out), so 0 title, 1 field, 2 Send.
    private val title = 0; private val fieldAt = 1; private val send = 2

    private fun hand(brain: Brain, prepared: Boolean = true) = UseApp(Screen(), brain, maxActions = 6, ceiling = 6, budgetMs = 60_000, log = { synchronized(logs) { logs += it; sessions += UseApp.HAND_SESSION.get() } }, scope = scope).also { h ->
        if (prepared) h.prepareSend = { "task-1" }
    }
    private fun goal(g: String) = buildJsonObject { put("app", "com.chat"); put("goal", g) }

    @Before fun setUp() {
        HiddenSize.pin(1080, 2400, 480)
        val svc = Robolectric.buildService(MisuraAccessibility::class.java).get()
        val win = AccessibilityWindowInfo.obtain().also { w -> shadowOf(w).setType(AccessibilityWindowInfo.TYPE_APPLICATION); shadowOf(w).setRoot(root); shadowOf(w).setDisplayId(display) }
        shadowOf(svc).setWindowsOnDisplay(display, listOf(win))
        MisuraAccessibility.instance = svc
        HiddenInput.send = { _, _, cb -> cb.onCompleted(null); true }
    }
    @After fun tearDown() { MisuraAccessibility.instance = null; scope.cancel() }

    /** The walk's run 4: typed, then done without a Send attempt. That is a failure now, and done was never offered. */
    @Test fun aSendThatCallsDoneAfterTypingFails() = runBlocking {
        val brain = Script(call("type", "i" to fieldAt, "text" to "running late"), call("done", "result" to "Typed the message"))
        val h = hand(brain)
        val r = h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertNull("a done on a send is no success: $r", r["result"])
        assertNotNull(r["error"]); assertNull(r["prepared"])
        assertTrue(r["error"].toString(), r["error"].toString().contains("couldn't get to Send"))
        assertTrue("done is not offered on a send: ${brain.offered}", brain.offered.none { "done" in it })
        assertTrue(logs.toString(), logs.any { "end reason=done-refused goal=send" in it })
        assertFalse("never the typed words in a log", logs.any { "running late" in it || "FriendB" in it })
    }

    /** A send that reaches the gate: the message card (prepared task), the run's one success. */
    @Test fun aSendThatReachesTheGateIsTheMessageCard() = runBlocking {
        val brain = Script(call("type", "i" to fieldAt, "text" to "running late"), call("tap", "i" to send, "to" to title))
        val h = hand(brain)
        val r = h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertNotNull("the prepared card: $r", r["prepared"])
        assertTrue(logs.toString(), logs.any { "end reason=gate-stop goal=send" in it })
    }

    /** The gate's refusal without to = the chat's name is logged by tag, and the run goes on to the card. */
    @Test fun aGateRefusalIsLoggedByTag() = runBlocking {
        val brain = Script(call("type", "i" to fieldAt, "text" to "running late"), call("tap", "i" to send), call("tap", "i" to send, "to" to title))
        val h = hand(brain)
        val r = h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertNotNull(r["prepared"])
        assertTrue(logs.toString(), logs.any { "gate-refused:no-to" in it })
    }

    /** Log review (20 Dec): every step line of a run is filed under its session, the wait for the hidden screen is its own line, and a failed run
     *  says why in a code word the trace keeps. */
    @Test fun aRunsStepLinesCarryItsSessionItsWaitAndWhyItFailed() = runBlocking {
        val h = hand(Script())
        val r = kotlinx.coroutines.withContext(com.misura.core.agent.RunningFor("s-1")) { h.run(goal("send exactly \"running late\" to FriendB")) }
        h.releaseParked()
        assertEquals("budget", (r[com.misura.core.agent.ERROR_CODE] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue(logs.toString(), logs.any { Regex("use_app \\S+: start waited=\\d+ms").matches(it) })
        val mine = logs.indices.filter { logs[it].startsWith("use_app ") }
        assertTrue(mine.isNotEmpty()); assertTrue(sessions.toString(), mine.all { sessions[it] == "s-1" })
        assertNull(UseApp.HAND_SESSION.get())
    }

    /** Codex: the app slot of a step line is whatever the model put in `app`; the trace keeps it only when it is a package name. */
    @Test fun theTraceKeepsOnlyPackageNamesInStepLines() {
        assertEquals("use_app com.spotify.music #3: tap screen=4ms", UseApp.traceLine("use_app com.spotify.music #3: tap screen=4ms"))
        assertEquals("use_app app: not a package", UseApp.traceLine("use_app my secret notes: start waited=0ms"))
        assertEquals("use_app app: not a package", UseApp.traceLine("use_app Secret App #2: tap screen=1ms"))
        assertEquals("use_app app: not a package", UseApp.traceLine("use_app my: secret: start waited=0ms"))
        assertEquals("use_app near total=5ms", UseApp.traceLine("use_app near total=5ms"))
    }

    /** A send that runs out of steps is a failure, as before; the reason says budget. */
    @Test fun aSendOutOfStepsFails() = runBlocking {
        val h = hand(Script())
        val r = h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertNotNull(r["error"])
        assertTrue(logs.toString(), logs.any { "end reason=budget goal=send" in it })
    }

    /** Any other goal keeps its done. */
    @Test fun anOtherGoalStillEndsWithDone() = runBlocking {
        val brain = Script(call("done", "result" to "Read it"))
        val h = hand(brain)
        val r = h.run(goal("Read the chat title"))
        h.releaseParked()
        assertEquals("Read it", (r["result"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue(brain.offered.first().contains("done"))
        assertTrue(logs.toString(), logs.any { "end reason=done goal=other" in it })
    }

    /** The hand's fail is logged with no words. */
    @Test fun aFailIsLogged() = runBlocking {
        val h = hand(Script(call("fail", "reason" to "no chat named FriendB")))
        val r: JsonObject = h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertNotNull(r["error"])
        assertTrue(logs.toString(), logs.any { "end reason=fail goal=send" in it })
        assertFalse(logs.any { "FriendB" in it })
    }

    /** The old question card (no prepared task): after the user's yes, the next run taps Send and its done is the outcome again. */
    /** Astra, 21 Dec: a delete word took precedence and the first delete of a request goes without a card, so "Remove and pay" paid unasked.
     *  A label that deletes and also commits asks, like any commit. */
    @Test fun aDeleteThatAlsoPaysAsks() = runBlocking {
        shadowOf(root).addChild(node(Rect(100, 400, 600, 500), text = "Remove and pay", clickable = true))
        var taps = 0
        HiddenInput.send = { _, _, cb -> taps++; cb.onCompleted(null); true }
        val asked = hand(Script(call("tap", "i" to 3)), prepared = false).run(goal("remove the old card"))
        assertNotNull("asks: $asked", asked["askUser"])
        assertEquals(0, taps)
    }
    /** Codex, 21 Dec: an approved "Remove and pay" is a delete in the run's history, so a run resumed after it asks before a plain second delete. */
    @Test fun anApprovedMixedDeleteStillCountsAsTheRequestsDelete() = runBlocking {
        shadowOf(root).addChild(node(Rect(100, 400, 600, 500), text = "Remove and pay", clickable = true))
        shadowOf(root).addChild(node(Rect(100, 600, 600, 700), text = "Delete", clickable = true))
        var taps = 0
        HiddenInput.send = { _, _, cb -> taps++; cb.onCompleted(null); true }
        // Remove and pay (asks, yes, tapped), then Send (asks, yes: a new run resumes), then a plain Delete.
        val h = hand(Script(call("tap", "i" to 3), call("tap", "i" to 3), call("tap", "i" to send), call("tap", "i" to send), call("tap", "i" to 4)), prepared = false)
        val g = goal("remove the old card")
        fun idOf(r: JsonObject) = ((r["askUser"] as JsonObject)["id"] as kotlinx.serialization.json.JsonPrimitive).content
        h.answered(idOf(h.run(g)), true)
        h.answered(idOf(h.run(g)), true)
        val r = h.run(g)
        assertEquals("the two approved taps only: $r", 2, taps)
        assertNotNull("the plain delete after it asks: $r", r["askUser"])
        h.releaseParked()
    }
    /** Phone, 21 Dec: opening a Keep note titled "Buy oat milk" stopped at the gate, and the card's button read "Text note. Buy oat m".
     *  A long label is the tapped thing's own words: the button is a plain "Go ahead"; the line above it still says what is tapped. */
    @Test fun theCardsButtonNamesTheActionNotTheTappedWords() = runBlocking {
        shadowOf(root).addChild(node(Rect(100, 400, 1000, 600), desc = "Text note. Buy oat milk. ", clickable = true))
        val brain = Script(call("tap", "i" to 3))
        val asked = hand(brain, prepared = false).run(goal("open the oat milk note"))
        val card = asked["askUser"] as JsonObject
        assertEquals("Go ahead", ((card["choices"] as kotlinx.serialization.json.JsonArray)[0] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue(card.toString(), (card["line"] as kotlinx.serialization.json.JsonPrimitive).content.contains("Buy oat milk"))
    }
    @Test fun aSendAfterTheUsersYesMayEndWithDone() = runBlocking {
        val brain = Script(call("type", "i" to fieldAt, "text" to "running late"), call("tap", "i" to send, "to" to title),
            call("tap", "i" to send, "to" to title), call("done", "result" to "Sent"))
        val h = hand(brain, prepared = false)
        val g = goal("send exactly \"running late\" to FriendB")
        val asked = h.run(g)
        val id = ((asked["askUser"] as JsonObject)["id"] as kotlinx.serialization.json.JsonPrimitive).content
        h.answered(id, true)
        val r = h.run(g)
        h.releaseParked()
        assertEquals("Sent", (r["result"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue("done comes back once the yes went out: ${brain.offered}", brain.offered.last().contains("done"))
    }
}

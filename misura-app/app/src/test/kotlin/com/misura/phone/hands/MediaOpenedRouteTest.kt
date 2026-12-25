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
 * Walk 15 Dec: pocket mode (live voice) ended twice, 0.3-0.5 s after a use_app tap in a chat app on the hidden screen: the hand, sending a
 * message, tapped a video attachment, the app's file viewer took audio focus, and the conversation ended (permanent focus loss, kept by
 * design). The same run opened it three times. Now a tap after which the phone has more media players "opened media": a send run presses
 * back and never makes that tap again; any other run is told so and decides (a goal to play something still plays). Route: the real
 * [UseApp.run] over a fake chat screen with an attachment; the media count, the shell display and the gestures are stand-ins.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MediaOpenedRouteTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()
    private val display = 7
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logs = mutableListOf<String>()

    // The chat screen: the chat's name, a video attachment in the history, the message field, Send.
    private val field: AccessibilityNodeInfo = node(Rect(40, 2200, 900, 2300), editable = true)
    private val root = node(Rect(0, 0, 1080, 2400)).also { r ->
        shadowOf(r).addChild(node(Rect(100, 60, 500, 140), text = "FriendB"))
        shadowOf(r).addChild(node(Rect(100, 900, 800, 1400), desc = "Video clip", clickable = true))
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

    // Media players on the phone: the first tap (on the attachment) opens one; back closes it.
    @Volatile private var players = 0
    @Volatile private var taps = 0
    @Volatile private var backs = 0

    /** The hidden display without Shizuku: open, launch, close and back. */
    private inner class Screen : ShizukuHiddenScreen(ctx) {
        override suspend fun open(widthPx: Int, heightPx: Int, dpi: Int) = DisplaySession("s", display, 0)
        override suspend fun launch(s: DisplaySession, pkg: String, activity: String?, deepLink: String?) = true
        override suspend fun close(s: DisplaySession) = Unit
        override suspend fun key(s: DisplaySession, code: Int): Boolean { if (code == 4) { backs++; players = 0 }; return true }
    }

    /** The hand's model: plays [replies] in order and keeps each round's prompt. */
    private class Script(vararg replies: ToolCall) : Brain {
        val queue = ArrayDeque(replies.toList()); val prompts = mutableListOf<String>()
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
            prompts += turns.last().content.toString()
            return BrainReply.Calls(buildJsonObject {}, listOf(queue.removeFirstOrNull() ?: ToolCall(null, "wait", buildJsonObject {})))
        }
    }
    private fun call(name: String, vararg a: Pair<String, Any>) = ToolCall(null, name, buildJsonObject {
        a.forEach { (k, v) -> when (v) { is Int -> put(k, v); is Boolean -> put(k, v); else -> put(k, v.toString()) } }
    })
    // Element numbers as flatten numbers this screen: 0 title, 1 attachment, 2 field, 3 Send.
    private val title = 0; private val clip = 1; private val fieldAt = 2; private val send = 3

    // The tapped app's own player: a tap can start it without a new player (a music app swaps its queue; owner, phone 24 Dec).
    @Volatile private var appPlaying: String? = null
    @Volatile private var pauses = 0
    @Volatile private var canPause = true
    @Volatile private var seesSession = true
    private fun hand(brain: Brain, media: () -> Int = { players }) = UseApp(Screen(), brain, maxActions = 8, ceiling = 8, budgetMs = 60_000, log = { synchronized(logs) { logs += it } }, scope = scope,
        mediaPlayers = media, appPlaying = { appPlaying }, appSession = { seesSession }, pauseApp = { check(canPause); pauses++; appPlaying = null }).also { it.prepareSend = { "task-1" } }
    private fun goal(g: String) = buildJsonObject { put("app", "com.chat"); put("goal", g) }

    @Before fun setUp() {
        HiddenSize.pin(1080, 2400, 480)
        val svc = Robolectric.buildService(MisuraAccessibility::class.java).get()
        val win = AccessibilityWindowInfo.obtain().also { w -> shadowOf(w).setType(AccessibilityWindowInfo.TYPE_APPLICATION); shadowOf(w).setRoot(root); shadowOf(w).setDisplayId(display) }
        shadowOf(svc).setWindowsOnDisplay(display, listOf(win))
        MisuraAccessibility.instance = svc
        HiddenInput.send = { _, _, cb -> if (++taps == 1) players = 1; cb.onCompleted(null); true }
    }
    @After fun tearDown() { MisuraAccessibility.instance = null; scope.cancel() }

    /** The walk: a send taps the attachment, then taps it again. The code backs out once, refuses the repeat, and the run still reaches the card. */
    @Test fun aSendThatOpensMediaBacksOutAndNeverOpensItAgain() = runBlocking {
        val brain = Script(call("tap", "i" to clip), call("tap", "i" to clip), call("type", "i" to fieldAt, "text" to "running late"), call("tap", "i" to send, "to" to title))
        val h = hand(brain)
        val r = h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertEquals("one back, pressed by the code", 1, backs)
        assertEquals("the second tap on the attachment is not made (Send stops at the gate, untapped): ${brain.prompts}", 1, taps)
        assertTrue(logs.toString(), logs.any { "media-opened back=1" in it })
        assertTrue(brain.prompts[1], brain.prompts[1].contains("opened media"))
        assertTrue(brain.prompts[2], brain.prompts[2].contains("not made: this tap opened media"))
        assertNotNull("still the message card: $r", r["prepared"])
        assertFalse("never words in a log", logs.any { "running late" in it || "FriendB" in it || "Video clip" in it })
    }

    /** A goal that asks to play something: the code presses nothing, the model is told, and done stays the outcome. */
    @Test fun anOtherGoalIsToldAndKeepsPlaying() = runBlocking {
        val brain = Script(call("tap", "i" to clip), call("done", "result" to "Playing"))
        val h = hand(brain)
        val r = h.run(goal("Play the video FriendB sent"))
        h.releaseParked()
        assertEquals(0, backs)
        assertEquals("Playing", (r["result"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue(brain.prompts[1], brain.prompts[1].contains("started media playing"))
        assertTrue(logs.toString(), logs.any { "media-opened back=0" in it })
    }

    /** A tap that opens no media changes nothing: no back, no line, no log. */
    @Test fun aTapWithoutMediaIsUntouched() = runBlocking {
        players = 0
        HiddenInput.send = { _, _, cb -> taps++; cb.onCompleted(null); true }
        val brain = Script(call("type", "i" to fieldAt, "text" to "running late"), call("tap", "i" to send, "to" to title))
        val h = hand(brain)
        val r = h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertNotNull(r["prepared"]); assertEquals(0, backs)
        assertFalse(logs.toString(), logs.any { "media-opened" in it })
    }

    /** Codex on 71c6899: media that starts later, not from the tap (the user's music resumes as the live voice ends), is no reason to back
     *  out of the draft. The sample before a tap is compared once, on the next round, then dropped. */
    @Test fun mediaThatStartsLaterIsNotTheTaps() = runBlocking {
        HiddenInput.send = { _, _, cb -> taps++; cb.onCompleted(null); true }
        var reads = 0
        val brain = Script(call("tap", "i" to fieldAt), call("type", "i" to fieldAt, "text" to "running late"), call("wait"), call("tap", "i" to send, "to" to title))
        val h = hand(brain) { if (++reads >= 3) 1 else 0 } // before the tap 0, next round 0, any later look 1
        val r = h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertEquals("no back out of the draft", 0, backs)
        assertFalse(logs.toString(), logs.any { "media-opened" in it || "media-tap refused" in it })
        assertNotNull("still the message card: $r", r["prepared"])
    }

    /**
     * Owner, phone 24 Dec: "find me a podcast episode" played one. A run that only finds things (a count) never leaves playing what its
     * tap started: the code pauses that app's player, the model is told to record from the list, and the tap is not made again. The app's
     * player started without a new player on the phone (a queue swap), so the app's own state is read too (Astra).
     */
    @Test fun aFindingRunPausesWhatItsTapStarted() = runBlocking {
        HiddenInput.send = { _, _, cb -> taps++; appPlaying = "An episode"; cb.onCompleted(null); true }
        val brain = Script(call("tap", "i" to clip), call("tap", "i" to clip), call("done", "result" to "Found one"))
        val h = hand(brain)
        h.run(buildJsonObject { put("app", "com.chat"); put("goal", "find an episode"); put("count", 1) })
        h.releaseParked()
        assertEquals("paused once by the code", 1, pauses)
        assertNull("nothing left playing", appPlaying)
        assertEquals("the repeat is not made: ${brain.prompts}", 1, taps)
        assertTrue(brain.prompts[1], brain.prompts[1].contains("paused it"))
        assertTrue(logs.toString(), logs.any { "media-opened paused=1" in it })
        assertEquals("no back pressed", 0, backs)
    }

    /** Codex: the app was already playing the user's own episode and the tap swapped it; that is the tap's too, and it is paused. */
    @Test fun aFindingRunPausesASwapToo() = runBlocking {
        appPlaying = "The user's own episode"
        HiddenInput.send = { _, _, cb -> taps++; appPlaying = "Another episode"; cb.onCompleted(null); true }
        val brain = Script(call("tap", "i" to clip), call("done", "result" to "Found one"))
        val h = hand(brain)
        h.run(buildJsonObject { put("app", "com.chat"); put("goal", "find an episode"); put("count", 1) })
        h.releaseParked()
        assertEquals(1, pauses)
    }

    /** Codex: no access to the app's player (no notification access) but a new player on the phone: back, as a send does; never "paused". */
    @Test fun aFindingRunWithoutPlayerAccessPressesBack() = runBlocking {
        canPause = false
        HiddenInput.send = { _, _, cb -> if (++taps == 1) { players = 1; appPlaying = "An episode" }; cb.onCompleted(null); true }
        val brain = Script(call("tap", "i" to clip), call("done", "result" to "Found one"))
        val h = hand(brain)
        h.run(buildJsonObject { put("app", "com.chat"); put("goal", "find an episode"); put("count", 1) })
        h.releaseParked()
        assertEquals(0, pauses); assertEquals(1, backs)
        assertTrue(brain.prompts[1], brain.prompts[1].contains("pressed back") && !brain.prompts[1].contains("paused it"))
    }

    /**
     * Owner, phone 25 Dec: a tab tap made the app start a muted preview (a new player, this app's own player unchanged). A finding run goes
     * by the app's own player: no back, no refusal, and the same tap can be made again.
     */
    @Test fun aNewPlayerAloneIsNotMediaInAFindingRun() = runBlocking {
        val brain = Script(call("tap", "i" to clip), call("tap", "i" to clip), call("done", "result" to "Found one"))
        val h = hand(brain)
        h.run(buildJsonObject { put("app", "com.chat"); put("goal", "find an episode"); put("count", 1) })
        h.releaseParked()
        assertEquals("both taps made: ${brain.prompts}", 2, taps)
        assertEquals(0, backs); assertEquals(0, pauses)
        assertFalse(logs.toString(), logs.any { "media-opened" in it })
    }

    /** Codex: without access to the app's media session (notification access off for it), a finding run still counts players and backs out. */
    @Test fun aFindingRunWithoutSessionAccessStillCountsPlayers() = runBlocking {
        seesSession = false
        val brain = Script(call("tap", "i" to clip), call("tap", "i" to clip), call("done", "result" to "Found one"))
        val h = hand(brain)
        h.run(buildJsonObject { put("app", "com.chat"); put("goal", "find an episode"); put("count", 1) })
        h.releaseParked()
        assertEquals(1, backs)
        assertEquals("the repeat is not made", 1, taps)
    }

    /** A send still counts any new player: a video can take audio focus and end the live voice (walk 15 Dec; Codex). */
    @Test fun aSendStillBacksOutOfANewPlayer() = runBlocking {
        val brain = Script(call("tap", "i" to clip), call("tap", "i" to clip), call("type", "i" to fieldAt, "text" to "running late"), call("tap", "i" to send, "to" to title))
        val h = hand(brain)
        h.run(goal("send exactly \"running late\" to FriendB"))
        h.releaseParked()
        assertEquals(1, backs)
        assertTrue(logs.toString(), logs.any { "media-opened back=1" in it })
    }
}

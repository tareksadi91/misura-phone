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
import com.misura.core.agent.RunningFor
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Phone 25 Dec: after a find, "play the second one" searched the app anew (24 s): the main model passed no item, and a parked list was
 * reused only by show runs. Now a found thing named by its id (goal "play" or "open") goes on where it was found, and the hand gets fixed
 * words for the action: the main model's goal never reaches its instructions (Astra). Route: the real [UseApp.run] twice, find then play.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlayFoundItemRouteTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()
    private val display = 7
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var opened = 0

    private fun node(b: Rect, text: String) = AccessibilityNodeInfo.obtain().apply { setBoundsInScreen(b); this.text = text; isClickable = true; isVisibleToUser = true }
    private val root = AccessibilityNodeInfo.obtain().apply { setBoundsInScreen(Rect(0, 0, 1080, 2400)); isVisibleToUser = true }.also { r ->
        shadowOf(r).addChild(node(Rect(40, 400, 1040, 480), "First episode"))
        shadowOf(r).addChild(node(Rect(40, 800, 1040, 880), "Second episode"))
    }

    private inner class Screen : ShizukuHiddenScreen(ctx) {
        override suspend fun open(widthPx: Int, heightPx: Int, dpi: Int): DisplaySession { opened++; return DisplaySession("s", display, 0) }
        override suspend fun launch(s: DisplaySession, pkg: String, activity: String?, deepLink: String?) = true
        override suspend fun close(s: DisplaySession) = Unit
        override suspend fun key(s: DisplaySession, code: Int) = true
    }
    private class Script(vararg replies: ToolCall) : Brain {
        val queue = ArrayDeque(replies.toList()); val prompts = mutableListOf<String>()
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
            prompts += turns.last().content.toString()
            return BrainReply.Calls(buildJsonObject {}, listOf(queue.removeFirstOrNull() ?: ToolCall(null, "done", buildJsonObject { put("result", "done") })))
        }
    }
    private fun item(i: Int, title: String) = ToolCall(null, "item", buildJsonObject { put("i", i); put("title", title) })
    private fun tap(i: Int) = ToolCall(null, "tap", buildJsonObject { put("i", i) })

    @Before fun setUp() {
        HiddenSize.pin(1080, 2400, 480)
        val svc = Robolectric.buildService(MisuraAccessibility::class.java).get()
        val win = AccessibilityWindowInfo.obtain().also { w -> shadowOf(w).setType(AccessibilityWindowInfo.TYPE_APPLICATION); shadowOf(w).setRoot(root); shadowOf(w).setDisplayId(display) }
        shadowOf(svc).setWindowsOnDisplay(display, listOf(win))
        MisuraAccessibility.instance = svc
        HiddenInput.send = { _, _, cb -> cb.onCompleted(null); true }
    }
    @After fun tearDown() { MisuraAccessibility.instance = null; scope.cancel() }

    @Test fun playingAFoundThingGoesOnWhereItWasFound() = runBlocking {
        val dir = java.io.File(ctx.cacheDir, "items-${System.nanoTime()}").apply { mkdirs() }
        val brain = Script(item(0, "First episode"), item(1, "Second episode"), tap(1))
        val h = UseApp(Screen(), brain, maxActions = 6, ceiling = 6, budgetMs = 60_000, log = {}, scope = scope, filesDir = dir)
        val found = kotlinx.coroutines.withContext(RunningFor("conv-1")) {
            h.run(buildJsonObject { put("app", "com.podcasts"); put("goal", "find two episodes"); put("count", 2) })
        }
        val second = (found["items"] as JsonArray)[1].jsonObject["id"]!!.jsonPrimitive.content
        val asked = brain.prompts.size
        kotlinx.coroutines.withContext(RunningFor("conv-1")) {
            h.run(buildJsonObject { put("app", "com.podcasts"); put("goal", "play"); put("item", second) })
        }
        h.releaseParked()
        assertEquals("the list screen is reused, not opened again", 1, opened)
        val play = brain.prompts[asked]
        assertTrue(play, play.contains("start playback"))
        assertTrue(play, play.contains("current list first"))
        assertFalse("the goal never carries the title", play.substringAfter("Goal: ").substringBefore("Thing").contains("Second episode"))
    }
}

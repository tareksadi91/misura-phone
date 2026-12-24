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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Phone 24 Dec ("suggest a few podcast episodes I might like"): the hand recorded the same episode twice, the second time with a reworded
 * detail, so the owner would have seen one episode on two of three cards. The same tile is the same thing whatever the model calls its
 * detail. Route: the real [UseApp.run] over a fake episode list; the shell display and the gestures are stand-ins.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DuplicateItemRouteTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()
    private val display = 7
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logs = mutableListOf<String>()

    private fun node(b: Rect, text: String? = null): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().apply {
        setBoundsInScreen(b); this.text = text; isVisibleToUser = true
    }
    // Two episodes, each a title over its date and length.
    private val root = node(Rect(0, 0, 1080, 2400)).also { r ->
        shadowOf(r).addChild(node(Rect(40, 400, 1040, 480), text = "Why AI is creating a boom of new artists"))
        shadowOf(r).addChild(node(Rect(40, 490, 1040, 540), text = "Dec 23 · 42 min"))
        shadowOf(r).addChild(node(Rect(40, 800, 1040, 880), text = "The Life of Jesus"))
        shadowOf(r).addChild(node(Rect(40, 890, 1040, 940), text = "Dec 22 · 30 min"))
    }

    private inner class Screen : ShizukuHiddenScreen(ctx) {
        override suspend fun open(widthPx: Int, heightPx: Int, dpi: Int) = DisplaySession("s", display, 0)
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
    private fun item(i: Int, title: String, detail: String) = ToolCall(null, "item", buildJsonObject { put("i", i); put("title", title); put("detail", detail) })

    @Before fun setUp() {
        HiddenSize.pin(1080, 2400, 480)
        val svc = Robolectric.buildService(MisuraAccessibility::class.java).get()
        val win = AccessibilityWindowInfo.obtain().also { w -> shadowOf(w).setType(AccessibilityWindowInfo.TYPE_APPLICATION); shadowOf(w).setRoot(root); shadowOf(w).setDisplayId(display) }
        shadowOf(svc).setWindowsOnDisplay(display, listOf(win))
        MisuraAccessibility.instance = svc
        HiddenInput.send = { _, _, cb -> cb.onCompleted(null); true }
    }
    @After fun tearDown() { MisuraAccessibility.instance = null; scope.cancel() }

    @Test fun theSameTileWithARewordedDetailIsRecordedOnce() = runBlocking {
        val brain = Script(
            item(0, "Why AI is creating a boom of new artists", "Dec 23, 42 min"),
            item(0, "Why AI is creating a boom of new artists", "Inside the next creator economy, 42 minutes"),
            item(2, "The Life of Jesus", "Dec 22, 30 min"),
        )
        val h = UseApp(Screen(), brain, maxActions = 8, ceiling = 8, budgetMs = 60_000, log = { synchronized(logs) { logs += it } }, scope = scope)
        val r = h.run(buildJsonObject { put("app", "com.podcasts"); put("goal", "find three episodes"); put("count", 3) })
        h.releaseParked()
        val titles = (r["items"] as JsonArray).map { it.toString() }
        assertEquals("one card per episode: $titles", 2, titles.size)
        assertTrue(brain.prompts.toString(), brain.prompts.any { "already recorded" in it })
    }
}

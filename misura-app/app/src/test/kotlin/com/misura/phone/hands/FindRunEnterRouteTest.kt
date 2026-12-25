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
import kotlinx.serialization.json.buildJsonArray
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
 * Phone 25 Dec ("find me a podcast episode about animation"): the app's search field has no search words, so Enter after typing went to
 * the send gate and was refused twice with lines about steps and a chat's name; the model went round in circles. In a finding run, Enter in
 * a field the code can't call a search box is never pressed (it could be a chat composer that sends on Enter: Astra), and the model hears
 * one line that points at a suggestion or the app's Search button, in both paths. Route: the real [UseApp.run] over a fake screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FindRunEnterRouteTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Application>()
    private val display = 7
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var enters = 0

    // A field with typed words and focus, whose hint says nothing about searching, and a result row under it.
    private val root = AccessibilityNodeInfo.obtain().apply { setBoundsInScreen(Rect(0, 0, 1080, 2400)); isVisibleToUser = true }.also { r ->
        shadowOf(r).addChild(AccessibilityNodeInfo.obtain().apply {
            setBoundsInScreen(Rect(40, 200, 1040, 300)); text = "animation"; hintText = "What do you want to listen to?"
            isEditable = true; isFocused = true; isVisibleToUser = true
        })
        shadowOf(r).addChild(AccessibilityNodeInfo.obtain().apply { setBoundsInScreen(Rect(40, 400, 1040, 480)); text = "animation podcasts"; isClickable = true; isVisibleToUser = true })
    }

    private inner class Screen : ShizukuHiddenScreen(ctx) {
        override suspend fun open(widthPx: Int, heightPx: Int, dpi: Int) = DisplaySession("s", display, 0)
        override suspend fun launch(s: DisplaySession, pkg: String, activity: String?, deepLink: String?) = true
        override suspend fun close(s: DisplaySession) = Unit
        override suspend fun key(s: DisplaySession, code: Int): Boolean { if (code == 66) enters++; return true }
    }
    private class Script(vararg replies: ToolCall) : Brain {
        val queue = ArrayDeque(replies.toList()); val prompts = mutableListOf<String>()
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
            prompts += turns.last().content.toString()
            return BrainReply.Calls(buildJsonObject {}, listOf(queue.removeFirstOrNull() ?: ToolCall(null, "done", buildJsonObject { put("result", "done") })))
        }
    }
    private val enter = ToolCall(null, "key", buildJsonObject { put("name", "enter") })
    private fun hand(brain: Brain) = UseApp(Screen(), brain, maxActions = 6, ceiling = 6, budgetMs = 60_000, log = {}, scope = scope)
    private fun find() = buildJsonObject { put("app", "com.podcasts"); put("goal", "find one episode about animation"); put("count", 1) }

    @Before fun setUp() {
        HiddenSize.pin(1080, 2400, 480)
        val svc = Robolectric.buildService(MisuraAccessibility::class.java).get()
        val win = AccessibilityWindowInfo.obtain().also { w -> shadowOf(w).setType(AccessibilityWindowInfo.TYPE_APPLICATION); shadowOf(w).setRoot(root); shadowOf(w).setDisplayId(display) }
        shadowOf(svc).setWindowsOnDisplay(display, listOf(win))
        MisuraAccessibility.instance = svc
        HiddenInput.send = { _, _, cb -> cb.onCompleted(null); true }
    }
    @After fun tearDown() { MisuraAccessibility.instance = null; scope.cancel() }

    @Test fun enterInAFindRunIsNotPressedAndPointsAtASuggestion() = runBlocking {
        val brain = Script(enter)
        val h = hand(brain); val r = h.run(find()); h.releaseParked()
        assertEquals("Enter is never pressed", 0, enters)
        assertTrue(brain.prompts[1], brain.prompts[1].contains("tap a matching suggestion"))
        assertFalse(brain.prompts[1], brain.prompts[1].contains("chat's name"))
        assertFalse("no question card: $r", r.containsKey("askUser"))
    }

    @Test fun insideStepsTheSameLineIsSaid() = runBlocking {
        val steps = ToolCall(null, "steps", buildJsonObject {
            put("actions", buildJsonArray {
                add(buildJsonObject { put("tool", "tap"); put("i", 0) } as JsonObject)
                add(buildJsonObject { put("tool", "key"); put("name", "enter") } as JsonObject)
            })
        })
        val brain = Script(steps)
        val h = hand(brain); h.run(find()); h.releaseParked()
        assertEquals(0, enters)
        assertTrue(brain.prompts.toString(), brain.prompts.any { it.contains("tap a matching suggestion") })
        assertFalse(brain.prompts.toString(), brain.prompts.any { it.contains("never runs inside steps") })
    }
}

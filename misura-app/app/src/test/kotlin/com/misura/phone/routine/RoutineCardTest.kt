package com.misura.phone.routine

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.toolQuestion
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 15 Dec (owner, after a mockup): a routine card shows only what's proposed (when + Misura's summary, or the routine's title),
 * never the request's exact words. The Save tap still stores, and the gate still binds, the full routine with its prompt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RoutineCardTest {
    private val ctx = ApplicationProvider.getApplicationContext<Application>()
    private val store = RoutineStore(ctx)
    private val prompt = "Remind me to stretch for ten minutes, then check my calendar for today's first meeting"
    @After fun clear() { ctx.getSharedPreferences("routines", android.content.Context.MODE_PRIVATE).edit().clear().commit() }

    private fun j(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun add(tool: RoutineTool, p: String = prompt) = runBlocking {
        tool.run(j("""{"action":"add","title":"Stretch and first meeting","time":"08:00","days":"daily","prompt":"$p","summary":"I'll remind you to stretch and check meetings"}"""))
    }
    private fun ask(r: JsonObject) = r["askUser"]!!.jsonObject

    @Test fun theSaveCardShowsWhenAndSummaryButNotThePrompt() {
        val tool = RoutineTool(store)
        val r = add(tool)
        assertFalse(r.toString().contains("stretch for ten"))
        assertNull(ask(r)["line"])
        val q = toolQuestion(r)!!
        assertEquals("Routine · every day at 08:00", q.label)
        assertEquals("I'll remind you to stretch and check meetings", q.title)
        assertEquals(listOf("Save", "Don't"), q.choices)
        // The tap stores the full routine, prompt included.
        tool.answered(q.gate!!, true)
        assertEquals(prompt, store.all().single().routine.prompt)
    }

    @Test fun theCardStillApprovesTheExactPrompt() {
        val tool = RoutineTool(store)
        val first = toolQuestion(add(tool))!!.gate!!
        val second = toolQuestion(add(tool, "Book me a taxi"))!!.gate!! // same title, time and summary; another prompt
        tool.answered(first, true) // replaced by the newer card: does nothing
        assertEquals(emptyList<Saved>(), store.all())
        tool.answered(second, true)
        assertEquals("Book me a taxi", store.all().single().routine.prompt)
    }

    @Test fun removeAndRunCardsShowTheTitleNotThePrompt() {
        store.put(Saved(com.misura.core.routine.Routine("r1", "Stretch and first meeting", com.misura.core.routine.Trigger.Time(8, 0), prompt)))
        val tool = RoutineTool(store)
        listOf("remove" to "Remove", "run" to "Run").forEach { (action, go) ->
            val r = runBlocking { tool.run(j("""{"action":"$action","id":"r1"}""")) }
            assertFalse(r.toString().contains("stretch for ten"))
            val q = toolQuestion(r)!!
            assertEquals("Routine · every day at 08:00", q.label)
            assertEquals("Stretch and first meeting", q.title)
            assertEquals(listOf(go, "Don't"), q.choices)
        }
    }
}

/** The title-only card on Home: kicker, title once, the two buttons; no body line under the title. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RoutineCardRenderTest {
    @get:org.junit.Rule val rule = androidx.compose.ui.test.junit4.createComposeRule()

    @Test fun aTitleOnlyCardShowsTheTitleOnce() {
        val title = "I'll remind you to stretch and check meetings"
        val q = com.misura.core.agent.Say.Question(title, listOf("Save", "Don't"), gate = "rt:1", label = "Routine · every day at 08:00", title = title)
        rule.setContent { com.misura.phone.cards.MisuraSurface { com.misura.phone.screen.QuestionCard(q) {} } }
        rule.onNodeWithText("Routine · every day at 08:00", substring = true, useUnmergedTree = true).assertExists()
        assertEquals(1, rule.onAllNodesWithText(title, useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithText("Save", substring = true, useUnmergedTree = true).assertExists()
    }
}

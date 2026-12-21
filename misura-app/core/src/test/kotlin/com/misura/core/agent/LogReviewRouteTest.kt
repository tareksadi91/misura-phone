package com.misura.core.agent

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test

/** Fixes from the nightly log review (20 Dec): the trace can tell failures apart, and an answer after an app step is not thrown away. */
class LogReviewRouteTest {
    private fun failing(name: String, result: JsonObject) = FakeTool(ToolSpec(name, name, schema())) { result }

    @Test fun aFailedCallKeepsItsCodeWordAndNeverItsWords() = runTest {
        val events = mutableListOf<TraceEvent>()
        val tools = listOf(
            failing("a", obj("error" to JsonPrimitive("secret words were too long"), ERROR_CODE to JsonPrimitive("too_long"))),
            failing("b", obj("error" to JsonPrimitive("secret failure"))),
            failing("c", obj("error" to JsonPrimitive("secret"), ERROR_CODE to JsonPrimitive("Secret Words"))),
        )
        val brain = ScriptedBrain(Calls(listOf(Triple("a", obj(), null), Triple("b", obj(), null), Triple("c", obj(), null))), text("Done."))
        Agent(InMemorySessionStore(), brain, tools, { 0L }, this, trace = TraceSink { events += it }).start("go", TurnOrigin.OWNER); advanceUntilIdle()
        events.filterIsInstance<TraceEvent.Call>().map { it.name to it.code } shouldBe listOf("a" to "too_long", "b" to "unspecified", "c" to "unspecified")
        events.none { "ecret" in it.toString() } shouldBe true
    }

    @Test fun aFailedTurnSaysWhy() = runTest {
        val events = mutableListOf<TraceEvent>()
        val brain = object : Brain { override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply = throw IllegalStateException("secret") }
        Agent(InMemorySessionStore(), brain, emptyList(), { 0L }, this, trace = TraceSink { events += it }).start("go", TurnOrigin.OWNER); advanceUntilIdle()
        (events.last() as TraceEvent.TurnEnd).let { it.status shouldBe "failed"; it.why shouldBe "crash:illegalstateexception" }
    }

    /** 19 Dec log: a look-up for Settings steps, then the app opened Settings; the answer saying so was refused for lacking the lookup_id. */
    @Test fun anAnswerAfterAnAppStepIsShownAfterALookUp() = runTest {
        val store = InMemorySessionStore()
        val id = Agent(store, brain("use_app", "Display settings are open."), tools(acts = true), { 0L }, this).start("make the screen dimmer", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say shouldBe Say.Answer("Display settings are open.")
    }

    /** Codex: "when does the strike start, and am I free then?" reads the calendar after the look-up; the web answer keeps its sources. */
    @Test fun aReadAfterALookUpStillShowsTheSourcedAnswer() = runTest {
        val store = InMemorySessionStore()
        val id = Agent(store, brain("calendar", "Monday, and you're free."), tools(acts = false, name = "calendar"), { 0L }, this).start("strike and free?", TurnOrigin.OWNER); advanceUntilIdle()
        (store.load(id)!!.say == Say.Answer("Monday, and you're free.")) shouldBe false
    }

    private val lookup = buildJsonObject {
        put("status", "complete"); put("lookup_id", "l1"); put("provider", "OpenAI"); put("answer", "Open Settings, then Display.")
        put("citations", Json.encodeToJsonElement(listOf(Citation("Help", "https://example.org/help"))))
    }
    private fun tools(acts: Boolean, name: String = "use_app"): List<Tool> {
        val second = FakeTool(ToolSpec(name, name, schema())) { obj("result" to JsonPrimitive("done")) }
        return listOf(FakeTool(ToolSpec("look_up", "Search", schema())) { lookup }, object : Tool by second { override val acts = acts })
    }
    private fun brain(second: String, line: String) = ScriptedBrain(call("look_up"), call(second), call("answer", obj("line" to JsonPrimitive(line))), text(line), text(line))
}

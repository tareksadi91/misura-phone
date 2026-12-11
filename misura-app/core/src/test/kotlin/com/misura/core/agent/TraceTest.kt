package com.misura.core.agent

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Test

/** The run trace (11 Dec): a turn's words in, each call of each reply with its outcome keys (built-ins too), and how it ended. Never words. */
class TraceTest {
    private val found = obj("places" to kotlinx.serialization.json.JsonArray(listOf(obj("placeId" to JsonPrimitive("cafe"), "label" to JsonPrimitive("Test Café")))))

    @Test fun aTurnIsTracedInOrderWithoutItsWords() = runTest {
        val events = mutableListOf<TraceEvent>()
        val brain = ScriptedBrain(call("find_places"), Calls(listOf(Triple("show_places", obj("placeIds" to kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("cafe")))), null))))
        val store = InMemorySessionStore()
        val agent = Agent(store, brain, listOf(FakeTool(ToolSpec("find_places", "find places", obj())) { found }), { 7 }, this, trace = TraceSink { events += it })
        val id = agent.start("a secret café wish", TurnOrigin.OWNER); advanceUntilIdle()
        events.map { it::class.simpleName } shouldBe listOf("TurnIn", "Call", "Call", "TurnEnd")
        (events[0] as TraceEvent.TurnIn).let { it.session shouldBe id; it.chars shouldBe "a secret café wish".length; it.origin shouldBe "OWNER" }
        (events[1] as TraceEvent.Call).let { it.name shouldBe "find_places"; it.outcome shouldBe listOf("places") }
        (events[2] as TraceEvent.Call).let { it.name shouldBe "show_places"; it.outcome shouldBe listOf("ok") }
        (events[3] as TraceEvent.TurnEnd).let { it.status shouldBe "idle"; it.say shouldBe "none" } // places on screen, no line
        events.none { "secret" in it.toString() } shouldBe true
    }

    @Test fun aFailingSinkNeverChangesTheTurn() = runTest {
        val store = InMemorySessionStore()
        val agent = Agent(store, ScriptedBrain(text("Hornbach closes at 20:00.")), emptyList(), { 0 }, this, trace = TraceSink { error("disk full") })
        val id = agent.start("when does hornbach close", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say shouldBe Say.Answer("Hornbach closes at 20:00.")
    }
}

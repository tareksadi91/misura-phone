package com.misura.core.agent

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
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
    /** Nightly review, 21 Dec: draft_message "failed with an unspecified error"; it was the quick-reply miss that falls back to the app. */
    @Test fun aQuickReplyMissIsTracedByItsCode() = runTest {
        val events = mutableListOf<TraceEvent>()
        val drafter = object : Drafter {
            override suspend fun discard(taskId: String): com.misura.core.task.Task? = null
            override suspend fun draft(to: String, text: String): Draft = Draft.NoChat(to, emptyList())
        }
        val agent = Agent(InMemorySessionStore(), ScriptedBrain(call(DRAFT_MESSAGE, obj("to" to JsonPrimitive("Bob"), "text" to JsonPrimitive("hi"))), text("Which app?")),
            emptyList(), { 0 }, this, drafter = drafter, trace = TraceSink { events += it })
        agent.start("tell bob hi", TurnOrigin.OWNER); advanceUntilIdle()
        events.filterIsInstance<TraceEvent.Call>().single { it.name == DRAFT_MESSAGE }.code shouldBe "quick_reply_miss"
    }

    /** Nightly review, 21 Dec: two voice sessions "never ended": a turn stopped by the owner wrote no end at all. */
    @Test fun aStoppedTurnEndsAsStoppedInTheTrace() = runTest {
        val events = mutableListOf<TraceEvent>()
        val never = kotlinx.coroutines.CompletableDeferred<Unit>()
        val agent = Agent(InMemorySessionStore(), ScriptedBrain({ never.await(); error("unreached") }), emptyList(), { 0 }, this, trace = TraceSink { events += it })
        val id = agent.start("find me a bench", TurnOrigin.OWNER); runCurrent()
        agent.dismiss(id); advanceUntilIdle()
        events.filterIsInstance<TraceEvent.TurnEnd>().single().let { it.session shouldBe id; it.status shouldBe "stopped" }
    }
}

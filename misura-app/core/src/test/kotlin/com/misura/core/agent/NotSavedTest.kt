package com.misura.core.agent

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.encodeToJsonElement
import org.junit.jupiter.api.Test

/** Codex P1 (Task 5): after a change the owner asked for did not happen, the turn's answer says so; the model's "Noted" is never shown or spoken. */
class NotSavedTest {
    /** An owner-request tool whose changes fail while [fails] holds; reads ("find") always work. */
    private class Keeper(var fails: List<Boolean>) : Tool {
        override val spec = ToolSpec("keep", "test", JsonObject(emptyMap()))
        override val ownerRequest = true
        override val notDone = "Not saved: "
        override fun ownerAction(args: JsonObject) = (args["action"] as? JsonPrimitive)?.content?.takeIf { it != "find" }
        override suspend fun run(args: JsonObject): JsonObject {
            if (ownerAction(args) == null) return buildJsonObject { put("error", "nothing found") }
            val fail = fails.first(); fails = fails.drop(1)
            return if (fail) buildJsonObject { put("error", "not saved: the note could not be stored securely; nothing changed") } else buildJsonObject { put("noted", "x") }
        }
        override fun label(args: JsonObject) = "Keeping"
        override fun summary(result: JsonObject): String? = null
    }
    private fun add() = call("keep", buildJsonObject { put("action", "add") })
    private val yes = call(OWNER_ASKED_TOOL, buildJsonObject { put("asked", true) })
    private val no = call(OWNER_ASKED_TOOL, buildJsonObject { put("asked", false) })

    @Test fun aFailedSaveReplacesTheAnswer() = runTest {
        val store = InMemorySessionStore()
        val agent = Agent(store, ScriptedBrain(add(), yes, text("Noted.")), listOf(Keeper(listOf(true))), { 0 }, this)
        val id = agent.start("note this", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say shouldBe Say.Answer("Not saved: the note could not be stored securely; nothing changed")
        thread(store.turns(id)).single().answer shouldBe "Not saved: the note could not be stored securely; nothing changed"
    }
    @Test fun aRefusedChangeReplacesTheAnswer() = runTest {
        val store = InMemorySessionStore()
        val agent = Agent(store, ScriptedBrain(add(), no, text("Noted.")), listOf(Keeper(emptyList())), { 0 }, this)
        val id = agent.start("note this", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say shouldBe Say.Answer("Not saved: $OWNER_REFUSAL")
    }
    @Test fun anAnswerCallAfterAFailedSaveIsNotShown() = runTest {
        val store = InMemorySessionStore()
        val agent = Agent(store, ScriptedBrain(add(), yes, call("answer", buildJsonObject { put("line", "Noted.") }), text("Noted, really.")), listOf(Keeper(listOf(true))), { 0 }, this)
        val id = agent.start("note this", TurnOrigin.OWNER); advanceUntilIdle()
        (store.load(id)!!.say as Say.Answer).line.startsWith("Not saved: ") shouldBe true
        thread(store.turns(id)).single().answer!!.startsWith("Not saved: ") shouldBe true
    }
    @Test fun aLaterSuccessAndAFailedReadLeaveTheAnswerAlone() = runTest {
        val store = InMemorySessionStore()
        val agent = Agent(store, ScriptedBrain(add(), yes, add(), call("keep", buildJsonObject { put("action", "find") }), text("Noted.")), listOf(Keeper(listOf(true, false))), { 0 }, this)
        val id = agent.start("note this", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say shouldBe Say.Answer("Noted.")
    }
    /** Codex re-check: a question's line is replaced too (its options stay), on the card and in the thread on screen. */
    @Test fun aQuestionAfterAFailedSaveSaysNotSaved() = runTest {
        val store = InMemorySessionStore()
        val ask = call("ask", buildJsonObject { put("line", "Noted. Anything else?"); put("choices", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("Yes"), JsonPrimitive("No")))) })
        val agent = Agent(store, ScriptedBrain(add(), yes, ask), listOf(Keeper(listOf(true))), { 0 }, this)
        val id = agent.start("note this", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say shouldBe Say.Question("Not saved: the note could not be stored securely; nothing changed", listOf("Yes", "No"))
        thread(store.turns(id)).single().answer shouldBe "Not saved: the note could not be stored securely; nothing changed"
    }
    /** Final review P2: a change skipped because the call budget ran out did not happen either: "Noted." never stands. */
    @Test fun anAddSkippedByTheCallBudgetSaysNotSaved() = runTest {
        val store = InMemorySessionStore()
        val find = Triple("keep", buildJsonObject { put("action", "find") }, null as String?)
        val addCall = Triple("keep", buildJsonObject { put("action", "add") }, null as String?)
        val keeper = Keeper(emptyList())
        val agent = Agent(store, ScriptedBrain(Calls(listOf(find, addCall)), text("Noted.")), listOf(keeper), { 0 }, this, maxCalls = 1)
        val id = agent.start("note this", TurnOrigin.OWNER); advanceUntilIdle()
        (store.load(id)!!.say as Say.Answer).line.startsWith("Not saved") shouldBe true
        thread(store.turns(id)).single().answer!!.startsWith("Not saved") shouldBe true
    }

    /** 20 Dec log (a1793354): the owner asked to remember something in a turn that also read outside text; the save was refused and the
     *  model's "I'll remember that" stood. A memory tool refused after outside text says Not saved when the owner's own words asked. */
    private class Memo : Tool {
        var saved = 0
        override val spec = ToolSpec("remember", "test", JsonObject(emptyMap()))
        override val userOnly = true
        override suspend fun run(args: JsonObject): JsonObject { saved++; return buildJsonObject { put("remembered", "x") } }
        override fun label(args: JsonObject) = "Remembering"
        override fun summary(result: JsonObject): String? = null
    }
    private class Reader : Tool {
        override val spec = ToolSpec("read", "test", JsonObject(emptyMap()))
        override suspend fun run(args: JsonObject) = buildJsonObject { put("text", "a page") }
        override fun label(args: JsonObject) = "Reading"
        override fun summary(result: JsonObject): String? = null
    }
    private val memo = call("remember", buildJsonObject { put("fact", "oat milk") })
    @Test fun aMemoryTheOwnerAskedForRefusedAfterOutsideTextSaysNotSaved() = runTest {
        val store = InMemorySessionStore(); val m = Memo()
        // read (outside text) → remember (refused) → the isolated yes/no check: the owner asked → the model claims success.
        val agent = Agent(store, ScriptedBrain(call("read"), memo, yes, text("I'll remember that.")), listOf(Reader(), m), { 0 }, this)
        val id = agent.start("look it up and remember I like oat milk", TurnOrigin.OWNER); advanceUntilIdle()
        m.saved shouldBe 0
        store.load(id)!!.say shouldBe Say.Answer("Not saved: $NOT_SAVED_AFTER_OUTSIDE")
        thread(store.turns(id)).single().answer shouldBe "Not saved: $NOT_SAVED_AFTER_OUTSIDE"
    }
    /** Owner, 25 Dec: a verified lookup answer shows Not saved in front of it, its words and sources kept (was: the lookup hid Not saved). */
    @Test fun aLookupAnswerKeepsItsSourcesWithNotSavedInFront() = runTest {
        val store = InMemorySessionStore(); val m = Memo()
        val exact = Say.Answer("Opens in May.", listOf(Citation("Museum", "https://example.org/museum", 0, 5)), "OpenAI")
        val lookupId = java.util.UUID.randomUUID().toString()
        val lookUp = FakeTool(ToolSpec("look_up", "Search", schema())) { buildJsonObject {
            put("status", "complete"); put("lookup_id", lookupId); put("provider", exact.provider)
            put("answer", exact.line); put("citations", kotlinx.serialization.json.Json.encodeToJsonElement(exact.citations))
        } }
        val answer = call("answer", buildJsonObject { put("line", "I'll remember that, it opens in May."); put("lookup_id", lookupId) })
        val agent = Agent(store, ScriptedBrain(call("look_up"), memo, yes, answer), listOf(lookUp, m), { 0 }, this)
        val id = agent.start("look up when the museum reopens and remember I want to go", TurnOrigin.OWNER); advanceUntilIdle()
        m.saved shouldBe 0
        val want = exact.after("Not saved: $NOT_SAVED_AFTER_OUTSIDE")
        store.load(id)!!.say shouldBe want
        want.citations.all { it.validFor(want.line) } shouldBe true
        want.line.substring(want.citations[0].start!!, want.citations[0].end!!) shouldBe "Opens"
        thread(store.turns(id)).single().citedAnswer shouldBe want
    }
    @Test fun aMemoryMisuraPickedUpItselfRefusedAfterOutsideTextStaysSilent() = runTest {
        val store = InMemorySessionStore(); val m = Memo()
        // "I'm vegetarian, find dinner" kind: no save asked for, the refusal stays quiet and the real answer stands (Astra).
        val agent = Agent(store, ScriptedBrain(call("read"), memo, no, text("It opens at nine.")), listOf(Reader(), m), { 0 }, this)
        val id = agent.start("when does it open", TurnOrigin.OWNER); advanceUntilIdle()
        m.saved shouldBe 0
        store.load(id)!!.say shouldBe Say.Answer("It opens at nine.")
    }
    /** An owner-request tool that is one route among others (playback): its failure doesn't settle the outcome ([Tool.notDone] null). */
    private class Player : Tool {
        override val spec = ToolSpec("player", "test", JsonObject(emptyMap()))
        override val ownerRequest = true
        override fun ownerAction(args: JsonObject) = "play something"
        override suspend fun run(args: JsonObject) = buildJsonObject { put("error", "Nothing matches \"Weekly\".") }
        override fun label(args: JsonObject) = "Playing"
        override fun summary(result: JsonObject): String? = null
    }
    /** Another route to the same thing (the hand in the app), which works. */
    private class Hand : Tool {
        override val spec = ToolSpec("hand", "test", JsonObject(emptyMap()))
        override val acts = true
        override suspend fun run(args: JsonObject) = buildJsonObject { put("result", "Weekly started playing.") }
        override fun label(args: JsonObject) = "In the app"
        override fun summary(result: JsonObject): String? = null
    }
    private val playIt = call("player", buildJsonObject { put("action", "play") })
    private val handIt = call("hand", buildJsonObject { put("goal", "play Weekly") })

    /** Phone, 22 Dec (Discover Weekly): Spotify's API found no match, the hand then played it, and "Not done: Nothing matches" replaced "Playing". */
    @Test fun anotherRouteThatWorkedKeepsItsAnswer() = runTest {
        val store = InMemorySessionStore()
        val agent = Agent(store, ScriptedBrain(playIt, yes, handIt, call("answer", buildJsonObject { put("line", "Playing Weekly.") })), listOf(Player(), Hand()), { 0 }, this)
        val id = agent.start("play my weekly", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say shouldBe Say.Answer("Playing Weekly.")
        thread(store.turns(id)).single().answer shouldBe "Playing Weekly."
    }
    @Test fun anotherRouteThatWorkedKeepsItsTextAnswer() = runTest {
        val store = InMemorySessionStore()
        val agent = Agent(store, ScriptedBrain(playIt, yes, handIt, text("Playing Weekly.")), listOf(Player(), Hand()), { 0 }, this)
        val id = agent.start("play my weekly", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say shouldBe Say.Answer("Playing Weekly.")
    }
}

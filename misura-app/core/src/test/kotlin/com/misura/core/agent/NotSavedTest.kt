package com.misura.core.agent

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

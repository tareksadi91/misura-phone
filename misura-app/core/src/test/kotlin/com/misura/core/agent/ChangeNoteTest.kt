package com.misura.core.agent

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

/** Round 3 (Codex P2): a card change note goes to the model with its own turn only, never with later ones. */
class ChangeNoteTest {
    private fun user(vararg texts: String) = Turn("user", buildJsonObject { put("role", "user"); put("parts", buildJsonArray { texts.forEach { t -> add(buildJsonObject { put("text", t) }) } }) })
    private fun model(t: String) = Turn("model", buildJsonObject { put("role", "model"); put("parts", buildJsonArray { add(buildJsonObject { put("text", t) }) }) })

    @Test fun theNoteStaysWithItsTurnOnly() {
        val changed = user("show my week", changeNote("widget card"))
        forModel(listOf(user("make a widget"), model("ok"), changed)).last().content.toString() shouldContain "widget card"
        val later = forModel(listOf(user("make a widget"), model("ok"), changed, model("done"), user("thanks")))
        later.joinToString { it.content.toString() } shouldNotContain "widget card"
        later[2].content.toString() shouldContain "show my week" // the owner's words stay
        (later[2].content["parts"] as kotlinx.serialization.json.JsonArray).size shouldBe 1
    }

    @Test fun followUpCarriesTheNote() = kotlinx.coroutines.test.runTest {
        val seen = mutableListOf<List<Turn>>()
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply { seen += turns; return text("ok")() }
        }
        val store = InMemorySessionStore()
        val agent = Agent(store, brain, emptyList(), { testScheduler.currentTime }, this)
        val id = agent.start("make a widget", TurnOrigin.OWNER); testScheduler.advanceUntilIdle()
        agent.followUp(id, "show my week", change = "widget card"); testScheduler.advanceUntilIdle()
        seen.last().last().content.toString() shouldContain "(A change to the card in front: the widget card.)"
        agent.followUp(id, "thanks"); testScheduler.advanceUntilIdle()
        seen.last().joinToString { it.content.toString() } shouldNotContain "widget card"
    }
}

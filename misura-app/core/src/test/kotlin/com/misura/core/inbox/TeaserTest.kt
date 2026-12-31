package com.misura.core.inbox

import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.ToolCall
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The line announcing a message (31 Dec): one tool-less model call; a failed call never loses the message. */
class TeaserTest {
    private val m = Msg("id", "app.chat", "c", "Sender A", false, false, "TEXT-1", 0)
    private class Fake(val answer: suspend () -> BrainReply) : Brain {
        var system = ""; var tools = emptyList<ToolSpec>(); var text = ""
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
            this.system = system; this.tools = tools; text = turns.single().content.toString(); return answer()
        }
    }
    private fun call(vararg kv: Pair<String, String>) = BrainReply.Calls(JsonObject(emptyMap()), listOf(ToolCall("1", TEASER_TOOL, buildJsonObject { kv.forEach { (k, v) -> put(k, v) } })))

    @Test fun theModelsLineIsSaidAndItSeesOnlyTheMessageAndOneTool() = runTest {
        val b = Fake { call("say" to "Sender A  asks\nabout dinner") }
        assertEquals(Teaser.Say("Sender A asks about dinner"), teaser(b, m, "Chat"))
        assertEquals(listOf(TEASER_TOOL), b.tools.map { it.name }) // no tool that acts
        assertTrue("TEXT-1" in b.text && "Sender A" in b.text)
    }

    @Test fun notWorthItIsSkipped() = runTest {
        assertEquals(Teaser.Skip, teaser(Fake { call("skip" to "marketing") }, m, "Chat"))
    }

    @Test fun aFailedSlowOrEmptyAnswerSaysThePlainLine() = runTest {
        val plain = Teaser.Say("Sender A on Chat.")
        assertEquals(plain, teaser(Fake { throw java.io.IOException("down") }, m, "Chat"))
        assertEquals(plain, teaser(Fake { delay(10_000); call("say" to "late") }, m, "Chat", timeoutMs = 1_000))
        assertEquals(plain, teaser(Fake { BrainReply.Text(JsonObject(emptyMap()), "hello") }, m, "Chat"))
        assertEquals(plain, teaser(Fake { call("say" to "  ") }, m, "Chat"))
    }

    @Test fun aLongLineIsCut() = runTest {
        val t = teaser(Fake { call("say" to "word ".repeat(60)) }, m, "Chat") as Teaser.Say
        assertTrue(t.line.length <= 121 && t.line.endsWith("…"))
    }
}

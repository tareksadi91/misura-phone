package com.misura.phone.voice.live

import com.misura.core.agent.*
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Test

/**
 * Pocket mode (owner, 22 Dec): "suggest three podcasts" showed three cards, but the voice said only the pick. The whole road: the provider's
 * messages, the link, the desk, VoiceWork, a real Agent, a tool that finds things, show_items, and the function output the voice speaks.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceChoicesRouteTest {
    private class Mem : SessionStore {
        val s = LinkedHashMap<String, Session>(); val t = HashMap<String, MutableList<Turn>>()
        override suspend fun load(id: String) = s[id]
        override suspend fun save(x: Session) { s[x.id] = x }
        override suspend fun turns(id: String) = t[id].orEmpty().toList()
        override suspend fun append(id: String, x: Turn) { t.getOrPut(id) { mutableListOf() } += x }
        override suspend fun delete(id: String) { s -= id }
        override suspend fun recent(limit: Int) = s.values.toList()
    }
    private fun calls(n: String, args: JsonObject): BrainReply = BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") {
        addJsonObject { putJsonObject("functionCall") { put("name", n); put("args", args) } } } }, listOf(ToolCall(null, n, args)))
    private val find = object : Tool {
        override val spec = ToolSpec("find", "find", JsonObject(emptyMap()))
        override suspend fun run(args: JsonObject) = buildJsonObject { putJsonArray("items") {
            addJsonObject { put("id", "e1"); put("title", "Design Talk"); put("detail", "New episode, 42 min") }
            addJsonObject { put("id", "e2"); put("title", "Tech Weekly"); put("detail", "New episode, 18 min") }
            addJsonObject { put("id", "e3"); put("title", "Startup Hour"); put("detail", "New episode, 65 min") } } }
        override fun label(args: JsonObject) = "Looking"; override fun summary(result: JsonObject): String? = null
    }

    /** Two spoken requests on one call: the suggestions, then "play the second". Returns what the voice was given to speak, in order. */
    private suspend fun TestScope.spoken(): List<String> {
        val store = Mem(); val sent = mutableListOf<String>(); var step = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply = when (step++) {
                0 -> calls("find", JsonObject(emptyMap()))
                1 -> calls("show_items", buildJsonObject { putJsonArray("itemIds") { add("e1"); add("e2"); add("e3") }; put("pick", "e2")
                    put("line", "I'd start with Tech Weekly: it fits the time you have.") })
                else -> calls("answer", buildJsonObject { put("line", "Playing Tech Weekly.") })
            }
        }
        lateinit var agent: Agent
        val work = VoiceWork(this, { agent }, store::load, store::turns, { 0L })
        agent = Agent(store, brain, listOf(find), { 0 }, this, onSettled = work.joined { })
        val link = VoiceLink(OpenAiVoice("k"), object : VoiceOut { override fun play(itemId: String, pcm: ByteArray) = Unit; override fun interrupt() = emptyMap<String, Long>() }, { reply -> work.open(reply) }, { })
        link.opened(object : VoiceSocket { override fun send(text: String): Boolean { sent += text; return true }; override fun close() = Unit })
        fun ask(item: String, words: String, call: String, args: String = "{}") {
            link.message("""{"type":"input_audio_buffer.committed","item_id":"$item"}""")
            link.message("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"$item","transcript":"$words"}""")
            link.message("""{"type":"response.done","response":{"status":"completed","output":[{"type":"function_call","name":"do_work","call_id":"$call","arguments":${Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(args))}}]}}""")
        }
        ask("i1", "suggest a few podcasts", "c1"); advanceUntilIdle()
        // Codex P2: the yes goes on with the same thread (the same session), whose cards stay on the phone.
        ask("i2", "play the second one", "c2", """{"thread":1}"""); advanceUntilIdle()
        store.s.values.single().items?.itemIds shouldBe listOf("e1", "e2", "e3")
        link.close(); advanceUntilIdle()
        return sent.filter { "function_call_output" in it }.map { Json.parseToJsonElement(it).jsonObject["item"]!!.jsonObject["output"]!!.jsonPrimitive.content }
    }

    @Test fun everyOptionIsSpokenInOrderThenThePickAndAYesDoesNotRepeatThem() = runTest {
        val (suggestions, played) = spoken()
        val order = listOf("Design Talk", "Tech Weekly", "Startup Hour").map { suggestions.indexOf(it) }
        order.all { it >= 0 } shouldBe true
        order shouldBe order.sorted()
        suggestions shouldContain "42 min"; suggestions shouldContain "65 min"
        suggestions shouldContain "I'd start with Tech Weekly"
        // 24 Dec pocket test: a bare list was trimmed to the pick by the voice; it is told to say all of it.
        suggestions shouldContain com.misura.core.voice.VoiceDesk.IN_FULL
        played shouldContain "Playing Tech Weekly."
        played shouldNotContain "Design Talk"
    }
}

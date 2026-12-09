package com.misura.phone.brain

import com.misura.core.agent.*
import com.misura.phone.hands.actionsFor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in, paid (cents): the real Anthropic API accepts the cache fields and returns hits. Runs only with ANTHROPIC_API_KEY set. */
class AnthropicCacheLive {
    @Test fun cacheHitsComeBack() = runBlocking<Unit> {
        val key = System.getenv("ANTHROPIC_API_KEY").orEmpty(); assumeTrue(key.isNotBlank())
        val brain = AnthropicBrain(key, "claude-opus-5-5", readTimeoutMs = 120_000)
        val system = "You operate one Android app for the user by reading its screen and acting on it. " + (1..120).joinToString(" ") { "Rule $it: read the screen, pick one element, act once, and check the result before the next step." }
        fun user(t: String) = Turn("user", buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", t) }) }) })
        fun model(t: String) = Turn("model", buildJsonObject { put("role", "model"); put("parts", buildJsonArray { add(buildJsonObject { put("text", t) }) }) })
        val tools = actionsFor(emptySet())
        val a = brain.next(system, listOf(user("Goal: say ok. Screen: [0] text \"A\". Reply with the word ok, no tool.")), tools).usage!!
        val b = brain.next(system, listOf(user("Goal: say ok. Screen: [0] text \"B\". Reply with the word ok, no tool.")), tools).usage!!
        val talk = listOf(user("Reply with the word ok, no tool."), model("ok"), user("Again: reply ok, no tool."))
        val c = brain.next(system, talk, tools).usage!!
        val d = brain.next(system, talk + model("ok") + user("Once more: reply ok, no tool."), tools).usage!!
        listOf("step A" to a, "step B" to b, "chat 1" to c, "chat 2" to d).forEach { (n, u) -> println("CACHE $n: ${u.line()}") }
        check(b.cached > 0) { "app-loop step did not read tools+system from the cache" }
        check(d.cached > c.cached) { "conversation history was not read from the cache" }
    }
}

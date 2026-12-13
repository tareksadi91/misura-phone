package com.misura.phone.voice.live

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.TestScope
import org.junit.Test

/**
 * 13 Dec walk: 29 s of silence after "ready" and nothing in the log to say whether the provider heard speech, cancelled its replies, or
 * never answered. Through the production link: every provider event leaves one timed line, and no line carries the owner's or the voice's words.
 */
class VoiceTimingTest {
    private val secret = "take me to the fixture hotel"

    @Test fun eachProviderEventLeavesAWordFreeTimedLine() {
        val lines = mutableListOf<String>()
        // The production desk; its work never runs here (the test scope is not advanced), only the link's lines are read.
        val work = VoiceWork(TestScope(), { error("no agent in this test") }, { null }, { emptyList() }, { 0L })
        val link = VoiceLink(OpenAiVoice("k"), object : VoiceOut { override fun play(itemId: String, pcm: ByteArray) {}; override fun interrupt() = emptyMap<String, Long>() },
            { reply -> work.open(reply) }, {}, onStep = { lines += it })
        link.opened(object : VoiceSocket { override fun send(text: String) = true; override fun close() {} })
        listOf(
            """{"type":"session.updated"}""",
            """{"type":"input_audio_buffer.speech_started"}""",
            """{"type":"response.created"}""",
            // Traffic starts "speech" again: the reply is cancelled and its call dropped.
            """{"type":"response.done","response":{"status":"cancelled","status_details":{"reason":"turn_detected"},"output":[{"type":"function_call","name":"do_work","call_id":"c0","arguments":"{}"}]}}""",
            """{"type":"input_audio_buffer.speech_stopped"}""",
            """{"type":"input_audio_buffer.committed","item_id":"i1"}""",
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"i1","transcript":"$secret"}""",
            """{"type":"response.created"}""",
            """{"type":"response.output_audio.delta","item_id":"o1","delta":"AAAA"}""",
            """{"type":"response.output_audio.delta","item_id":"o1","delta":"AAAA"}""",
            """{"type":"response.output_audio_transcript.done","item_id":"o1","transcript":"On it, looking up $secret"}""",
            """{"type":"response.done","response":{"status":"completed","output":[{"type":"function_call","name":"do_work","call_id":"c1","arguments":"{}"}]}}""",
        ).forEach(link::message)

        val timed = lines.filter { it.startsWith("t=") }.map { it.substringAfter(' ') }
        timed shouldBe listOf("ready", "speech started", "interrupted", "response created", "response done cancelled turn_detected calls=1", "speech stopped",
            "committed", "heard ${secret.length} chars", "response created", "first audio", "said ${"On it, looking up $secret".length} chars",
            "hand-over call words=transcript", "speech done", "response done completed calls=1")
        lines.none { "hotel" in it || "looking" in it } shouldBe true
        lines.all { Regex("""t=\d+ """).containsMatchIn(it) || it == "ready" } shouldBe true
    }

    @Test fun theMicLineCountsFramesAndTheLoudestLevelOnly() {
        val out = mutableListOf<String>()
        val stat = MicStat(0) { out += it }
        val loud = ByteArray(320).also { it[0] = 0x00; it[1] = 0x40 }   // 16384 = -6 dBFS
        stat.tick(100); stat.fed(loud, loud.size)
        stat.tick(200); stat.off++
        stat.tick(1_000)
        out shouldBe listOf("mic t=1000 read=3 sent=1 off=1 paused=0 unsent=0 peak=-6dB")
        stat.tick(1_500); stat.tick(2_000)
        out.last() shouldBe "mic t=2000 read=2 sent=0 off=0 paused=0 unsent=0 peak=-infdB"
    }
}

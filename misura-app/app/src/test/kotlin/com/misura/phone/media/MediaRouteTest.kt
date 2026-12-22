package com.misura.phone.media

import com.misura.core.agent.*
import com.misura.phone.hands.InMemorySessionStoreForTest
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Playback controls through the real Agent → registered media tool → the app's media session (a fake). Astra 21 Dec, layer 1. */
class MediaRouteTest {
    private class FakePlayer(override val pkg: String, override var playing: Boolean, override val title: String?) : MediaTool.Player {
        override val artist: String? = null
        val did = mutableListOf<String>()
        override fun play() { did += "play"; playing = true }
        override fun pause() { did += "pause"; playing = false }
        override fun next() { did += "next" }
        override fun previous() { did += "previous" }
    }

    /** One owner turn: the model calls media with [args]; the isolated owner check answers [asked]. Returns the tool results. */
    private fun turn(players: List<MediaTool.Player>, args: JsonObject, asked: Boolean, words: String, tool: MediaTool = MediaTool({ players })): List<JsonObject> = runBlocking {
        val results = mutableListOf<JsonObject>(); var step = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                if (tools.singleOrNull()?.name == OWNER_ASKED_TOOL) return BrainReply.Calls(buildJsonObject { put("role", "model") },
                    listOf(ToolCall(null, OWNER_ASKED_TOOL, buildJsonObject { put("asked", asked) })))
                turns.last().content["parts"]?.jsonArray?.mapNotNull { it.jsonObject["functionResponse"]?.jsonObject?.get("response")?.jsonObject }?.let { results += it }
                return if (step++ == 0) BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") {
                    addJsonObject { putJsonObject("functionCall") { put("name", "media"); put("args", args) } } } }, listOf(ToolCall(null, "media", args)))
                else BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "Done.") } } }, "Done.")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sessions = InMemorySessionStoreForTest()
        val id = Agent(sessions, brain, listOf(tool), System::currentTimeMillis, scope).start(words, TurnOrigin.OWNER)
        withTimeout(10_000) { while (sessions.load(id)?.status !in setOf(SessionStatus.IDLE, SessionStatus.FAILED)) delay(10) }
        scope.cancel(); results
    }
    private fun act(a: String) = buildJsonObject { put("action", a) }

    @Test fun pauseStopsTheAppThatIsPlayingNotAPausedOne() {
        val podcast = FakePlayer("com.example.podcasts", playing = false, title = "Old episode")
        val music = FakePlayer("com.example.music", playing = true, title = "Song")
        val r = turn(listOf(podcast, music), act("pause"), asked = true, words = "pause the music").single()
        assertEquals(listOf("pause"), music.did)
        assertTrue(podcast.did.isEmpty())
        assertEquals("pause", r["sent"]?.jsonPrimitive?.content)
    }

    @Test fun aChangeTheOwnerDidNotAskForChangesNothing() {
        val music = FakePlayer("com.example.music", playing = true, title = "Song")
        val r = turn(listOf(music), act("next"), asked = false, words = "what's this song").single()
        assertTrue(music.did.isEmpty())
        assertNotNull(r["error"])
    }

    @Test fun nowReadsWithoutTheOwnerCheckAndChangesNothing() {
        val music = FakePlayer("com.example.music", playing = true, title = "Song")
        val r = turn(listOf(music), act("now"), asked = false, words = "what's playing").single()
        assertTrue(music.did.isEmpty())
        assertEquals("Song", r["playing"]?.jsonPrimitive?.content)
        assertEquals("com.example.music", r["app"]?.jsonPrimitive?.content)
    }

    @Test fun nothingPlayingSaysSoAndTouchesNothing() {
        val r = turn(emptyList(), act("resume"), asked = true, words = "resume").single()
        assertTrue(r["error"]!!.jsonPrimitive.content.contains("Nothing"))
        assertEquals("nothing_playing", errorCode(r)) // the trace keeps why, never the words
    }
    /** Codex P2: "resume Spotify" names the app; a paused podcast in another app is left alone. */
    @Test fun aNamedAppIsTheOneChanged() {
        val podcast = FakePlayer("com.example.podcasts", playing = false, title = "Episode")
        val music = FakePlayer("com.example.music", playing = false, title = "Song")
        turn(listOf(podcast, music), buildJsonObject { put("action", "resume"); put("app", "com.example.music") }, asked = true, words = "resume the music app")
        assertEquals(listOf("play"), music.did)
        assertTrue(podcast.did.isEmpty())
    }

    /** Codex P3: without notification access the owner hears why, not "nothing is playing". */
    @Test fun noNotificationAccessSaysSo() {
        val r = turn(emptyList(), act("pause"), asked = true, words = "pause", tool = MediaTool({ throw SecurityException("no listener") })).single()
        assertTrue(r["error"]!!.jsonPrimitive.content.contains("notification access"))
    }

    @Test fun aBlockedAppIsRefusedByName() {
        val music = FakePlayer("com.example.music", playing = true, title = "Song")
        val r = turn(listOf(music), buildJsonObject { put("action", "pause"); put("app", "com.example.music") }, asked = true, words = "pause the music app",
            tool = MediaTool({ listOf(music) }, refusal = { "Misura doesn't work with that app" })).single()
        assertTrue(music.did.isEmpty())
        assertTrue(r["error"]!!.jsonPrimitive.content.startsWith("Misura doesn't work with that app"))
    }
}

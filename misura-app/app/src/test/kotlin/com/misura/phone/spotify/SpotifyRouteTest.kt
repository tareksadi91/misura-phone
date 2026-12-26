package com.misura.phone.spotify

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.*
import com.misura.phone.brain.TinyHttp
import com.misura.phone.hands.InMemorySessionStoreForTest
import com.misura.phone.store.putSecret
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/** Spotify through the real Agent → registered tool → Web API (a TinyHttp stand-in). Owner, 21 Dec: personal Web API use. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SpotifyRouteTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = com.misura.phone.store.StorageCipher({ key }, { })
    private fun prefs() = app.getSharedPreferences("spotify-${System.nanoTime()}", Context.MODE_PRIVATE)

    /** A connected login whose access token is fresh (or expired, for the refresh test). */
    private fun auth(http: TinyHttp, expired: Boolean = false): SpotifyAuth { val p = prefs(); return SpotifyAuth(p, cipher, accounts = http.base).also { a ->
        a.clientId = "cid"
        assertTrue(p.putSecret("spotify_tokens", buildJsonObject { put("access", "A1"); put("refresh", "R1"); put("expiresAt", if (expired) 0L else Long.MAX_VALUE / 2) }.toString(), cipher))
    } }

    private val playlists = """{"items":[
        {"name":"Morning Run","uri":"spotify:playlist:own1","owner":{"id":"me","display_name":"Me"},"tracks":{"total":20}},
        {"name":"Morning Run","uri":"spotify:playlist:other","owner":{"id":"x","display_name":"X"},"tracks":{"total":9}},
        {"name":"Focus","uri":"spotify:playlist:f1","owner":{"id":"me"},"tracks":{"total":5}},
        {"name":"Focus","uri":"spotify:playlist:f2","owner":{"id":"me"},"tracks":{"total":7}}],"next":null}"""

    /** A Spotify stand-in: [devices] answers in turn (the last repeats). */
    private fun spotify(devices: List<String> = listOf(PHONE), onToken: (TinyHttp.Req) -> Pair<Int, String> = { r ->
        // Sign-in always returns a refresh token; a refresh may leave it out (then the old one is kept).
        200 to if ("authorization_code" in r.body) """{"access_token":"A2","refresh_token":"R2","expires_in":3600}""" else """{"access_token":"A2","expires_in":3600}""" }) =
        TinyHttp { r ->
            when {
                r.path.startsWith("/api/token") -> onToken(r)
                r.path == "/v1/me" -> 200 to """{"id":"me"}"""
                r.path.startsWith("/v1/me/playlists") -> 200 to playlists
                r.path.startsWith("/v1/me/player/devices") -> 200 to (synchronized(this) { devicesLeft.removeFirstOrNull() } ?: devices.last())
                r.path.startsWith("/v1/me/player/play") || r.path.startsWith("/v1/me/player/pause") ||
                    r.path.startsWith("/v1/me/player/next") || r.path.startsWith("/v1/me/player/previous") -> 204 to ""
                r.path.startsWith("/v1/search") -> 200 to """{"tracks":{"items":[{"name":"Song","uri":"spotify:track:t1","artists":[{"name":"Band"}]}]}}"""
                else -> 404 to "{}"
            }
        }.also { devicesLeft = ArrayDeque(devices) }
    private var devicesLeft = ArrayDeque<String>()

    /** Runs one owner turn: the model calls spotify with [args]; the isolated owner check answers [asked]. */
    private fun turn(tool: SpotifyTool, args: JsonObject, asked: Boolean = true, words: String = "play my morning run playlist", origin: TurnOrigin = TurnOrigin.OWNER): JsonObject? =
        turnAll(tool, listOf(args), { asked }, words, origin).lastOrNull()
    private fun turnAll(tool: SpotifyTool, calls: List<JsonObject>, asked: (String) -> Boolean, words: String, origin: TurnOrigin = TurnOrigin.OWNER): List<JsonObject> = runBlocking {
        val results = mutableListOf<JsonObject>(); var step = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                if (tools.singleOrNull()?.name == OWNER_ASKED_TOOL) return BrainReply.Calls(buildJsonObject { put("role", "model") },
                    listOf(ToolCall(null, OWNER_ASKED_TOOL, buildJsonObject { put("asked", asked(system)) })))
                turns.last().content["parts"]?.jsonArray?.mapNotNull { it.jsonObject["functionResponse"]?.jsonObject?.get("response")?.jsonObject }?.let { results += it }
                return if (step++ == 0) BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") {
                    calls.forEach { a -> addJsonObject { putJsonObject("functionCall") { put("name", "spotify"); put("args", a) } } } } }, calls.map { ToolCall(null, "spotify", it) })
                else BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "Done.") } } }, "Done.")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sessions = InMemorySessionStoreForTest()
        val id = Agent(sessions, brain, listOf(tool), System::currentTimeMillis, scope).start(words, origin)
        withTimeout(10_000) { while (sessions.load(id)?.status !in setOf(SessionStatus.IDLE, SessionStatus.FAILED)) delay(10) }
        scope.cancel(); results
    }
    private fun play(q: String) = buildJsonObject { put("action", "play"); put("query", q) }
    private fun plays(http: TinyHttp) = synchronized(http.requests) { http.requests.filter { it.path.startsWith("/v1/me/player/play") } }

    /**
     * One session, two owner turns, through the REAL owner-ask check: the first turn makes [first] calls and ends with Misura's [question]
     * (null = a plain answer); the owner's [reply] (typed on Home, or by voice with [spoken] = what the voice said) makes the model call
     * spotify with [call]. The checker stand-in answers only from what it is given: the owner's own "play …" words, or a whole yes to a
     * question in the data that names this call's target. Returns the result of [call].
     */
    private fun exchange(tool: SpotifyTool, question: String?, reply: String, call: JsonObject, first: List<JsonObject> = emptyList(),
                         voice: Boolean = false, spoken: String? = null, opening: String = "find me something for my run"): JsonObject? = runBlocking {
        val results = mutableListOf<JsonObject>(); var step = 0
        val script: List<Pair<String, JsonObject?>> = first.map { "spotify" to it } + ("text" to null) + ("spotify" to call) + ("text" to null)
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                if (tools.singleOrNull()?.name == OWNER_ASKED_TOOL) return BrainReply.Calls(buildJsonObject { put("role", "model") },
                    listOf(ToolCall(null, OWNER_ASKED_TOOL, buildJsonObject { put("asked", checker(system, turns)) })))
                turns.last().content["parts"]?.jsonArray?.mapNotNull { it.jsonObject["functionResponse"]?.jsonObject?.get("response")?.jsonObject }?.let { results += it }
                val (kind, args) = script[step++]
                if (kind == "text") { val line = if (step <= first.size + 1) question ?: "Okay." else "Done."
                    return BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", line) } } }, line) }
                return BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { putJsonObject("functionCall") { put("name", "spotify"); put("args", args!!) } } } },
                    listOf(ToolCall(null, "spotify", args!!)))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sessions = InMemorySessionStoreForTest()
        val agent = Agent(sessions, brain, listOf(tool), System::currentTimeMillis, scope)
        suspend fun settled(id: String) = withTimeout(10_000) { while (sessions.load(id)?.status !in setOf(SessionStatus.IDLE, SessionStatus.FAILED)) delay(10) }
        val id = agent.start(opening, TurnOrigin.OWNER, voice = voice); settled(id)
        val before = results.size
        agent.followUp(id, reply, voice = voice, asked = spoken).join(); settled(id)
        scope.cancel(); results.drop(before).lastOrNull()
    }
    private fun checker(system: String, turns: List<Turn>): Boolean {
        val texts = turns.map { it.content["parts"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content }
        val last = texts.last().trim().lowercase().trimEnd('.', '!')
        if (last.startsWith("play")) return true
        if ("misura_asked" !in system) return false
        val data = texts.getOrNull(texts.size - 2)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return false
        val label = Regex("“(.+?)”").find(data["this_call"]!!.jsonPrimitive.content)?.groupValues?.get(1) ?: return false
        return last in setOf("yes", "yeah", "yes please") && data["misura_asked"]!!.jsonPrimitive.content.contains(label, ignoreCase = true)
    }

    /** 26 Dec: "Should I play …?" "Yes." was refused twice and nothing played. A yes to the question Home showed now plays, once. */
    @Test fun aYesToTheQuestionHomeShowedPlaysOnce() = spotify().use { http ->
        val r = exchange(SpotifyTool(auth(http), { false }, api = http.base), "Should I play Morning Run?", "Yes.", play("morning run"))!!
        assertEquals(r.toString(), "Playing Morning Run on Pixel.", r["playing"]?.jsonPrimitive?.content)
        assertTrue(plays(http).single().body.contains("spotify:playlist:own1"))
    }
    @Test fun aYesToTheQuestionTheVoiceSaidPlaysOnce() = spotify().use { http ->
        val r = exchange(SpotifyTool(auth(http), { false }, api = http.base), "Should I play Morning Run?", "yes", play("morning run"),
            voice = true, spoken = "Want me to put on your Morning Run playlist?")!!
        assertNotNull(r.toString(), r["playing"])
        assertEquals(1, plays(http).size)
    }
    /** A yes the voice made up carries no question: refused as before, whatever the card said. */
    @Test fun aYesTheVoiceMadeUpPlaysNothing() = spotify().use { http ->
        val r = exchange(SpotifyTool(auth(http), { false }, api = http.base), "Should I play Morning Run?", "yes", play("morning run"), voice = true, spoken = null)!!
        assertEquals("owner_not_asked:model_no", errorCode(r))
        assertEquals(emptyList<Any>(), plays(http))
    }
    @Test fun aYesToADifferentThingPlaysNothing() = spotify().use { http ->
        val r = exchange(SpotifyTool(auth(http), { false }, api = http.base), "Should I play Morning Run?", "yes",
            buildJsonObject { put("action", "play"); put("query", "Song"); put("kind", "track") })!!
        assertEquals("owner_not_asked:model_no", errorCode(r))
        assertEquals(emptyList<Any>(), plays(http))
    }
    @Test fun aYesWithNoQuestionPlaysNothing() = spotify().use { http ->
        val r = exchange(SpotifyTool(auth(http), { false }, api = http.base), null, "yes", play("morning run"))!!
        assertEquals("owner_not_asked:model_no", errorCode(r))
        assertEquals(emptyList<Any>(), plays(http))
    }
    /** Two playlists called "Focus": the uri decides, and its label comes from Spotify's own choices, never the model's words (Astra P2). */
    @Test fun aYesToOneOfTwoSameNamedPlaylistsPlaysOnlyThatOne() = spotify().use { http ->
        val focus = play("focus"); val q = "Should I play Focus (by someone, 7 songs)?"
        fun pick(uri: String) = buildJsonObject { put("action", "play"); put("query", "Focus (by someone, 7 songs)"); put("uri", uri) }
        val wrong = exchange(SpotifyTool(auth(http), { false }, api = http.base), q, "yes", pick("spotify:playlist:f1"), first = listOf(focus), opening = "play focus")!!
        assertEquals("owner_not_asked:model_no", errorCode(wrong))
        assertEquals(emptyList<Any>(), plays(http))
        val right = exchange(SpotifyTool(auth(http), { false }, api = http.base), q, "yes", pick("spotify:playlist:f2"), first = listOf(focus), opening = "play focus")!!
        assertNotNull(right.toString(), right["playing"])
        assertTrue(plays(http).single().body.contains("spotify:playlist:f2"))
    }

    @Test fun theOwnersOwnPlaylistPlaysOnTheActiveDevice() = spotify().use { http ->
        val r = turn(SpotifyTool(auth(http), { false }, api = http.base), play("morning run"))!!
        assertEquals("Playing Morning Run on Pixel.", r["playing"]!!.jsonPrimitive.content)
        val p = plays(http).single()
        assertTrue(p.path, p.path.contains("device_id=d1"))
        assertTrue(p.body, p.body.contains("spotify:playlist:own1"))
    }

    /** Phone, 22 Dec: the API found no "Discover Weekly", the hand then played it, and "Not done: Nothing on Spotify matches" replaced "Playing". */
    @Test fun aNoMatchTheHandThenPlayedKeepsTheAnswer() = spotify().use { http ->
        val hand = object : Tool {
            override val spec = ToolSpec("use_app", "test", JsonObject(emptyMap()))
            override val acts = true
            override suspend fun run(args: JsonObject) = buildJsonObject { put("result", "Discover Weekly started playing.") }
            override fun label(args: JsonObject) = "Spotify"
            override fun summary(result: JsonObject): String? = null
        }
        val calls = listOf("spotify" to play("Discover Weekly"), "use_app" to buildJsonObject { put("app", "com.spotify.music"); put("goal", "play Discover Weekly") })
        var step = 0; val results = mutableListOf<JsonObject>()
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                if (tools.singleOrNull()?.name == OWNER_ASKED_TOOL) return BrainReply.Calls(buildJsonObject { put("role", "model") },
                    listOf(ToolCall(null, OWNER_ASKED_TOOL, buildJsonObject { put("asked", true) })))
                turns.last().content["parts"]?.jsonArray?.mapNotNull { it.jsonObject["functionResponse"]?.jsonObject?.get("response")?.jsonObject }?.let { results += it }
                val (name, args) = calls.getOrNull(step++) ?: ("answer" to buildJsonObject { put("line", "Playing Discover Weekly.") })
                return BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { putJsonObject("functionCall") { put("name", name); put("args", args) } } } },
                    listOf(ToolCall(null, name, args)))
            }
        }
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val sessions = InMemorySessionStoreForTest()
            val id = Agent(sessions, brain, listOf(SpotifyTool(auth(http), { false }, api = http.base), hand), System::currentTimeMillis, scope).start("play my discover weekly", TurnOrigin.OWNER)
            withTimeout(10_000) { while (sessions.load(id)?.status !in setOf(SessionStatus.IDLE, SessionStatus.FAILED)) delay(10) }
            scope.cancel()
            assertTrue(results.first().toString(), results.first()["error"]!!.jsonPrimitive.content.startsWith("Nothing on Spotify matches"))
            assertEquals("no_match", errorCode(results.first())) // the trace keeps why, never the words
            assertEquals(Say.Answer("Playing Discover Weekly."), sessions.load(id)!!.say)
        }
    }

    /** Codex P2 (22 Dec): Spotify unreachable was a thrown error that failed the whole turn; it is a Spotify answer like any other. */
    @Test fun spotifyUnreachableIsAnAnswerNotAFailedTurn() = spotify().use { http ->
        val r = turn(SpotifyTool(auth(http), { false }, api = "http://127.0.0.1:1"), play("morning run"))!!
        assertEquals("network", errorCode(r))
    }

    @Test fun aChangeTheOwnerDidNotAskForSendsNothing() = spotify().use { http ->
        val r = turn(SpotifyTool(auth(http), { false }, api = http.base), play("morning run"), asked = false)!!
        assertTrue(r.toString(), r["error"]!!.jsonPrimitive.content.contains("playback change"))
        assertEquals(emptyList<Any>(), plays(http))
        // 26 Dec phone: two refusals in a row and the trace could not say why. Now it does, as one word (never the owner's words).
        assertEquals("owner_not_asked:model_no", errorCode(r))
    }

    @Test fun wordsThatAreNotTheOwnersSayWhyNothingPlayed() = spotify().use { http ->
        val r = turn(SpotifyTool(auth(http), { false }, api = http.base), play("morning run"), origin = TurnOrigin.DEBUG)!!
        assertEquals(emptyList<Any>(), plays(http))
        assertEquals("owner_not_asked:non_owner", errorCode(r))
    }

    @Test fun twoOfTheOwnersPlaylistsWithTheSameNameAreAskedAboutThenTheChosenOnePlaysOnce() = spotify().use { http ->
        val tool = SpotifyTool(auth(http), { false }, api = http.base)
        val r = turn(tool, play("focus"))!!
        val choices = r["choices"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, choices.size); assertNull(r["error"])
        assertEquals(emptyList<Any>(), plays(http))
        // The owner says which (a typed or spoken follow-up): the call comes back with that choice's uri.
        val pick = choices[1]["uri"]!!.jsonPrimitive.content
        val r2 = turn(tool, buildJsonObject { put("action", "play"); put("query", "Focus"); put("uri", pick) }, words = "the second one")!!
        assertNotNull(r2["playing"])
        assertTrue(plays(http).single().body.contains(pick))
    }

    @Test fun aYesToPauseNeverCoversASkipInTheSameTurn() = spotify().use { http ->
        val tool = SpotifyTool(auth(http), { false }, api = http.base)
        val rs = turnAll(tool, listOf(buildJsonObject { put("action", "pause") }, buildJsonObject { put("action", "next") }),
            asked = { "to pause" in it }, words = "pause it")
        assertNotNull(rs.toString(), rs[0]["playing"])
        assertTrue(rs.toString(), rs[1]["error"]!!.jsonPrimitive.content.contains("playback change"))
        assertTrue(http.requests.any { it.path.startsWith("/v1/me/player/pause") })
        assertFalse(http.requests.any { it.path.startsWith("/v1/me/player/next") })
    }

    @Test fun twoPhonesAreAskedAboutThenTheChosenOneIsUsed() = spotify(devices = listOf(TWO_PHONES)).use { http ->
        val tool = SpotifyTool(auth(http), { false }, api = http.base)
        val r = turn(tool, play("morning run"))!!
        val d = r["choices"]!!.jsonArray.map { it.jsonObject["device"]!!.jsonPrimitive.content }
        assertEquals(listOf("d1", "d2"), d)
        turn(tool, buildJsonObject { put("action", "play"); put("query", "morning run"); put("device", "d2") }, words = "on the other phone")
        assertTrue(plays(http).single().path.contains("device_id=d2"))
    }

    @Test fun spotifyBlockedInSettingsDoesNothingAtAll() = spotify().use { http ->
        val r = turn(SpotifyTool(auth(http), { true }, api = http.base, refusal = { "Misura doesn't work with this app" }), buildJsonObject { put("action", "pause") })!!
        assertTrue(r["error"]!!.jsonPrimitive.content.startsWith("Misura doesn't work with this app"))
        assertEquals(emptyList<Any>(), http.requests)
    }

    @Test fun aRefreshThatFailsForAnyOtherReasonKeepsTheLogin() = spotify(onToken = { 500 to "{}" }).use { http ->
        val a = auth(http, expired = true)
        val r = turn(SpotifyTool(a, { false }, api = http.base), play("morning run"))!!
        assertTrue(r["error"]!!.jsonPrimitive.content.contains("try again"))
        assertTrue(a.connected())
    }

    @Test fun spotifyClosedIsOpenedAndPlaysOnceItShowsUp() = spotify(devices = listOf(NONE, NONE, PHONE_IDLE)).use { http ->
        var launched = 0
        val r = turn(SpotifyTool(auth(http), { launched++; true }, api = http.base, pollMs = 10, wakeMs = 2_000), play("morning run"))!!
        assertEquals(1, launched)
        assertEquals("Playing Morning Run on Pixel.", r["playing"]!!.jsonPrimitive.content)
        assertEquals(1, plays(http).size)
    }

    @Test fun pauseNeverOpensSpotify() = spotify(devices = listOf(NONE)).use { http ->
        var launched = 0
        val r = turn(SpotifyTool(auth(http), { launched++; true }, api = http.base), buildJsonObject { put("action", "pause") })!!
        assertEquals(0, launched)
        assertNotNull(r["error"])
    }

    @Test fun anExpiredTokenIsRefreshedKeepingTheRefreshTokenWhenSpotifyOmitsIt() = spotify().use { http ->
        val a = auth(http, expired = true)
        val r = turn(SpotifyTool(a, { false }, api = http.base), play("morning run"))!!
        assertEquals("Playing Morning Run on Pixel.", r["playing"]!!.jsonPrimitive.content)
        assertTrue(http.requests.any { it.path.startsWith("/api/token") && it.body.contains("refresh_token=R1") })
        assertTrue(plays(http).single().headers["authorization"] == "Bearer A2")
        assertTrue(a.connected())
    }

    @Test fun aRefreshSpotifyRefusesDisconnectsAndSaysHowToReconnect() = spotify(onToken = { 400 to """{"error":"invalid_grant"}""" }).use { http ->
        val a = auth(http, expired = true)
        val r = turn(SpotifyTool(a, { false }, api = http.base), play("morning run"))!!
        assertTrue(r["error"]!!.jsonPrimitive.content.contains("Connect it again"))
        assertFalse(a.connected())
    }

    /** Spotify allows only HTTPS or loopback redirects (Personal apps): sign-in returns to a listener on this phone's 127.0.0.1. */
    @Test fun theSignInTakesOnlyItsOwnStateOnTheLoopbackListenerAndConnectsOnce() = spotify().use { http ->
        runBlocking {
            val a = SpotifyAuth(prefs(), cipher, accounts = http.base).apply { clientId = "cid" }
            val statuses = java.util.Collections.synchronizedList(mutableListOf<Int>()); var browser: Thread? = null
            fun get(url: String) = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).run { responseCode.also { disconnect() } }
            val r = a.connect("cid", { page ->
                val u = Uri.parse(page)
                assertEquals("S256", u.getQueryParameter("code_challenge_method"))
                val redirect = u.getQueryParameter("redirect_uri")!!
                assertTrue(redirect, redirect.startsWith("http://127.0.0.1:") && redirect.endsWith(SpotifyAuth.PATH))
                val state = u.getQueryParameter("state")!!
                // The browser (and a stale tab) come back to the listener while connect() waits.
                browser = kotlin.concurrent.thread {
                    // An empty connection (another app, a port scan) never ends the sign-in (Codex).
                    java.net.Socket("127.0.0.1", Uri.parse(redirect).port).close()
                    statuses += get("$redirect?code=c&state=stale")
                    statuses += get("$redirect?code=c&state=$state")
                }
            }, waitMs = 5_000)
            assertTrue(r.exceptionOrNull()?.toString() ?: "", r.isSuccess)
            browser!!.join(5_000)
            assertEquals(listOf(400, 200), statuses.toList())
            assertTrue(a.connected())
            val token = http.requests.single { it.path.startsWith("/api/token") }.body
            assertTrue(token, token.contains("code_verifier=") && token.contains("redirect_uri=http%3A%2F%2F127.0.0.1"))
        }
    }

    /** Leaving Settings mid sign-in closes the listener at once: a new sign-in starts right away, not minutes later (Codex). */
    @Test fun leavingTheSignInFreesItAtOnce() = spotify().use { http ->
        runBlocking {
            val a = SpotifyAuth(prefs(), cipher, accounts = http.base)
            val opened = CompletableDeferred<Unit>()
            val first = launch(Dispatchers.Default) { a.connect("cid", { opened.complete(Unit) }, waitMs = 60_000) }
            withTimeout(5_000) { opened.await() }
            first.cancel()
            withTimeout(3_000) { first.join() }
            var reopened = false
            val again = launch(Dispatchers.Default) { a.connect("cid", { reopened = true }, waitMs = 200) }
            withTimeout(3_000) { again.join() }
            assertTrue(reopened)
        }
    }

    @Test fun thePkceChallengeIsTheS256OfTheVerifier() =
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", SpotifyAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))

    companion object {
        const val PHONE = """{"devices":[{"id":"d1","name":"Pixel","type":"Smartphone","is_active":true,"is_restricted":false}]}"""
        const val PHONE_IDLE = """{"devices":[{"id":"d1","name":"Pixel","type":"Smartphone","is_active":false,"is_restricted":false}]}"""
        const val NONE = """{"devices":[]}"""
        const val TWO_PHONES = """{"devices":[{"id":"d1","name":"Pixel","type":"Smartphone","is_active":false},{"id":"d2","name":"Old phone","type":"Smartphone","is_active":false}]}"""
    }
}

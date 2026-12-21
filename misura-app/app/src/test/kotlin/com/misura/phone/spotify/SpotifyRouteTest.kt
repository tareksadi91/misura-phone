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
                r.path.startsWith("/v1/me/player/play") -> 204 to ""
                r.path.startsWith("/v1/search") -> 200 to """{"tracks":{"items":[{"name":"Song","uri":"spotify:track:t1","artists":[{"name":"Band"}]}]}}"""
                else -> 404 to "{}"
            }
        }.also { devicesLeft = ArrayDeque(devices) }
    private var devicesLeft = ArrayDeque<String>()

    /** Runs one owner turn: the model calls spotify with [args]; the isolated owner check answers [asked]. */
    private fun turn(tool: SpotifyTool, args: JsonObject, asked: Boolean = true, words: String = "play my morning run playlist"): JsonObject? = runBlocking {
        var result: JsonObject? = null; var step = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                if (tools.singleOrNull()?.name == OWNER_ASKED_TOOL) return BrainReply.Calls(buildJsonObject { put("role", "model") },
                    listOf(ToolCall(null, OWNER_ASKED_TOOL, buildJsonObject { put("asked", asked) })))
                turns.last().content["parts"]?.jsonArray?.firstNotNullOfOrNull { it.jsonObject["functionResponse"]?.jsonObject?.get("response")?.jsonObject }?.let { result = it }
                return if (step++ == 0) BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") {
                    addJsonObject { putJsonObject("functionCall") { put("name", "spotify"); put("args", args) } } } }, listOf(ToolCall(null, "spotify", args)))
                else BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "Done.") } } }, "Done.")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sessions = InMemorySessionStoreForTest()
        val id = Agent(sessions, brain, listOf(tool), System::currentTimeMillis, scope).start(words, TurnOrigin.OWNER)
        withTimeout(10_000) { while (sessions.load(id)?.status !in setOf(SessionStatus.IDLE, SessionStatus.FAILED)) delay(10) }
        scope.cancel(); result
    }
    private fun play(q: String) = buildJsonObject { put("action", "play"); put("query", q) }
    private fun plays(http: TinyHttp) = synchronized(http.requests) { http.requests.filter { it.path.startsWith("/v1/me/player/play") } }

    @Test fun theOwnersOwnPlaylistPlaysOnTheActiveDevice() = spotify().use { http ->
        val r = turn(SpotifyTool(auth(http), { false }, api = http.base), play("morning run"))!!
        assertEquals("Playing Morning Run on Pixel.", r["playing"]!!.jsonPrimitive.content)
        val p = plays(http).single()
        assertTrue(p.path, p.path.contains("device_id=d1"))
        assertTrue(p.body, p.body.contains("spotify:playlist:own1"))
    }

    @Test fun aChangeTheOwnerDidNotAskForSendsNothing() = spotify().use { http ->
        val r = turn(SpotifyTool(auth(http), { false }, api = http.base), play("morning run"), asked = false)!!
        assertTrue(r.toString(), r["error"]!!.jsonPrimitive.content.contains("playback change"))
        assertEquals(emptyList<Any>(), plays(http))
    }

    @Test fun twoOfTheOwnersPlaylistsWithTheSameNameAreAskedAboutAndNothingPlays() = spotify().use { http ->
        val r = turn(SpotifyTool(auth(http), { false }, api = http.base), play("focus"))!!
        assertEquals(2, r["choices"]!!.jsonArray.size)
        assertNull(r["error"])
        assertEquals(emptyList<Any>(), plays(http))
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

    @Test fun theSignInAcceptsOnlyTheExactCallbackWithItsStateOnce() = spotify().use { http ->
        runBlocking {
            val a = SpotifyAuth(prefs(), cipher, accounts = http.base).apply { clientId = "cid" }
            val url = Uri.parse(a.authorizeUrl()!!)
            assertEquals("S256", url.getQueryParameter("code_challenge_method"))
            val state = url.getQueryParameter("state")!!
            assertTrue(a.handle(Uri.parse("evil://spotify-auth?code=c&state=$state")).isFailure)
            assertTrue(a.handle(Uri.parse("${SpotifyAuth.REDIRECT}?code=c&state=wrong")).isFailure)
            // The wrong state used the pending login up: a later correct-looking callback finds none.
            assertTrue(a.handle(Uri.parse("${SpotifyAuth.REDIRECT}?code=c&state=$state")).isFailure)
            val again = Uri.parse(a.authorizeUrl()!!).getQueryParameter("state")!!
            assertTrue(a.handle(Uri.parse("${SpotifyAuth.REDIRECT}?code=c&state=$again")).isSuccess)
            assertTrue(a.connected())
            assertTrue(http.requests.single { it.path.startsWith("/api/token") }.body.contains("code_verifier="))
        }
    }

    @Test fun thePkceChallengeIsTheS256OfTheVerifier() =
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", SpotifyAuth.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))

    companion object {
        const val PHONE = """{"devices":[{"id":"d1","name":"Pixel","type":"Smartphone","is_active":true,"is_restricted":false}]}"""
        const val PHONE_IDLE = """{"devices":[{"id":"d1","name":"Pixel","type":"Smartphone","is_active":false,"is_restricted":false}]}"""
        const val NONE = """{"devices":[]}"""
    }
}

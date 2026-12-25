package com.misura.phone.spotify

import android.content.SharedPreferences
import android.net.Uri
import com.misura.phone.brain.http
import com.misura.phone.store.StorageCipher
import com.misura.phone.store.privateString
import com.misura.phone.store.putSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The owner's own Spotify login (owner, 21 Dec: personal use of the Web API, Premium; accepts Spotify's 7 Jan 2027 policy risk).
 * Authorization Code with PKCE, no client secret: the client ID is the owner's own developer app, typed once in Settings.
 * Tokens are only ever stored sealed ([putSecret]); a sign-in is bound to one random state, kept in memory, and used once.
 */
class SpotifyAuth(
    private val prefs: SharedPreferences,
    private val cipher: StorageCipher = StorageCipher.shared,
    private val accounts: String = ACCOUNTS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** [code] = why, as one word for the trace. */
    class NotConnected(why: String, val code: String = "not_connected") : Exception(why)
    private val refreshing = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    var clientId: String?
        get() = prefs.getString(CLIENT_ID, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(v) { prefs.edit().putString(CLIENT_ID, v?.trim()).apply() }

    fun connected(): Boolean = clientId != null && tokens() != null

    private val signingIn = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile private var generation = 0
    fun disconnect() { synchronized(prefs) { generation++; prefs.edit().remove(TOKENS).commit() } }

    /**
     * Sign-in. Spotify allows only HTTPS or loopback redirect URIs (Personal apps, 2026 docs): Misura listens on this phone's own
     * 127.0.0.1 on a free port for the length of one sign-in, opens Spotify's page with [open], and takes the first request that
     * carries this login's state (a stale tab or another app's request gets 400 and changes nothing). With PKCE any port works when
     * the path matches the registered [REDIRECT_HINT]. The verifier never leaves memory; the listener closes after one login or [waitMs].
     */
    suspend fun connect(id: String, open: (String) -> Unit, waitMs: Int = 5 * 60_000): Result<Unit> {
        // One sign-in at a time; a Disconnect meanwhile wins over a late callback; the client ID changes only inside this guard (Codex).
        if (!signingIn.compareAndSet(false, true)) return Result.failure(IllegalStateException("a Spotify sign-in is already open"))
        clientId = id
        val started = generation
        return try { Result.success(listen(open, waitMs, started)) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            // Leaving Settings closes the listener; that socket error is the cancellation, not a failed sign-in (Codex P3).
            catch (e: Exception) { kotlin.coroutines.coroutineContext.ensureActive(); Result.failure(e) }
            finally { signingIn.set(false) }
    }

    private suspend fun listen(open: (String) -> Unit, waitMs: Int, started: Int) {
        val id = clientId ?: error("no client ID")
        val state = random(24); val verifier = random(64)
        val deadline = System.currentTimeMillis() + waitMs
        val server = withContext(Dispatchers.IO) { ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")) }
        val redirect = "http://127.0.0.1:${server.localPort}$PATH"
        val code = try {
            // The browser opens from the caller's own thread (Settings: Main), never by hopping to Main from here (#137's trap).
            open("$accounts/authorize?" + form("client_id" to id, "response_type" to "code", "redirect_uri" to redirect,
                "state" to state, "code_challenge_method" to "S256", "code_challenge" to challenge(verifier), "scope" to SCOPES))
            // Leaving Settings cancels the sign-in: a watcher closes the listener the moment cancellation starts, so a blocked
            // accept() returns at once instead of holding the sign-in for minutes (Codex).
            kotlinx.coroutines.coroutineScope {
            val watcher = launch { try { kotlinx.coroutines.awaitCancellation() } finally { runCatching { server.close() } } }
            try { withContext(Dispatchers.IO) {
                var got: String? = null
                while (got == null) {
                    // One deadline for the whole sign-in, not per request (Codex).
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) error("the Spotify sign-in timed out")
                    server.soTimeout = left.toInt()
                    val c = try { server.accept() }
                        catch (e: java.net.SocketTimeoutException) { error("the Spotify sign-in timed out") }
                    // One slow or broken connection is dropped and the listener goes on: it never ends the sign-in (Codex).
                    val uri = c.use { runCatching { answer(it, state, minOf(5_000L, deadline - System.currentTimeMillis()).coerceAtLeast(1).toInt()) }.getOrNull() } ?: continue
                    uri.getQueryParameter("error")?.let { error("Spotify said: $it") }
                    got = uri.getQueryParameter("code") ?: error("no code from Spotify")
                }
                got!!
            } } finally { watcher.cancel() }
            }
        } finally { runCatching { server.close() } } // closed as soon as the callback is in, before the exchange
        if (generation != started) error("Spotify was disconnected meanwhile")
        token(form("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirect, "client_id" to id, "code_verifier" to verifier), keepRefresh = null)
        if (generation != started) { disconnect(); error("Spotify was disconnected meanwhile") }
    }

    /** One request on the listener: only its first line, capped; this sign-in's state on the exact path gets 200, anything else 400. */
    private fun answer(c: java.net.Socket, state: String, readMs: Int): Uri? {
        c.soTimeout = readMs
        val input = c.getInputStream(); val line = StringBuilder()
        while (line.length < 2048) { val b = input.read(); if (b < 0 || b == '\n'.code) break; if (b != '\r'.code) line.append(b.toChar()) }
        val target = line.split(' ').getOrNull(1) ?: return null
        val uri = Uri.parse("http://127.0.0.1$target")
        val ours = uri.path == PATH && uri.getQueryParameter("state") == state
        val page = if (ours) "Return to Misura to finish connecting Spotify." else "Not this sign-in."
        c.getOutputStream().write("HTTP/1.1 ${if (ours) "200 OK" else "400 Bad Request"}\r\nContent-Type: text/plain; charset=utf-8\r\nConnection: close\r\n\r\n$page".toByteArray())
        return uri.takeIf { ours }
    }

    /** A valid access token, refreshed when it is about to run out; one refresh at a time. */
    suspend fun access(force: Boolean = false): String = refreshing.withLock {
        val t = tokens() ?: throw NotConnected("Spotify isn't connected. Connect it in Settings › Model and keys.")
        if (!force && t.expiresAt - 60_000 > clock()) return@withLock t.access
        val id = clientId ?: throw NotConnected("Spotify isn't connected: no client ID.")
        val (code, text) = http("POST", "$accounts/api/token", mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            form("grant_type" to "refresh_token", "refresh_token" to t.refresh, "client_id" to id))
        // Only Spotify rejecting the login signs out; a dropped network or a rate limit keeps it (Codex, Astra).
        if (code == 400 && "invalid_grant" in text) { synchronized(prefs) { if (tokens()?.refresh == t.refresh) disconnect() }
            throw NotConnected("Spotify signed Misura out. Connect it again in Settings.") }
        if (code != 200) throw NotConnected("Spotify didn't answer the sign-in check ($code); try again in a moment.", "refresh_failed")
        // Stored only if this is still the login the refresh started from: a disconnect or a new sign-in meanwhile wins (Codex).
        store(text, keepRefresh = t.refresh, onlyIfRefresh = t.refresh)
        tokens()?.access ?: throw NotConnected("Spotify was disconnected.")
    }

    private data class Tokens(val access: String, val refresh: String, val expiresAt: Long)
    private fun tokens(): Tokens? = prefs.privateString(TOKENS, cipher)?.let { runCatching {
        val o = json.parseToJsonElement(it).jsonObject
        Tokens(o["access"]!!.jsonPrimitive.content, o["refresh"]!!.jsonPrimitive.content, o["expiresAt"]!!.jsonPrimitive.longOrNull!!)
    }.getOrNull() }

    /** Spotify may omit a new refresh token on refresh: the old one is kept. Nothing is stored unless it can be sealed. */
    private suspend fun token(body: String, keepRefresh: String?) {
        val (code, text) = http("POST", "$accounts/api/token", mapOf("Content-Type" to "application/x-www-form-urlencoded"), body)
        check(code == 200) { "token request failed ($code)" }
        store(text, keepRefresh, onlyIfRefresh = null)
    }

    private fun store(text: String, keepRefresh: String?, onlyIfRefresh: String?) {
        val o = json.parseToJsonElement(text).jsonObject
        val access = o["access_token"]!!.jsonPrimitive.content
        val refresh = o["refresh_token"]?.jsonPrimitive?.content ?: keepRefresh ?: error("no refresh token")
        val expires = clock() + (o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600) * 1000
        synchronized(prefs) {
            if (onlyIfRefresh != null && tokens()?.refresh != onlyIfRefresh) return
            check(prefs.putSecret(TOKENS, buildJsonObject { put("access", access); put("refresh", refresh); put("expiresAt", expires) }.toString(), cipher)) { "could not store the login securely" }
        }
    }

    companion object {
        const val ACCOUNTS = "https://accounts.spotify.com"
        const val PATH = "/spotify-callback"
        /** What the owner registers as the Redirect URI. With PKCE Spotify accepts any loopback port when the path matches. */
        const val REDIRECT_HINT = "http://127.0.0.1:8888$PATH"
        const val SCOPES = "user-read-playback-state user-modify-playback-state playlist-read-private playlist-read-collaborative"
        private const val CLIENT_ID = "spotify_client_id"
        private const val TOKENS = "spotify_tokens"
        private val rng = SecureRandom()
        private const val URL_SAFE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        internal fun random(n: Int) = String(CharArray(n) { URL_SAFE[rng.nextInt(URL_SAFE.length)] })
        internal fun challenge(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        internal fun form(vararg p: Pair<String, String>) = p.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
    }
}

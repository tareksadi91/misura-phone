package com.misura.phone.spotify

import android.content.SharedPreferences
import android.net.Uri
import com.misura.phone.brain.http
import com.misura.phone.store.StorageCipher
import com.misura.phone.store.privateString
import com.misura.phone.store.putSecret
import kotlinx.coroutines.sync.Mutex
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
 * Tokens and the pending login are only ever stored sealed ([putSecret]); a login is bound to one random state and used once.
 */
class SpotifyAuth(
    private val prefs: SharedPreferences,
    private val cipher: StorageCipher = StorageCipher.shared,
    private val accounts: String = ACCOUNTS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    class NotConnected(why: String) : Exception(why)
    private val refreshing = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    var clientId: String?
        get() = prefs.getString(CLIENT_ID, null)?.trim()?.takeIf { it.isNotEmpty() }
        set(v) { prefs.edit().putString(CLIENT_ID, v?.trim()).apply() }

    fun connected(): Boolean = clientId != null && tokens() != null

    fun disconnect() { synchronized(prefs) { prefs.edit().remove(TOKENS).remove(PENDING).commit() } }

    /** The page the owner signs in on; null without a client ID or when the login can't be stored sealed. */
    fun authorizeUrl(): String? {
        val id = clientId ?: return null
        val state = random(24); val verifier = random(64)
        if (!prefs.putSecret(PENDING, buildJsonObject { put("state", state); put("verifier", verifier) }.toString(), cipher)) return null
        return "$accounts/authorize?" + form(
            "client_id" to id, "response_type" to "code", "redirect_uri" to REDIRECT, "state" to state,
            "code_challenge_method" to "S256", "code_challenge" to challenge(verifier), "scope" to SCOPES,
        )
    }

    /** The redirect back from Spotify. Only the exact callback with the pending state counts; the pending login is used up first. */
    suspend fun handle(uri: Uri): Result<Unit> = runCatching {
        require(uri.scheme == SCHEME && uri.host == HOST) { "not the Spotify callback" }
        // The state is checked before the pending login is used up, in one step: a stale browser tab never burns the current login,
        // and two callbacks can't both take it (Codex).
        val pending = synchronized(prefs) {
            val p = prefs.privateString(PENDING, cipher)?.let { json.parseToJsonElement(it).jsonObject } ?: error("no login in progress")
            require(uri.getQueryParameter("state") == p["state"]?.jsonPrimitive?.content) { "the login did not match" }
            prefs.edit().remove(PENDING).commit(); p
        }
        uri.getQueryParameter("error")?.let { error("Spotify said: $it") }
        val code = uri.getQueryParameter("code") ?: error("no code from Spotify")
        val id = clientId ?: error("no client ID")
        token(form("grant_type" to "authorization_code", "code" to code, "redirect_uri" to REDIRECT, "client_id" to id,
            "code_verifier" to pending["verifier"]!!.jsonPrimitive.content), keepRefresh = null)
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
        if (code != 200) throw NotConnected("Spotify didn't answer the sign-in check ($code); try again in a moment.")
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
        const val SCHEME = "com.misura.phone"
        const val HOST = "spotify-auth"
        /** Register exactly this as the Redirect URI in the Spotify developer app. */
        const val REDIRECT = "$SCHEME://$HOST"
        const val SCOPES = "user-read-playback-state user-modify-playback-state playlist-read-private playlist-read-collaborative"
        private const val CLIENT_ID = "spotify_client_id"
        private const val TOKENS = "spotify_tokens"
        private const val PENDING = "spotify_pending"
        private val rng = SecureRandom()
        private const val URL_SAFE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        internal fun random(n: Int) = String(CharArray(n) { URL_SAFE[rng.nextInt(URL_SAFE.length)] })
        internal fun challenge(verifier: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        internal fun form(vararg p: Pair<String, String>) = p.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
    }
}

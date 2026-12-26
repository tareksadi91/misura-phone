package com.misura.phone.spotify

import com.misura.core.agent.Tool
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.schema
import com.misura.phone.brain.http
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URLEncoder

/**
 * Spotify through its Web API, for the owner's own account (owner, 21 Dec): plays a playlist, track, album or artist by name and
 * controls playback in about a second, where the hand took 11-36 s. Every change needs the owner's own words ([ownerRequest]);
 * "now" is a read. Only offered while connected. One package: removing it touches the tool list, a settings row and nothing else.
 */
class SpotifyTool(
    private val auth: SpotifyAuth,
    /** Opens Spotify on this phone (access rules apply); true when it started. Only play and resume may wake it. */
    private val launch: suspend () -> Boolean,
    /** Why Misura may not work with Spotify now (the owner blocked it in Settings), or null. Checked for every action (Codex). */
    private val refusal: () -> String? = { null },
    private val api: String = API,
    private val pollMs: Long = 500,
    private val wakeMs: Long = 6_000,
) : Tool {
    override val spec = ToolSpec("spotify",
        "The owner's own Spotify account. action = play (query = what to play, kind = playlist | track | album | artist; " +
            "default playlist: the owner's own playlists first), pause, resume, next, previous, or now (what is playing). " +
            "When the result lists choices, ask the owner which one, then call the same action again with that choice's uri (or device). " +
            // 26 Dec phone: "play" on one of five found items came here by title, was refused twice, and never played; the hand plays a find in ~6 s.
            "Something use_app found in this conversation (an item with an id) plays with use_app item = its id and goal = \"play\", never here by its title.",
        schema("action" to "string", "query" to "string", "kind" to "string", "uri" to "string", "device" to "string"))
    override val app = "com.spotify.music"
    override val acts = true
    override val ownerRequest = true
    override val ownerSubject = "on Spotify"
    override val ownerRefusal = "not done: the owner did not ask for this playback change in their own words"
    // Each action needs its own ask: a "pause" never covers a skip or a play in the same turn (Codex P1). Code's own verbs, never the query.
    override fun ownerAction(args: JsonObject) = when (args.str("action")) { "play" -> "play something"; "pause" -> "pause"; "resume" -> "resume playback";
        "next" -> "skip to the next track"; "previous" -> "go back a track"; else -> null }
    /** The choices this tool returned (uri or device id → Spotify's own label): what a yes to "Play X?" is matched against, never the model's words. */
    // ponytail: in memory; after a restart a picked uri has no label, so only the owner's own words count (today's behaviour).
    private val offered = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun ownerTarget(args: JsonObject): String? {
        val action = ownerAction(args) ?: return null
        val what = when {
            args.str("action") != "play" -> action
            args.str("uri") != null -> args.str("uri")!!.let { uri -> offered[uri]?.let { "play “$it” ($uri)" } } ?: return null
            else -> "play “${args.str("query")?.trim().orEmpty()}” (${args.str("kind") ?: "playlist"})"
        }
        val on = args.str("device")?.let { offered[it] ?: return null }
        return if (on == null) what else "$what on $on"
    }
    override fun label(args: JsonObject) = when (args.str("action")) { "play" -> "Playing on Spotify"; "now" -> "Checking Spotify"; else -> "Spotify" }
    override fun summary(result: JsonObject) = (result["playing"] as? JsonPrimitive)?.content

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun run(args: JsonObject): JsonObject = refusal()?.let { err("$it.", "blocked") } ?: try {
        when (val action = args.str("action")) {
            "now" -> now()
            "play" -> play(args.str("query")?.trim().orEmpty(), args.str("kind") ?: "playlist", args.str("uri"), args.str("device"))
            "pause" -> control("PUT", "/v1/me/player/pause", wake = false, args.str("device"))
            "resume" -> control("PUT", "/v1/me/player/play", wake = true, args.str("device"))
            "next" -> control("POST", "/v1/me/player/next", wake = false, args.str("device"))
            "previous" -> control("POST", "/v1/me/player/previous", wake = false, args.str("device"))
            else -> err("action must be play, pause, resume, next, previous or now (got ${action ?: "none"})", "bad_args")
        }
    } catch (e: SpotifyAuth.NotConnected) { err(e.message ?: "Spotify isn't connected.", e.code) }
      // A dropped network or a timeout is a Spotify answer like any other, never a failed turn (Codex P2).
      catch (e: java.io.IOException) { err("Spotify couldn't be reached; try again in a moment.", "network") }
      catch (e: Refused) { err(e.message!!, e.code) }
      catch (e: Ask) { offered.putAll(e.choices); buildJsonObject {
          put("choices", buildJsonArray { e.choices.forEach { (id, label) -> add(buildJsonObject { put(e.field, id); put("label", label) }) } })
          put("ask", "Several fit: ask the owner which one, then call again with that choice's ${e.field}.") } }

    private class Refused(why: String, val code: String) : Exception(why)
    /** Several things fit: the owner picks one, and the call comes back with its id ([uri] or [device]). */
    private class Ask(val field: String, val choices: List<Pair<String, String>>) : Exception()
    /** [code] = why, as one word for the trace (never the line's words). */
    private fun err(line: String, code: String) = buildJsonObject { put("error", line); put(com.misura.core.agent.ERROR_CODE, code) }

    private suspend fun now(): JsonObject {
        val body = ok(call("GET", "/v1/me/player"))
        if (body.isBlank()) return buildJsonObject { put("playing", "Nothing is playing on Spotify.") }
        val o = json.parseToJsonElement(body).jsonObject
        val item = o["item"] as? JsonObject ?: return buildJsonObject { put("playing", "Nothing is playing on Spotify.") }
        val on = (o["is_playing"] as? JsonPrimitive)?.booleanOrNull == true
        return buildJsonObject { put("playing", "${if (on) "Playing" else "Paused"}: ${describe(item)}"); put("device", (o["device"] as? JsonObject)?.str("name").orEmpty()) }
    }

    private suspend fun play(query: String, kind: String, chosen: String?, deviceId: String?): JsonObject {
        val pick = if (chosen != null) {
            if (!URI.matches(chosen)) return err("uri must be a spotify:playlist|track|album|artist: id from a choice", "bad_args")
            Found(chosen, query.ifEmpty { "your pick" })
        } else {
            if (query.isEmpty()) return err("play needs query: what to play", "bad_args")
            if (kind !in KINDS) return err("kind must be playlist, track, album or artist", "bad_args")
            (if (kind == "playlist") ownPlaylist(query) ?: search(query, kind) else search(query, kind))
                ?: return err("Nothing on Spotify matches \"${query.take(60)}\".", "no_match")
        }
        val (uri, name) = pick
        val device = device(wake = true, deviceId)
        val body = if (uri.startsWith("spotify:track:")) buildJsonObject { put("uris", buildJsonArray { add(JsonPrimitive(uri)) }) }
            else buildJsonObject { put("context_uri", uri) }
        ok(call("PUT", "/v1/me/player/play?device_id=${enc(device.id)}", body.toString()))
        return buildJsonObject { put("playing", "Playing $name on ${device.name}.") }
    }

    private suspend fun control(method: String, path: String, wake: Boolean, deviceId: String?): JsonObject {
        val device = device(wake, deviceId)
        ok(call(method, "$path?device_id=${enc(device.id)}", if (method == "PUT") "{}" else null))
        return buildJsonObject { put("playing", "Done on ${device.name}.") }
    }

    private data class Found(val uri: String, val name: String)

    /** The owner's playlists (theirs before followed ones), whole name first, then the start of a name; ties are asked about. */
    private suspend fun ownPlaylist(query: String): Found? {
        val me = json.parseToJsonElement(ok(call("GET", "/v1/me"))).jsonObject.str("id")
        val all = mutableListOf<JsonObject>()
        for (page in 0 until 4) {
            val o = json.parseToJsonElement(ok(call("GET", "/v1/me/playlists?limit=50&offset=${page * 50}"))).jsonObject
            val items = (o["items"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            all += items
            if (o["next"] == null || o["next"] is kotlinx.serialization.json.JsonNull || items.isEmpty()) break
        }
        val q = norm(query)
        fun owned(p: JsonObject) = (p["owner"] as? JsonObject)?.str("id") == me
        for (match in listOf<(String) -> Boolean>({ it == q }, { it.startsWith(q) })) {
            val hits = all.filter { match(norm(it.str("name").orEmpty())) }.sortedByDescending(::owned)
            if (hits.isEmpty()) continue
            val best = hits.filter { owned(it) == owned(hits.first()) }
            if (best.size == 1) return Found(best[0].str("uri")!!, best[0].str("name")!!)
            // Feb 2026: Spotify renamed the playlist's tracks to items (Astra); either count is read.
            throw Ask("uri", best.take(5).map { p -> p.str("uri")!! to "${p.str("name")} (by ${(p["owner"] as? JsonObject)?.str("display_name") ?: "someone"}, ${(((p["items"] ?: p["tracks"]) as? JsonObject)?.get("total") as? JsonPrimitive)?.intOrNull ?: 0} songs)" })
        }
        return null
    }

    private suspend fun search(query: String, kind: String): Found? {
        val o = json.parseToJsonElement(ok(call("GET", "/v1/search?type=$kind&limit=1&q=${enc(query)}"))).jsonObject
        val first = ((o["${kind}s"] as? JsonObject)?.get("items") as? JsonArray)?.firstOrNull { it is JsonObject } as? JsonObject ?: return null
        return Found(first.str("uri")!!, describe(first))
    }

    private data class Device(val id: String, val name: String)

    /** The active device; else the one phone; several phones are asked about. Spotify closed: only play/resume wake it here. */
    private suspend fun device(wake: Boolean, chosen: String? = null): Device {
        suspend fun list() = (json.parseToJsonElement(ok(call("GET", "/v1/me/player/devices"))).jsonObject["devices"] as? JsonArray).orEmpty()
            .mapNotNull { it as? JsonObject }.filter { (it["is_restricted"] as? JsonPrimitive)?.booleanOrNull != true && it.str("id") != null }
        fun choose(ds: List<JsonObject>): Device? {
            chosen?.let { id -> return ds.firstOrNull { it.str("id") == id }?.let { Device(id, it.str("name")!!) } ?: throw Refused("That device isn't available on Spotify now.", "no_device") }
            ds.firstOrNull { (it["is_active"] as? JsonPrimitive)?.booleanOrNull == true }?.let { return Device(it.str("id")!!, it.str("name")!!) }
            val phones = ds.filter { it.str("type") == "Smartphone" }
            if (phones.size > 1) throw Ask("device", phones.map { it.str("id")!! to it.str("name")!! })
            return phones.singleOrNull()?.let { Device(it.str("id")!!, it.str("name")!!) }
        }
        choose(list())?.let { return it }
        if (!wake) throw Refused("Nothing is playing on Spotify right now.", "nothing_playing")
        if (!launch()) throw Refused("Spotify couldn't be opened on this phone.", "open_failed")
        val until = System.currentTimeMillis() + wakeMs
        while (System.currentTimeMillis() < until) { delay(pollMs); choose(list())?.let { return it } }
        throw Refused("Spotify opened but didn't show up as a device in time; try again in a moment.", "wake_timeout")
    }

    /** One call with the owner's token; a 401 refreshes once and tries again. */
    private suspend fun call(method: String, path: String, body: String? = null): Pair<Int, String> {
        suspend fun once(token: String) = http(method, api + path, buildMap { put("Authorization", "Bearer $token"); if (body != null) put("Content-Type", "application/json") }, body)
        val first = once(auth.access())
        return if (first.first == 401) once(auth.access(force = true)) else first
    }

    private fun ok(r: Pair<Int, String>): String = when {
        r.first in 200..299 -> r.second
        r.first == 403 && "PREMIUM_REQUIRED" in r.second -> throw Refused("Spotify Premium is needed for this.", "premium_required")
        // Spotify's guidance for Personal apps: name the likely causes of a 403.
        r.first == 403 -> throw Refused("Spotify refused (403): the account may not be on the app's User Management list, the app owner may lack Premium, or a permission is missing (reconnect in Settings).", "forbidden")
        r.first == 429 && "QUOTA_EXCEEDED" in r.second -> throw Refused("This Spotify app's request quota is used up for now.", "quota")
        r.first == 404 -> throw Refused("Spotify has no device to play on right now.", "no_device")
        r.first == 429 -> throw Refused("Spotify asked to slow down; try again in a moment.", "rate_limited")
        else -> throw Refused("Spotify answered ${r.first}.", "http_${r.first}")
    }

    private fun describe(o: JsonObject): String {
        val by = (o["artists"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("name") }?.take(2)?.joinToString()
        return o.str("name").orEmpty() + (by?.takeIf { it.isNotEmpty() }?.let { " by $it" } ?: "")
    }

    companion object {
        const val API = "https://api.spotify.com"
        private val KINDS = setOf("playlist", "track", "album", "artist")
        private val URI = Regex("spotify:(playlist|track|album|artist):[A-Za-z0-9]+")
        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        internal fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() || it.isWhitespace() }.trim().replace(Regex("\\s+"), " ")
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}

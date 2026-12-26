package com.misura.phone.media

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import com.misura.core.agent.Tool
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.schema
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Playback controls for whatever app is playing (Spotify, podcasts, YouTube Music…), through Android's media sessions: no account, no
 * hand, about instant (Astra, 21 Dec: layer 1 of power-ups-note.md). It reads the sessions through the notification access Misura already
 * has. It can't start an app that isn't playing or pick something by name: that stays use_app's job. Changes need the owner's own words.
 */
class MediaTool(
    /** The phone's media sessions Misura may touch; throws [SecurityException] while Misura has no notification access. */
    private val players: () -> List<Player>,
    /** Why Misura may not work with a named app (App control), or null: the same refusal other tools give. */
    private val refusal: (String) -> String? = { null },
) : Tool {
    /** One app's media session, as the tool needs it (Android's MediaController in production, a fake in tests). */
    interface Player {
        val pkg: String
        val playing: Boolean
        val title: String?
        val artist: String?
        fun play(); fun pause(); fun next(); fun previous()
    }

    override val spec = ToolSpec("media",
        "Control what is already playing or paused in any app on this phone (music, podcasts, audiobooks), instantly: action = pause, " +
            "resume, next, previous, or now (what is playing and in which app). It can't start an app that isn't playing or find something " +
            "by name: use use_app for that. app = the package name whenever the owner names an app (\"pause Spotify\"); leave it out otherwise.",
        schema("action" to "string", "app" to "string", required = listOf("action")))
    override val acts = true
    override val ownerRequest = true
    override val ownerSubject = "playback"
    override val ownerRefusal = "not done: the owner did not ask for this playback change in their own words"
    // Each action needs its own ask: a "pause" never covers a skip in the same turn. Code's own verbs.
    override fun ownerAction(args: JsonObject) = when (args.str("action")) {
        "pause" -> "pause"; "resume" -> "resume playback"; "next" -> "skip to the next track"; "previous" -> "go back a track"; else -> null }
    override fun ownerTarget(args: JsonObject) = ownerAction(args)?.let { "$it “${args.str("app") ?: "whatever is playing"}”" }
    override fun label(args: JsonObject) = when (args.str("action")) {
        "now" -> "Checking what's playing"; "pause" -> "Pausing"; "resume" -> "Resuming"; "next" -> "Next track"; "previous" -> "Previous track"; else -> "Media" }
    override fun summary(result: JsonObject) = (result["playing"] as? JsonPrimitive)?.content
    override fun appFor(args: JsonObject) = args.str("app")

    override suspend fun run(args: JsonObject): JsonObject {
        val action = args.str("action")
        args.str("app")?.let { app -> refusal(app)?.let { return err("$it.", "blocked") } }
        val all = try { players() } catch (_: SecurityException) { return err("Misura can't see what plays without notification access (Settings › Phone access).", "no_access") }
        val p = args.str("app")?.let { app -> all.firstOrNull { it.pkg == app } ?: return err("Nothing from that app is playing or paused.", "nothing_playing") }
            // The one playing now, else the most recent one (Android lists sessions by priority).
            ?: all.firstOrNull { it.playing } ?: all.firstOrNull()
            ?: return err("Nothing is playing or paused on this phone.", "nothing_playing")
        when (action) {
            "now" -> {}
            "pause" -> p.pause()
            "resume" -> p.play()
            "next" -> p.next()
            "previous" -> p.previous()
            else -> return err("action must be pause, resume, next, previous or now", "bad_args")
        }
        val what = listOfNotNull(p.title, p.artist).joinToString(" · ").ifEmpty { "something" }
        return buildJsonObject {
            put("app", p.pkg)
            put("playing", what)
            // A change reports the command sent, not a state: the session can lag, and a skip in a paused queue stays paused (Codex P2).
            if (action == "now") put("state", if (p.playing) "playing" else "paused") else put("sent", action)
        }
    }

    /** [code] = why, as one word for the trace (never the line's words). */
    private fun err(e: String, code: String) = buildJsonObject { put("error", e); put(com.misura.core.agent.ERROR_CODE, code) }
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }

    companion object {
        /** The phone's media sessions, read through Misura's notification listener; apps Misura may not touch are left out. */
        fun sessions(ctx: Context, listener: ComponentName, allowed: (String) -> Boolean): () -> List<Player> = {
            ctx.getSystemService(MediaSessionManager::class.java)?.getActiveSessions(listener).orEmpty()
                .filter { allowed(it.packageName) }.map(::adapt)
        }

        private fun adapt(c: MediaController) = object : Player {
            override val pkg: String = c.packageName
            override val playing get() = c.playbackState?.state == PlaybackState.STATE_PLAYING
            override val title get() = c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            override val artist get() = c.metadata?.let { it.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: it.getString(MediaMetadata.METADATA_KEY_ALBUM) }
            override fun play() = c.transportControls.play()
            override fun pause() = c.transportControls.pause()
            override fun next() = c.transportControls.skipToNext()
            override fun previous() = c.transportControls.skipToPrevious()
        }
    }
}

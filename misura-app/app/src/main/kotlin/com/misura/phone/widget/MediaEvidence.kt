package com.misura.phone.widget

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import com.misura.core.widget.MediaTally
import com.misura.core.widget.accountingDay
import androidx.core.graphics.drawable.toBitmap
import com.misura.phone.store.StorageCipher
import com.misura.phone.store.privateString
import com.misura.phone.store.putSecret
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId

private val tallyJson = Json { ignoreUnknownKeys = true }

/**
 * Listened time per app (spec §4). Only closed time is kept: every app's days in one sealed preference value (fail closed; no package name
 * in a plain key, never a title). An open playing interval lives in this object's memory only, so a process death mid-playback loses that
 * interval instead of counting up to whenever Misura runs again (review round 1); the watcher starts a new one when it sees playback.
 */
class MediaTallies(ctx: Context, private val cipher: StorageCipher = StorageCipher.shared) {
    private val prefs = ctx.applicationContext.getSharedPreferences("media-tally", Context.MODE_PRIVATE)
    private val live = HashMap<String, Long>()
    private val codec = kotlinx.serialization.builtins.MapSerializer(kotlinx.serialization.serializer<String>(), MediaTally.serializer())

    private fun stored(): Map<String, MediaTally> =
        prefs.privateString(KEY, cipher)?.let { runCatching { tallyJson.decodeFromString(codec, it) }.getOrNull() }.orEmpty()

    fun get(pkg: String): MediaTally = synchronized(prefs) { (stored()[pkg] ?: MediaTally()).copy(since = live[pkg]) }

    /** True when the tally changed. Closed time is written only when it changed; a failed sealed write keeps the old value. */
    fun update(pkg: String, f: (MediaTally) -> MediaTally): Boolean = synchronized(prefs) {
        val all = stored()
        val old = (all[pkg] ?: MediaTally()).copy(since = live[pkg]); val next = f(old)
        if (next == old) return@synchronized false
        if (next.since != null) live[pkg] = next.since!! else live.remove(pkg)
        if (next.days != old.days) prefs.putSecret(KEY, tallyJson.encodeToString(codec, all + (pkg to next.copy(since = null))), cipher)
        true
    }

    fun forget(pkg: String) = synchronized(prefs) {
        live.remove(pkg)
        val all = stored()
        if (pkg in all) prefs.putSecret(KEY, tallyJson.encodeToString(codec, all - pkg), cipher)
        Unit
    }

    fun open(): Set<String> = synchronized(prefs) { live.keys.toSet() }

    fun playedToday(pkg: String, now: Long, zone: ZoneId): Long = get(pkg).playedOn(accountingDay(now, zone), now, zone)

    private companion object { const val KEY = "tallies" }
}

/**
 * The last cover each app gave its media session (the image the system player shows), kept in app-private files so the tile has it
 * before today's first play. One sealed file per app (fail closed), named by a hash of the package; scaled down.
 */
class CoverArt(ctx: Context, private val cipher: StorageCipher = StorageCipher.shared) {
    private val dir = File(ctx.applicationContext.filesDir, "widget-art")
    private val last = HashMap<String, Bitmap>()

    fun file(pkg: String): File = File(dir, MessageDigest.getInstance("SHA-256").digest(pkg.toByteArray()).joinToString("") { "%02x".format(it) }.take(24) + ".jpg")

    fun load(pkg: String): Bitmap? = file(pkg).takeIf { it.exists() }?.let { f ->
        runCatching { cipher.decrypt(f.readBytes())?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
    }

    /** Keeps [art] for [pkg] unless it is the same picture as last time; true when a new one was written. Call off the main thread. */
    fun keep(pkg: String, art: Bitmap): Boolean {
        synchronized(last) { if (last[pkg]?.let { it.sameAs(art) } == true) return false; last[pkg] = art }
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(art.width, art.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(art, (art.width * scale).toInt().coerceAtLeast(1), (art.height * scale).toInt().coerceAtLeast(1), true) else art
        val jpeg = java.io.ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        val sealed = cipher.encryptStrict(jpeg) ?: return false
        return runCatching {
            dir.mkdirs()
            val tmp = File(dir, file(pkg).name + ".tmp")
            tmp.writeBytes(sealed)
            check(tmp.renameTo(file(pkg)))
        }.isSuccess
    }

    fun forget(pkg: String) { synchronized(last) { last.remove(pkg) }; file(pkg).delete() }

    private companion object { const val MAX_SIDE = 720 }
}

/**
 * Counts listened time from the phone's media sessions (spec §4), through the notification access Misura already has
 * (`getActiveSessions` with the listener component). Callbacks report state changes only: a playing interval opens when any session of
 * the app plays and closes at the next change; Home reads an open interval up to now (no polling). Only apps a habit watches are
 * counted ([wanted]), while the last cover of every app that plays is kept (so a first widget's pick card and tile have it at once); a disconnect closes open intervals, so time is counted again from the reconnect (accepted limit).
 */
class MediaWatcher(
    private val ctx: Context, private val tallies: MediaTallies, private val art: CoverArt, private val wanted: () -> Set<String>,
    private val clock: () -> Long = System::currentTimeMillis, private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val onChange: () -> Unit = {}, private val io: (() -> Unit) -> Unit = { Thread(it).start() },
) {
    private val main = Handler(Looper.getMainLooper())
    private val watched = HashMap<MediaController, MediaController.Callback>()
    private var manager: MediaSessionManager? = null
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> main.post { track(list.orEmpty()) } }

    /** On the listener's connect: reads what already plays, then follows changes. */
    fun connect(listener: ComponentName) = main.post {
        if (manager != null) return@post
        val m = ctx.getSystemService(MediaSessionManager::class.java) ?: return@post
        runCatching {
            m.addOnActiveSessionsChangedListener(sessions, listener, main)
            manager = m
            track(m.getActiveSessions(listener))
        }
    }

    fun disconnect() = main.post {
        runCatching { manager?.removeOnActiveSessionsChangedListener(sessions) }
        manager = null
        watched.forEach { (c, cb) -> c.unregisterCallback(cb) }; watched.clear()
        val now = clock()
        if (tallies.open().fold(false) { any, pkg -> tallies.update(pkg) { it.stopped(now, zone()) } || any }) onChange()
    }

    /** Re-reads every watched app now (Home's refresh, a habit added): opens an interval for what already plays, closes stale ones. */
    fun refresh() = main.post { evaluate(wanted() + tallies.open()) }

    private fun track(list: List<MediaController>) {
        val tokens = list.map { it.sessionToken }.toSet()
        watched.keys.filter { it.sessionToken !in tokens }.forEach { watched.remove(it)?.let(it::unregisterCallback) }
        list.filter { c -> watched.keys.none { it.sessionToken == c.sessionToken } }.forEach { c ->
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = evaluate(setOf(c.packageName))
                override fun onMetadataChanged(metadata: MediaMetadata?) = keepArt(c)
                override fun onSessionDestroyed() { watched.remove(c)?.let(c::unregisterCallback); evaluate(setOf(c.packageName)) }
            }
            c.registerCallback(cb, main); watched[c] = cb
            keepArt(c)
        }
        evaluate(wanted() + tallies.open())
    }

    private fun evaluate(pkgs: Set<String>) {
        val want = wanted(); val now = clock(); val z = zone()
        val changed = pkgs.filter { it in want || it in tallies.open() }.fold(false) { any, pkg ->
            val playing = watched.keys.any { it.packageName == pkg && it.playbackState?.state == PlaybackState.STATE_PLAYING } && pkg in want
            tallies.update(pkg) { t -> (if (playing) t.playing(now) else t.stopped(now, z)).pruned(accountingDay(now, z)) } || any
        }
        if (changed) onChange()
    }

    private fun keepArt(c: MediaController) {
        val pkg = c.packageName
        val m = c.metadata
        val bmp = m?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: notificationArt(pkg)
        if (bmp != null) io { if (art.keep(pkg, bmp)) main.post(onChange) }
    }

    /** The media notification's large icon, when the session itself has no cover. */
    private fun notificationArt(pkg: String): Bitmap? = com.misura.phone.notify.MisuraListener.instance?.liveFrom(pkg)
        ?.firstOrNull { it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) }
        ?.notification?.getLargeIcon()?.loadDrawable(ctx)?.let { d -> runCatching { d.toBitmap() }.getOrNull() }
}

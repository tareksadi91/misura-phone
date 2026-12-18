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
import com.misura.core.widget.Evidence
import com.misura.core.widget.ItemTally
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
 * Played time per item per app (spec §4, finish rule 18 Dec). Only closed time is kept: every app's items in one sealed preference value
 * (fail closed; no package name in a plain key; items only as hashes, never a title). The open playing interval (which item, since when)
 * lives in this object's memory only, so a process death mid-playback loses that interval instead of counting up to whenever Misura runs
 * again (review round 1); the watcher starts a new one when it sees playback.
 */
class MediaTallies(ctx: Context, private val cipher: StorageCipher = StorageCipher.shared) {
    private val prefs = ctx.applicationContext.getSharedPreferences("media-tally", Context.MODE_PRIVATE)
    /** The open interval per app, whole (item, since, length so far): it never depends on what the store holds. */
    private val live = HashMap<String, Triple<String, Long, Long?>>()
    private val codec = kotlinx.serialization.builtins.MapSerializer(kotlinx.serialization.serializer<String>(), ItemTally.serializer())

    private fun stored(): Map<String, ItemTally> =
        prefs.privateString(KEY, cipher)?.let { runCatching { tallyJson.decodeFromString(codec, it) }.getOrNull() }.orEmpty()

    private fun withLive(pkg: String, t: ItemTally) =
        live[pkg]?.let { (item, since, ms) -> t.copy(current = item, since = since, currentMs = ms) } ?: t.copy(current = null, since = null, currentMs = null)

    fun get(pkg: String): ItemTally = synchronized(prefs) { withLive(pkg, stored()[pkg] ?: ItemTally()) }

    /** True when the tally changed. Closed time is written only when it changed; a failed sealed write keeps the old value. */
    fun update(pkg: String, f: (ItemTally) -> ItemTally): Boolean = synchronized(prefs) {
        val all = stored()
        val old = withLive(pkg, all[pkg] ?: ItemTally()); val next = f(old)
        if (next == old) return@synchronized false
        val c = next.current; val s = next.since
        if (c != null && s != null) live[pkg] = Triple(c, s, next.currentMs) else live.remove(pkg)
        // Only closed time is stored; a failed sealed write loses that closed time, never the open interval's own facts.
        val closed = next.copy(current = null, since = null, currentMs = null)
        if (closed != old.copy(current = null, since = null, currentMs = null)) prefs.putSecret(KEY, tallyJson.encodeToString(codec, all + (pkg to closed)), cipher)
        true
    }

    fun forget(pkg: String) = synchronized(prefs) {
        live.remove(pkg)
        val all = stored()
        if (pkg in all) prefs.putSecret(KEY, tallyJson.encodeToString(codec, all - pkg), cipher)
        Unit
    }

    fun open(): Set<String> = synchronized(prefs) { live.keys.toSet() }

    /** What today's playback of [pkg] says (finished, or the current/last item's progress). */
    fun evidence(pkg: String, now: Long, zone: ZoneId): Evidence = get(pkg).today(accountingDay(now, zone), now, zone)

    private companion object { const val KEY = "tallies" }
}

/**
 * The item a session is playing, as a key that never holds a title: a hash of its media id, else of its title (never the length, so an
 * item whose length arrives late keeps one key); null without metadata. With its length in ms when the session gives one.
 */
internal fun itemOf(c: MediaController): Pair<String, Long?>? {
    val m = c.metadata ?: return null
    val duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION).takeIf { it > 0 }
    val id = m.getString(MediaMetadata.METADATA_KEY_MEDIA_ID)?.takeIf { it.isNotEmpty() }
    val title = m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: m.description?.title?.toString()
    val basis = id?.let { "id:$it" } ?: title?.let { "t:$it" } ?: return null
    return MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) }.take(16) to duration
}

/**
 * The last cover each app gave its media session (the image the system player shows), kept in app-private files so a widget's tile and
 * pick card have it before today's first play. One sealed file per app (fail closed), named by a hash of the package, scaled down and
 * cropped to the largest rectangle that is opaque all through (a cut-out shape, or a picture with a transparent block, then fills the
 * tile edge to edge: the tile's surface never shows through a hole in it; phone 18 Dec). A bounded cache: the [MAX_COVERS] most recently written, plus every app in [keepAlways] (the apps
 * of kept widgets), whatever its age.
 */
class CoverArt(ctx: Context, private val cipher: StorageCipher = StorageCipher.shared, private val keepAlways: () -> Set<String> = { emptySet() }) {
    private val dir = File(ctx.applicationContext.filesDir, "widget-art")
    private val last = HashMap<String, Bitmap>()

    private fun name(pkg: String) = MessageDigest.getInstance("SHA-256").digest(pkg.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
    fun file(pkg: String): File = File(dir, name(pkg) + ".img")

    fun load(pkg: String): Bitmap? = file(pkg).takeIf { it.exists() }?.let { f ->
        runCatching { cipher.decrypt(f.readBytes())?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
    }

    /** Keeps [art] for [pkg] unless it is the same picture as last time; true when a new one was written. Call off the main thread. */
    fun keep(pkg: String, art: Bitmap): Boolean {
        synchronized(last) { if (last[pkg]?.let { it.sameAs(art) } == true) return false; last[pkg] = art }
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(art.width, art.height))
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(art, (art.width * scale).toInt().coerceAtLeast(1), (art.height * scale).toInt().coerceAtLeast(1), true) else art
        val small = opaqueRect(scaled)?.let { r -> if (r.width() == scaled.width && r.height() == scaled.height) scaled else Bitmap.createBitmap(scaled, r.left, r.top, r.width(), r.height()) } ?: return false
        val bytes = java.io.ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.WEBP_LOSSY, 85, it) }.toByteArray()
        val sealed = cipher.encryptStrict(bytes) ?: return false
        return runCatching {
            dir.mkdirs()
            File(dir, name(pkg) + ".jpg").delete() // the earlier format (no transparency)
            val tmp = File(dir, file(pkg).name + ".tmp")
            tmp.writeBytes(sealed)
            check(tmp.renameTo(file(pkg)))
            prune()
        }.isSuccess
    }

    fun forget(pkg: String) { synchronized(last) { last.remove(pkg) }; file(pkg).delete() }

    /** The oldest covers beyond [MAX_COVERS] go, except those of kept widgets' apps. */
    private fun prune() {
        val kept = keepAlways().map { file(it).name }.toSet()
        dir.listFiles { f -> f.name.endsWith(".img") }.orEmpty().filter { it.name !in kept }
            .sortedByDescending { it.lastModified() }.drop(MAX_COVERS).forEach { it.delete() }
    }

    companion object {
        private const val MAX_SIDE = 720
        const val MAX_COVERS = 20

        /**
         * The largest rectangle whose every pixel is (nearly) opaque, by area (the maximal rectangle under each row's histogram of opaque
         * runs); the whole picture when it has no alpha; null when nothing in it is opaque.
         */
        fun opaqueRect(b: Bitmap): android.graphics.Rect? {
            if (!b.hasAlpha()) return android.graphics.Rect(0, 0, b.width, b.height)
            val w = b.width
            val run = IntArray(w)
            val row = IntArray(w)
            var best: android.graphics.Rect? = null; var bestArea = 0
            val stack = IntArray(w + 1)
            for (y in 0 until b.height) {
                b.getPixels(row, 0, w, 0, y, w, 1)
                for (x in 0 until w) run[x] = if ((row[x] ushr 24) >= OPAQUE) run[x] + 1 else 0
                var top = 0
                for (x in 0..w) {
                    val h = if (x == w) 0 else run[x]
                    while (top > 0 && run[stack[top - 1]] >= h) {
                        val height = run[stack[--top]]
                        val left = if (top == 0) 0 else stack[top - 1] + 1
                        val area = height * (x - left)
                        if (area > bestArea) { bestArea = area; best = android.graphics.Rect(left, y - height + 1, x, y + 1) }
                    }
                    stack[top++] = x
                }
            }
            return best
        }

        /** Alpha at or above which a cover pixel counts as opaque (an anti-aliased rim is not). */
        private const val OPAQUE = 0xF0
    }
}

/**
 * Counts played time per item from the phone's media sessions (spec §4), through the notification access Misura already has
 * (`getActiveSessions` with the listener component). Callbacks report changes only: a playing interval opens when a session of the app
 * plays an item and closes at the next change (a pause, a stop, or another item); Home reads an open interval up to now (no polling). Only apps a habit watches are
 * counted ([wanted]), while the last cover of every app that plays is kept (so a first widget's pick card and tile have it at once); a disconnect closes open intervals, so time is counted again from the reconnect (accepted limit).
 */
class MediaWatcher(
    private val ctx: Context, private val tallies: MediaTallies, private val art: CoverArt, private val wanted: () -> Set<String>,
    private val clock: () -> Long = System::currentTimeMillis, private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val onChange: () -> Unit = {}, private val io: (() -> Unit) -> Unit = { Thread(it).start() },
    /** Misura's own blocks (notification access and protected apps): a blocked app's session is never read, cover or time. */
    private val allowed: (String) -> Boolean = { p -> com.misura.phone.notify.NotificationAccess(ctx).allows(p) && com.misura.phone.access.AppAccess.allows(p) },
) {
    private val main = Handler(Looper.getMainLooper())
    private val watched = HashMap<MediaController, MediaController.Callback>()
    private var manager: MediaSessionManager? = null
    // Delivered on [main] (the handler it is registered with): handled right there, never posted again, and only while connected, so a
    // session list that arrives as the listener goes can't reopen playback after the disconnect (Codex P2).
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> if (manager != null) track(list.orEmpty()) }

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
                // A callback already queued when its registration was retired (a disconnect, the session gone) does nothing.
                private fun live() = watched[c] === this
                override fun onPlaybackStateChanged(state: PlaybackState?) { if (live()) evaluate(setOf(c.packageName)) }
                // Another item while playing: the old item's interval closes and the new one's opens (time is split between them).
                override fun onMetadataChanged(metadata: MediaMetadata?) { if (live()) { keepArt(c); evaluate(setOf(c.packageName)) } }
                override fun onSessionDestroyed() { if (live()) { watched.remove(c)?.let(c::unregisterCallback); evaluate(setOf(c.packageName)) } }
            }
            c.registerCallback(cb, main); watched[c] = cb
            keepArt(c)
        }
        evaluate(wanted() + tallies.open())
    }

    private fun evaluate(pkgs: Set<String>) {
        val want = wanted(); val now = clock(); val z = zone()
        val changed = pkgs.filter { it in want || it in tallies.open() }.fold(false) { any, pkg ->
            val player = watched.keys.firstOrNull { it.packageName == pkg && it.playbackState?.state == PlaybackState.STATE_PLAYING }?.takeIf { pkg in want && allowed(pkg) }
            // A playing session without metadata still counts as playing something (an unnamed item, no length: it can't tick by itself).
            val item = player?.let { itemOf(it) ?: ("unknown" to null) }
            tallies.update(pkg) { t -> (if (item != null) t.playing(item.first, item.second, now, z) else t.stopped(now, z)).pruned(accountingDay(now, z)) } || any
        }
        if (changed) onChange()
    }

    private fun keepArt(c: MediaController) {
        val pkg = c.packageName
        if (!allowed(pkg)) return
        val m = c.metadata
        val bmp = m?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: notificationArt(pkg)
        if (bmp != null) io { if (art.keep(pkg, bmp)) main.post(onChange) }
    }

    /** The media notification's large icon, when the session itself has no cover. */
    private fun notificationArt(pkg: String): Bitmap? = com.misura.phone.notify.MisuraListener.instance?.liveFrom(pkg)
        ?.firstOrNull { it.notification.extras.containsKey(Notification.EXTRA_MEDIA_SESSION) }
        ?.notification?.getLargeIcon()?.loadDrawable(ctx)?.let { d -> runCatching { d.toBitmap() }.getOrNull() }
}

package com.misura.phone.widget

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.misura.core.shortcut.Target
import com.misura.core.widget.DoneRule
import com.misura.core.widget.HabitSpec
import com.misura.core.widget.HabitWindow
import com.misura.phone.notify.MisuraListener
import com.misura.phone.store.MisuraDb
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaController
import org.robolectric.shadow.api.Shadow
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.crypto.KeyGenerator

/**
 * The habit's done route as production takes it: the real listener connects → [MediaWatcher] reads the scripted media session (initial
 * state, then state changes) → [MediaTallies] → [Widgets.current] records done in the encrypted Room store → how the habit stands today.
 * Synthetic app and session; no title is ever stored.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HabitMediaRouteTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("Europe/Berlin")
    private val t0 = ZonedDateTime.of(2026, 12, 18, 7, 30, 0, 0, zone).toInstant().toEpochMilli()
    private val min = 60_000L
    private val app = "com.example.audio"
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ key }, { })
    private var clock = t0
    private lateinit var db: MisuraDb
    private lateinit var widgets: Widgets
    private lateinit var watcher: MediaWatcher
    private lateinit var controller: MediaController
    private val spec = HabitSpec(title = "Daily practice", target = Target.App(app), window = HabitWindow("04:00", "12:00"), done = DoneRule(finish = true))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, MisuraDb::class.java).allowMainThreadQueries().build()
        widgets = Widgets(RoomWidgetStore(db, cipher), MediaTallies(ctx, cipher), CoverArt(ctx, cipher))
        watcher = MediaWatcher(ctx, widgets.tallies, widgets.art, widgets::wanted, { clock }, { zone }, onChange = { widgets.evidenceChanged() }, io = { it() })
        widgets.watcher = watcher
        val listener = ComponentName(ctx, MisuraListener::class.java)
        MisuraListener.onConnection = { up -> if (up) watcher.connect(listener) else watcher.disconnect() }
        controller = MediaController(ctx, MediaSession(ctx, "test").sessionToken)
        shadow().setPackageName(app)
        item("Session A", 10)
        runBlocking { assertEquals(null, widgets.keep(spec, "habit1", t0) { true }); widgets.current(t0, zone) }
    }
    @After fun tearDown() { MisuraListener.onConnection = null; db.close() }

    private fun shadow(): ShadowMediaController = Shadow.extract(controller)
    private fun state(s: Int) = PlaybackState.Builder().setState(s, 0, 1f).build()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun connect(playing: Boolean) {
        shadow().setPlaybackState(state(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED))
        shadowOf(ctx.getSystemService(MediaSessionManager::class.java)).addController(controller)
        Robolectric.buildService(MisuraListener::class.java).create().get().onListenerConnected(); idle()
    }
    private fun change(s: Int, at: Long) { clock = at; shadow().setPlaybackState(state(s)); shadow().executeOnPlaybackStateChanged(state(s)); idle() }
    private fun now(at: Long) = runBlocking { widgets.current(at, zone).single() }
    /** The session's item: its title and length (as the app's metadata gives them); a change while connected goes through the callback. */
    private fun item(title: String, minutes: Int?, at: Long? = null) {
        val meta = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).apply { minutes?.let { putLong(MediaMetadata.METADATA_KEY_DURATION, it * min) } }.build()
        shadow().setMetadata(meta)
        if (at != null) { clock = at; shadow().executeOnMetadataChanged(meta); idle() }
    }

    @Test fun aSessionPlayedToTheEndAcrossPausesTicksTheHabit() {
        connect(playing = true) // already playing when the listener connects: counted from now
        change(PlaybackState.STATE_PAUSED, t0 + 4 * min)
        now(t0 + 5 * min).let { assertFalse(it.today.done); assertEquals(4 * min, it.evidence.playedMs); assertEquals(10 * min, it.evidence.durationMs) }
        change(PlaybackState.STATE_PLAYING, t0 + 10 * min)
        change(PlaybackState.STATE_STOPPED, t0 + 17 * min)
        val h = now(t0 + 20 * min)
        assertTrue(h.today.done)
        assertTrue(ctx.getSharedPreferences("media-tally", Context.MODE_PRIVATE).all.values.all { (it as String).startsWith(StorageCipher.PREFIX) })
        assertEquals(t0 + 15 * min, h.today.mark!!.at) // the moment it reached 90 % (9 of 10 min), not when Misura looked
        // Kept: the store has today's mark (encrypted), so it stays done after the tally is gone.
        assertTrue(runBlocking { db.dao().widgets() }.single().json.startsWith(StorageCipher.PREFIX))
        assertEquals(11, runBlocking { widgets.store.all() }.single().done.single().minutes)
    }

    @Test fun anOpenIntervalCountsAtRefresh() {
        connect(playing = true)
        assertFalse(now(t0 + 8 * min).today.done)
        assertTrue(now(t0 + 9 * min).today.done)
    }

    // 18 Dec (finish rule): only playing time counts. A seek to the end after two minutes is two minutes of ten.
    @Test fun seekingToTheEndDoesNotTick() {
        connect(playing = true)
        clock = t0 + 2 * min
        val end = PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 10 * min, 1f).build()
        shadow().setPlaybackState(end); shadow().executeOnPlaybackStateChanged(end); idle()
        change(PlaybackState.STATE_STOPPED, t0 + 2 * min + 5_000)
        assertFalse(now(t0 + 30 * min).today.done)
    }

    @Test fun halfYesterdayAndHalfTodayDoesNotTick() {
        clock = t0 - 10 * 3_600_000L // 21:30 the evening before
        connect(playing = true)
        change(PlaybackState.STATE_PAUSED, clock + 5 * min)
        change(PlaybackState.STATE_PLAYING, t0)
        change(PlaybackState.STATE_PAUSED, t0 + 5 * min)
        assertFalse(now(t0 + 10 * min).today.done)
    }

    @Test fun switchingItemsWhilePlayingSplitsTheTime() {
        connect(playing = true)
        item("Session B", 20, at = t0 + 6 * min) // A got 6 of 10 minutes; B starts
        change(PlaybackState.STATE_PAUSED, t0 + 12 * min)
        now(t0 + 13 * min).let { assertFalse(it.today.done); assertEquals(6 * min, it.evidence.playedMs); assertEquals(20 * min, it.evidence.durationMs) }
        item("Session A", 10, at = t0 + 14 * min)
        change(PlaybackState.STATE_PLAYING, t0 + 14 * min)
        assertTrue(now(t0 + 17 * min).today.done) // A: 6 + 3 = 9 of 10
    }

    @Test fun anItemWithoutALengthCannotTickItself() {
        item("Live", null)
        connect(playing = true)
        now(t0 + 60 * min).let { assertFalse(it.today.done); assertTrue(it.evidence.played); assertEquals(null, it.evidence.durationMs) }
    }

    @Test fun aMinutesWidgetFromBeforeIsMigratedToFinish() {
        val old = """{"id":"old1","spec":{"kind":"habit","title":"Old practice","target":{"type":"app","pkg":"$app"},"window":{"from":"04:00","until":"12:00"},""" +
            """"done":{"media":{"minutes":10}},"whenDone":"tick","size":"medium"},"enabled":true,"hiddenUntil":0,"done":[],"createdAt":0}"""
        runBlocking { db.dao().upsertWidget(com.misura.phone.store.WidgetRow("old1", cipher.encryptStrict(old)!!)) }
        val kept = runBlocking { widgets.store.all() }.single { it.id == "old1" }
        assertTrue(kept.spec.done.finish)
        connect(playing = true)
        assertTrue(runBlocking { widgets.current(t0 + 9 * min, zone) }.single { it.record.id == "old1" }.today.done)
    }

    @Test fun pausedAtConnectCountsNothingUntilItPlays() {
        connect(playing = false)
        assertEquals(0L, now(t0 + 30 * min).evidence.playedMs)
        change(PlaybackState.STATE_PLAYING, t0 + 30 * min)
        assertEquals(5 * min, now(t0 + 35 * min).evidence.playedMs)
    }

    @Test fun anotherAppDoesNotCount() {
        shadow().setPackageName("com.example.other")
        connect(playing = true)
        assertEquals(0L, now(t0 + 30 * min).evidence.playedMs)
    }

    @Test fun aDisconnectClosesTheIntervalUntilTheReconnect() {
        connect(playing = true)
        clock = t0 + 3 * min
        MisuraListener.instance!!.onListenerDisconnected(); idle()
        assertEquals(3 * min, now(t0 + 30 * min).evidence.playedMs)
    }

    @Test fun theCoverIsKeptFromTheSession() {
        connect(playing = true)
        val art = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff336699.toInt()) }
        val meta = MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, art).build()
        shadow().setMetadata(meta); shadow().executeOnMetadataChanged(meta); idle()
        assertTrue(widgets.art.file(app).readBytes().decodeToString(0, StorageCipher.PREFIX.length) == StorageCipher.PREFIX) // sealed on disk
        assertEquals(40, widgets.art.load(app)!!.width)
    }

    // Review round 1 (Codex P2): an open interval lives in memory only. A process death mid-playback loses it, never invents time.
    @Test fun aProcessDeathMidPlaybackInventsNoTime() {
        connect(playing = true)
        clock = t0 + 2 * min
        // The process dies (no state change, no disconnect): a new process has a new tally object over the same storage.
        val reborn = Widgets(RoomWidgetStore(db, cipher), MediaTallies(ctx, cipher), CoverArt(ctx, cipher))
        val h = runBlocking { reborn.current(t0 + 30 * min, zone).single() }
        assertEquals(0L, h.evidence.playedMs)
        assertFalse(h.today.done)
    }

    // Review round 1 (Codex P2): which apps were listened to is not readable from the preference file's keys.
    @Test fun noPackageNameInPlainPreferenceKeys() {
        connect(playing = true)
        change(PlaybackState.STATE_PAUSED, t0 + 4 * min)
        val prefs = ctx.getSharedPreferences("media-tally", Context.MODE_PRIVATE).all
        assertTrue(prefs.isNotEmpty())
        assertTrue(prefs.keys.none { app in it })
        assertTrue(prefs.values.all { (it as String).startsWith(StorageCipher.PREFIX) && app !in it })
        assertEquals(4 * min, now(t0 + 5 * min).evidence.playedMs)
    }

    // Review round 1 (Codex P2): switching a habit on (Settings writes the store) starts watching its app at once, without Home.
    @Test fun aHabitSwitchedOnIsWatchedWithoutHome() {
        runBlocking { widgets.store.update("habit1") { it.copy(enabled = false) }; widgets.current(t0, zone) }
        connect(playing = true)
        clock = t0 + 1 * min
        runBlocking { widgets.store.update("habit1") { it.copy(enabled = true) } } // what the Settings switch does
        val until = System.currentTimeMillis() + 5_000
        while (app !in widgets.wanted() && System.currentTimeMillis() < until) Thread.sleep(10)
        idle()
        assertEquals(7 * min, now(t0 + 8 * min).evidence.playedMs)
    }

    // Phone round (task 71): the cover of any app that plays is kept, so a first widget's pick card and tile have it at once.
    @Test fun theCoverOfAnAppNoHabitWatchesIsKeptToo() {
        shadow().setPackageName("com.example.other")
        connect(playing = true)
        val art = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff993366.toInt()) }
        val meta = MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, art).build()
        shadow().setMetadata(meta); shadow().executeOnMetadataChanged(meta); idle()
        assertEquals(40, widgets.art.load("com.example.other")!!.width)
        assertEquals(0L, now(t0 + 30 * min).evidence.playedMs) // its listened time is still not counted
    }

    // Round 3 (Codex P1): an app the owner blocked in Misura is never read, its cover included.
    @Test fun aBlockedAppsCoverIsNeverKept() {
        shadow().setPackageName("com.example.other")
        com.misura.phone.notify.NotificationAccess(ctx).setBlocked("com.example.other", true)
        try {
            connect(playing = true)
            val art = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff993366.toInt()) }
            val meta = MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, art).build()
            shadow().setMetadata(meta); shadow().executeOnMetadataChanged(meta); idle()
            assertEquals(null, widgets.art.load("com.example.other"))
        } finally { com.misura.phone.notify.NotificationAccess(ctx).setBlocked("com.example.other", false) }
    }

    private fun meta(title: String, minutes: Int?, id: String? = null) = MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
        .apply { id?.let { putString(MediaMetadata.METADATA_KEY_MEDIA_ID, it) }; minutes?.let { putLong(MediaMetadata.METADATA_KEY_DURATION, it * min) } }.build()
    private fun metaChange(m: MediaMetadata, at: Long) { clock = at; shadow().setMetadata(m); shadow().executeOnMetadataChanged(m); idle() }

    // Finish rule review (Codex P1): a sealed write that fails never leaves the open interval pointing at nothing (it crashed on the next callback).
    @Test fun aFailedWriteNeverBreaksTheOpenInterval() {
        val broken = StorageCipher({ throw IllegalStateException("no key") }, { })
        val w = Widgets(RoomWidgetStore(db, cipher), MediaTallies(ctx, broken), CoverArt(ctx, cipher))
        runBlocking { w.current(t0, zone) }
        val m = MediaWatcher(ctx, w.tallies, w.art, w::wanted, { clock }, { zone }, io = { it() })
        MisuraListener.onConnection = { up -> if (up) m.connect(ComponentName(ctx, MisuraListener::class.java)) else m.disconnect() }
        connect(playing = true)
        change(PlaybackState.STATE_PAUSED, t0 + 1 * min) // closes: the sealed write fails
        change(PlaybackState.STATE_PLAYING, t0 + 2 * min)
        metaChange(meta("Session A", 10), t0 + 3 * min) // the same item again while open: no crash
        assertFalse(runBlocking { w.current(t0 + 4 * min, zone) }.single().today.done)
    }

    // Finish rule review (Codex P2): without a media id, a length that arrives during play keeps one item (the title is the key).
    @Test fun aLengthArrivingDuringPlayKeepsOneItemAndTicks() {
        item("Session A", null)
        connect(playing = true)
        metaChange(meta("Session A", 10), t0 + 2 * min)
        change(PlaybackState.STATE_PAUSED, t0 + 10 * min)
        assertTrue(now(t0 + 11 * min).today.done)
    }

    // Finish rule review (Codex P2): with a media id, a length that arrives after the time was played still ticks it.
    @Test fun aLengthArrivingAfterThePlayStillTicks() {
        shadow().setMetadata(meta("Session A", null, id = "rec-1"))
        connect(playing = true)
        change(PlaybackState.STATE_PAUSED, t0 + 9 * min + 30_000)
        metaChange(meta("Session A", 10, id = "rec-1"), t0 + 10 * min)
        change(PlaybackState.STATE_PLAYING, t0 + 11 * min)
        change(PlaybackState.STATE_PAUSED, t0 + 11 * min + 1_000)
        assertTrue(now(t0 + 12 * min).today.done)
    }

    // Finish rule review (test gap): the player appears after the listener connected.
    @Test fun aPlayerThatAppearsAfterTheConnectIsCounted() {
        Robolectric.buildService(MisuraListener::class.java).create().get().onListenerConnected(); idle()
        shadow().setPlaybackState(state(PlaybackState.STATE_PLAYING))
        shadowOf(ctx.getSystemService(MediaSessionManager::class.java)).addController(controller); idle()
        assertTrue(now(t0 + 9 * min).today.done)
    }

    // Finish rule review (Codex P2): a session list that arrives as the listener goes can't reopen playback after the disconnect.
    @Test fun aSessionListAtTheDisconnectCannotReopenPlayback() {
        Robolectric.buildService(MisuraListener::class.java).create().get().onListenerConnected(); idle()
        shadow().setPlaybackState(state(PlaybackState.STATE_PLAYING))
        val main = android.os.Handler(Looper.getMainLooper())
        main.post { shadowOf(ctx.getSystemService(MediaSessionManager::class.java)).addController(controller) } // the list arrives first…
        MisuraListener.instance!!.onListenerDisconnected() // …and the disconnect is queued right behind it
        idle()
        assertEquals(emptySet<String>(), widgets.tallies.open())
        assertEquals(0L, now(t0 + 30 * min).evidence.playedMs)
    }

    // Finish rule review (test gap): a finish is saved with Home closed, through the graph's own wiring (no Widgets.current() here).
    @Test fun aFinishIsSavedWithHomeClosed() {
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val m = MediaWatcher(ctx, widgets.tallies, widgets.art, widgets::wanted, { clock }, { zone }, onChange = { widgets.recordEvidence(scope, { clock }, { zone }) }, io = { it() })
        MisuraListener.onConnection = { up -> if (up) m.connect(ComponentName(ctx, MisuraListener::class.java)) else m.disconnect() }
        connect(playing = true)
        change(PlaybackState.STATE_PAUSED, t0 + 10 * min)
        val until = System.currentTimeMillis() + 5_000
        while (runBlocking { widgets.store.all() }.single().done.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(t0 + 9 * min, runBlocking { widgets.store.all() }.single().done.single().at)
    }
}

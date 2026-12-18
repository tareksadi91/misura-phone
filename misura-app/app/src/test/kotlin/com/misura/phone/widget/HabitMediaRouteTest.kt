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
import com.misura.core.widget.MediaRule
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
    private val spec = HabitSpec(title = "Daily practice", target = Target.App(app), window = HabitWindow("04:00", "12:00"), done = DoneRule(media = MediaRule(10)))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, MisuraDb::class.java).allowMainThreadQueries().build()
        widgets = Widgets(RoomWidgetStore(db, cipher), MediaTallies(ctx, cipher), CoverArt(ctx, cipher))
        watcher = MediaWatcher(ctx, widgets.tallies, widgets.art, widgets::wanted, { clock }, { zone }, onChange = { widgets.evidenceChanged() }, io = { it() })
        widgets.watcher = watcher
        val listener = ComponentName(ctx, MisuraListener::class.java)
        MisuraListener.onConnection = { up -> if (up) watcher.connect(listener) else watcher.disconnect() }
        controller = MediaController(ctx, MediaSession(ctx, "test").sessionToken)
        shadow().setPackageName(app)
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

    @Test fun pausesAndSessionsAddUpAndTheHabitTicksItself() {
        connect(playing = true) // already playing when the listener connects: counted from now
        change(PlaybackState.STATE_PAUSED, t0 + 4 * min)
        assertFalse(now(t0 + 5 * min).today.done)
        change(PlaybackState.STATE_PLAYING, t0 + 10 * min)
        change(PlaybackState.STATE_STOPPED, t0 + 17 * min)
        val h = now(t0 + 20 * min)
        assertTrue(h.today.done)
        assertEquals(11 * min, h.playedMs)
        assertTrue(ctx.getSharedPreferences("media-tally", Context.MODE_PRIVATE).all.values.all { (it as String).startsWith(StorageCipher.PREFIX) })
        assertEquals(t0 + 20 * min, h.today.mark!!.at)
        // Kept: the store has today's mark (encrypted), so it stays done after the tally is gone.
        assertTrue(runBlocking { db.dao().widgets() }.single().json.startsWith(StorageCipher.PREFIX))
        assertTrue(runBlocking { widgets.store.all() }.single().done.single().minutes == 11)
    }

    @Test fun anOpenIntervalCountsAtRefresh() {
        connect(playing = true)
        assertFalse(now(t0 + 9 * min).today.done)
        assertTrue(now(t0 + 10 * min).today.done)
    }

    @Test fun pausedAtConnectCountsNothingUntilItPlays() {
        connect(playing = false)
        assertEquals(0L, now(t0 + 30 * min).playedMs)
        change(PlaybackState.STATE_PLAYING, t0 + 30 * min)
        assertEquals(5 * min, now(t0 + 35 * min).playedMs)
    }

    @Test fun anotherAppDoesNotCount() {
        shadow().setPackageName("com.example.other")
        connect(playing = true)
        assertEquals(0L, now(t0 + 30 * min).playedMs)
    }

    @Test fun aDisconnectClosesTheIntervalUntilTheReconnect() {
        connect(playing = true)
        clock = t0 + 3 * min
        MisuraListener.instance!!.onListenerDisconnected(); idle()
        assertEquals(3 * min, now(t0 + 30 * min).playedMs)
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
        assertEquals(0L, h.playedMs)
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
        assertEquals(4 * min, now(t0 + 5 * min).playedMs)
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
        assertEquals(10 * min, now(t0 + 11 * min).playedMs)
    }

    // Phone round (task 71): the cover of any app that plays is kept, so a first widget's pick card and tile have it at once.
    @Test fun theCoverOfAnAppNoHabitWatchesIsKeptToo() {
        shadow().setPackageName("com.example.other")
        connect(playing = true)
        val art = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff993366.toInt()) }
        val meta = MediaMetadata.Builder().putBitmap(MediaMetadata.METADATA_KEY_ART, art).build()
        shadow().setMetadata(meta); shadow().executeOnMetadataChanged(meta); idle()
        assertEquals(40, widgets.art.load("com.example.other")!!.width)
        assertEquals(0L, now(t0 + 30 * min).playedMs) // its listened time is still not counted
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
}

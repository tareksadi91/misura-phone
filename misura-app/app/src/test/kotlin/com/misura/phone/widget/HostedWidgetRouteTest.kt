package com.misura.phone.widget

import android.app.Application
import android.content.Context
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.misura.core.shortcut.Target
import com.misura.core.widget.AfterEvent
import com.misura.core.widget.Candidate
import com.misura.core.widget.CandidateKind
import com.misura.core.widget.DoneRule
import com.misura.core.widget.HabitRecord
import com.misura.core.widget.HabitSpec
import com.misura.core.widget.HabitWindow
import com.misura.core.widget.Size
import com.misura.core.widget.WhenDone
import com.misura.core.widget.appEvent
import com.misura.core.widget.slotHolder
import com.misura.phone.store.MisuraDb
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

/** The gym tile's done route (23 Dec): Freeletics' hosted widget updates → its read → the tile leaves Home's slot only when the app says done. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HostedWidgetRouteTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(h: Int, m: Int, d: Int = 23) = ZonedDateTime.of(2026, 12, d, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ key }, { })
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val fl = "com.freeletics.lite"
    private var now = 0L
    private lateinit var db: MisuraDb
    private lateinit var seen: SeenEvents
    private lateinit var widgets: Widgets
    private lateinit var hosted: HostedWidgets

    private val meditation = HabitSpec(title = "Daily Meditation", target = Target.App("com.example.audio"), window = HabitWindow("04:00", "17:00"), done = DoneRule(tap = true))
    private val workout = HabitSpec(title = "Training Day", target = Target.App(fl), window = HabitWindow("04:00", "04:00"),
        done = DoneRule(widget = true), whenDone = WhenDone.HIDE, after = AfterEvent("com.urbansportsclub", "check_in"))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, MisuraDb::class.java).allowMainThreadQueries().build()
        seen = SeenEvents(ctx, cipher)
        widgets = Widgets(RoomWidgetStore(db, cipher), MediaTallies(ctx, cipher), CoverArt(ctx, cipher), seen)
        hosted = HostedWidgets(ctx, widgets.art, cipher, clock = { now }) { }
        widgets.hosted = hosted
        runBlocking {
            widgets.store.put(HabitRecord("a-med", meditation, createdAt = at(4, 0)))
            widgets.store.put(HabitRecord("gym", workout, createdAt = at(4, 0)))
        }
        hosted.visible(true, setOf(fl))
    }
    private fun checkIn(t: Long) = seen.seen(appEvent("com.urbansportsclub", "check_in")!!, t)
    @After fun tearDown() = db.close()

    private fun slot(t: Long) = runBlocking { widgets.current(t, zone) }.filter { it.today.shows }
        .map { Candidate(it.record.id, CandidateKind.HABIT, it.today.urgency, it.today.done, mapOf(Size.MEDIUM to 100f), true) }
        .let(::slotHolder)?.id

    /** The widget [shows] these texts after an update at [t]; [fromApp] false = Android's own placeholder (no views from the app yet). */
    private fun update(t: Long, vararg shows: String, fromApp: Boolean = true) {
        now = t
        val v = LinearLayout(ctx).apply { shows.forEach { addView(TextView(ctx).apply { text = it }) } }
        hosted.updated(fl, if (fromApp) RemoteViews(ctx.packageName, android.R.layout.simple_list_item_1) else null, v)
    }

    @Test fun androidsPlaceholderIsNotTheAppSayingNotDone() {
        checkIn(at(15, 55))
        // Phone, 23 Dec: a fresh bind first shows Android's "Couldn't add widget.", then Freeletics' cached "Well done" from earlier today.
        update(at(16, 0), "Couldn't add widget.", fromApp = false)
        update(at(16, 0), "Well done", "1 of 3 sessions")
        assertEquals("gym", slot(at(16, 1))) // that workout was before the check-in: the tile stays
    }

    @Test fun itLeavesWhenTheAppTurnsDoneAfterTheCheckIn() {
        checkIn(at(15, 55))
        update(at(16, 0), "Today's workout", "Burpees")
        assertEquals("gym", slot(at(16, 1)))
        assertEquals("Today's workout · Burpees", hosted.line(fl))
        update(at(16, 40), "Well done", "1 of 3 sessions")
        assertEquals("a-med", slot(at(16, 41)))
    }

    @Test fun aMorningWorkoutBeforeTodaysCheckInNeverClosesIt() {
        // Codex P1: yesterday's check-in is the latest one in the morning; a workout then must not count for tonight's gym tile.
        checkIn(at(18, 0, d = 22))
        update(at(8, 0), "Today's workout", "Burpees")
        update(at(8, 40), "Well done", "1 of 3 sessions")
        slot(at(8, 41))
        checkIn(at(18, 0))
        assertEquals("gym", slot(at(18, 1)))
    }

    @Test fun anAppNoLongerWatchedIsNotRead() {
        // Codex P2: the habit switched off (Home back in front reads the kept habits, not the ones it last showed): its widget is not read.
        checkIn(at(15, 55))
        runBlocking { widgets.store.update("gym") { it.copy(enabled = false) }; widgets.visible(true) }
        update(at(16, 0), "Today's workout", "Burpees")
        assertEquals(null, hosted.line(fl))
        assertEquals(com.misura.core.widget.WidgetSeen(), hosted.seen(fl))
    }
}

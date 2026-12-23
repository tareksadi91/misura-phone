package com.misura.phone.widget

import android.app.Application
import android.content.Context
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
import com.misura.core.widget.hide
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

/** The gym widget's route (23 Dec): a check-in seen on the app's pass → the widgets read → Home's one slot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EventHabitRouteTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(h: Int, m: Int) = ZonedDateTime.of(2026, 12, 23, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ key }, { })
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val usc = "com.urbansportsclub"
    private lateinit var db: MisuraDb
    private lateinit var seen: SeenEvents
    private lateinit var widgets: Widgets

    private val meditation = HabitSpec(title = "Daily Meditation", target = Target.App("com.example.audio"), window = HabitWindow("04:00", "17:00"), done = DoneRule(tap = true))
    private val workout = HabitSpec(title = "Training Day", target = Target.App("com.example.workout"), window = HabitWindow("04:00", "04:00"),
        done = DoneRule(tap = true), whenDone = WhenDone.HIDE, after = AfterEvent(usc, "check_in"))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, MisuraDb::class.java).allowMainThreadQueries().build()
        seen = SeenEvents(ctx, cipher)
        widgets = Widgets(RoomWidgetStore(db, cipher), MediaTallies(ctx, cipher), CoverArt(ctx, cipher), seen)
        runBlocking {
            widgets.store.put(HabitRecord("a-med", meditation, createdAt = at(4, 0)))
            widgets.store.put(HabitRecord("gym", workout, createdAt = at(4, 0)))
        }
    }
    @After fun tearDown() = db.close()

    private fun slot(now: Long) = runBlocking { widgets.current(now, zone) }.filter { it.today.shows }
        .map { Candidate(it.record.id, CandidateKind.HABIT, it.today.urgency, it.today.done, mapOf(Size.MEDIUM to 100f), true) }
        .let(::slotHolder)?.id

    @Test fun theCheckInGivesTheWorkoutTheSlotUntilItIsDone() {
        assertEquals("a-med", slot(at(15, 0))) // before the gym
        // The pass is read: the check-in at the time it shows.
        assertTrue(AppEventWatch.run { events = seen; seenOn(usc, listOf("Check-in:", "Dec 23, 15:55"), at(16, 0), zone) })
        assertEquals("gym", slot(at(16, 0)))
        runBlocking { widgets.store.update("gym") { it.copy(done = listOf(com.misura.core.widget.DoneMark("2026-12-23", at(16, 45)))) } }
        assertEquals("a-med", slot(at(16, 50))) // done: it leaves, meditation has the slot again
    }

    @Test fun neverDoneItLeavesAfterTheMaximum() {
        seen.seen(appEvent(usc, "check_in")!!, at(15, 55))
        assertEquals("gym", slot(at(18, 50)))
        assertEquals(null, slot(at(18, 56))) // gone; meditation's own window ended at 17:00
    }

    @Test fun swipedItIsHiddenForThisCheckIn() {
        seen.seen(appEvent(usc, "check_in")!!, at(15, 55))
        val gym = runBlocking { widgets.current(at(16, 0), zone) }.single { it.record.id == "gym" }
        runBlocking { widgets.store.update("gym") { it.hide(at(16, 0), zone, gym.event) } }
        assertEquals("a-med", slot(at(16, 5)))
        assertFalse(runBlocking { widgets.current(at(18, 0), zone) }.single { it.record.id == "gym" }.today.shows)
    }
}

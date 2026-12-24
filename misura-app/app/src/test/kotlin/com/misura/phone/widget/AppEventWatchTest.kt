package com.misura.phone.widget

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.misura.core.widget.appEvent
import com.misura.phone.hidden.UiNode
import com.misura.phone.store.StorageCipher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppEventWatchTest {
    private val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ key }, { })
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val usc = "com.urbansportsclub"
    private val checkIn = appEvent(usc, "check_in")!!
    private lateinit var seen: SeenEvents

    private fun node(text: String?, vararg kids: UiNode) = UiNode(text, null, null, intArrayOf(0, 0, 1, 1), false, false, kids.toList())
    /** The pass's window as the service reads it: nested nodes, the label and time as separate texts. */
    private val passWindow = node(null, node("Share"), node(null, node("Check-in:"), node("Dec 23, 15:55"), node(" · 03:15:23")), node("Venue"), node("Some Gym"))

    @Before fun setUp() { seen = SeenEvents(ctx, cipher); AppEventWatch.events = seen }

    @Test fun aCheckInOnTheWatchedAppsScreenIsKeptOnceAndSealed() {
        val texts = AppEventWatch.texts(passWindow)
        assertTrue(AppEventWatch.seenOn(usc, texts, at("2026-12-23T16:00"), zone))
        assertEquals(at("2026-12-23T15:55"), seen.last(checkIn))
        // The timer ticks and the pass is reopened later: same event, nothing new.
        assertFalse(AppEventWatch.seenOn(usc, texts, at("2026-12-23T19:11"), zone))
        assertEquals(1, seen.changes.value)
        assertTrue(ctx.getSharedPreferences("app-events", Context.MODE_PRIVATE).all.values.all { (it as String).startsWith(StorageCipher.PREFIX) })
        // Survives a restart (a new store over the same file).
        assertEquals(at("2026-12-23T15:55"), SeenEvents(ctx, cipher).last(checkIn))
    }

    @Test fun onlyTheReviewedAppsScreensCount() {
        assertFalse(AppEventWatch.seenOn("other.app", AppEventWatch.texts(passWindow), at("2026-12-23T16:00"), zone))
        assertEquals(null, seen.last(checkIn))
    }

    @Test fun anOlderPassNeverReplacesANewerCheckIn() {
        assertTrue(seen.seen(checkIn, at("2026-12-23T15:55")))
        assertFalse(seen.seen(checkIn, at("2026-12-22T10:00")))
        assertTrue(seen.seen(checkIn, at("2026-12-24T09:30")))
        assertEquals(at("2026-12-24T09:30"), seen.last(checkIn))
    }

    @Test fun onlyAnAllowedAppWithReviewedEventsIsRead() {
        assertEquals(usc, AppEventWatch.watched(listOf("com.whatsapp", usc)) { true })
        assertEquals(null, AppEventWatch.watched(listOf(usc)) { false }) // blocked in App control
        assertEquals(null, AppEventWatch.watched(listOf("com.whatsapp")) { true })
    }
}

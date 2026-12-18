package com.misura.phone.nextup

import android.app.Application
import android.app.Notification
import android.content.Context
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.ToolCall
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import com.misura.core.nextup.CalEvent
import com.misura.core.nextup.TripFactReader
import com.misura.core.nextup.nextUp
import com.misura.phone.notify.MisuraListener
import com.misura.phone.store.MisuraDb
import com.misura.phone.store.RoomTripFactStore
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.crypto.KeyGenerator

/**
 * The trip-facts route as production takes it: the real listener (access checks) → [TripFactFeed] → [TripFactReader] with a scripted
 * model reply → the encrypted Room store → pure [nextUp] → the tile's text. Fixtures are synthetic, in the shape of the 16 Dec samples.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TripFactsRouteTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = ZonedDateTime.of(2026, 12, 8, 7, 50, 0, 0, zone).toInstant().toEpochMilli()
    private val min = 60_000L
    private val rail = "de.hafas.android.db"
    private val trip = CalEvent(1, "ICE 1234 to Köln Hbf", "Hamburg Hbf", "", now + 20 * min, now + 260 * min) // 08:10 → 12:10
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ key }, { })
    private val dbName = "trip-facts-${System.nanoTime()}.db"
    private lateinit var db: MisuraDb
    private lateinit var store: RoomTripFactStore
    private var clock = now

    private val start = "ICE 1234 from Hamburg Hbf, direction: Köln Hbf, departure according to the timetable at 08:10 AM from platform 8, Platform section B, coach 12, seat 45."
    private val promo = "Welcome to the ICE 1234. With our check-in, you can validate your ticket yourself and travel more comfortably."
    private val delay = "Arrival today at 12:15 PM instead of 12:10 PM in Köln Hbf"
    private val german = "ICE 1234 von Hamburg Hbf, Richtung Köln Hbf, Abfahrt laut Fahrplan um 08:10 von Gleis 8, Abschnitt B, Wagen 12, Platz 45."

    /** The model: answers by the notification text it is given; [answers] maps a body to field → (value, phrase). */
    private val answers = HashMap<String, Map<String, Pair<String, String>>>()
    private val asked = mutableListOf<String>()
    private val brain = object : Brain {
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
            val text = turns.single().content["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
            synchronized(asked) { asked += text }
            val fields = answers.entries.firstOrNull { text.endsWith(it.key) }?.value.orEmpty()
            val args = JsonObject(fields.flatMap { (k, vp) -> listOf(k to JsonPrimitive(vp.first), "${k}_phrase" to JsonPrimitive(vp.second)) }.toMap())
            return BrainReply.Calls(JsonObject(emptyMap()), listOf(ToolCall("1", tools.single().name, args)))
        }
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun open() {
        db = MisuraDb.open(ctx, dbName); store = RoomTripFactStore(db, cipher)
        answers[start] = mapOf("platform" to ("8" to "platform 8"), "section" to ("B" to "Platform section B"), "coach" to ("12" to "coach 12"), "seat" to ("45" to "seat 45"))
        answers[promo] = emptyMap()
        answers[delay] = mapOf("arrival_delay_min" to ("5" to "delayed by 5 min"), "arrival_time" to ("12:15 PM" to "Arrival today at 12:15 PM"))
        answers[german] = mapOf("platform" to ("8" to "Gleis 8"), "section" to ("B" to "Abschnitt B"), "coach" to ("12" to "Wagen 12"), "seat" to ("45" to "Platz 45"))
        feed(store)
    }
    /** Wires the listener to a reader over [s], as MisuraGraph does; the per-trip window waits on the test clock. */
    private fun feed(s: RoomTripFactStore) {
        MisuraListener.onShown = TripFactFeed(TripFactReader(brain, { calendar }, s, { clock }, { zone }, sleep = { kotlinx.coroutines.yield(); clock += it }), scope)::posted
    }
    private var calendar = listOf(trip)
    @After fun close() { MisuraListener.onShown = null; db.close(); ctx.deleteDatabase(dbName) }

    private val listener by lazy { Robolectric.buildService(MisuraListener::class.java).create().get() }
    @Suppress("DEPRECATION")
    private fun sbn(title: String, body: String, at: Long, id: Int = 1, pkg: String = rail) = StatusBarNotification(pkg, pkg, id, "trip", Process.myUid(), 0, 0,
        Notification.Builder(ctx, "rbl").setContentTitle(title).setContentText(body).setStyle(Notification.BigTextStyle().bigText(body)).build(),
        Process.myUserHandle(), at)
    private fun post(title: String, body: String, at: Long = clock, id: Int = 1, pkg: String = rail) = runBlocking {
        listener.onNotificationPosted(sbn(title, body, at, id, pkg))
        scope.coroutineContext[Job]!!.children.toList().joinAll()
    }
    private fun tile(s: RoomTripFactStore = store) = runBlocking { nextUp(calendar, clock, setOf(rail), zone, s.read(clock)) }!!

    @Test fun journeyPromoAndDelayReachTheTile() {
        post("Your journey starts", start)
        assertEquals("Platform 8 · B · Coach 12 · Seat 45", tile().facts)
        post("Check-in now for a relaxed train ride", promo, id = 2)
        assertEquals("Platform 8 · B · Coach 12 · Seat 45", tile().facts)
        clock = now + 30 * min
        post("ICE 1234: arrival is delayed by 5 min.", delay, id = 3)
        tile().let { assertEquals("Coach 12 · Seat 45", it.facts); assertEquals("arrives 12:15 (+5) · 3 h 55 min left", it.detail) }
        // Stored encrypted.
        assertTrue(runBlocking { db.dao().tripFacts() }.single().json.startsWith(StorageCipher.PREFIX))
    }

    @Test fun germanWording() {
        post("Deine Reise beginnt", german)
        assertEquals("Platform 8 · B · Coach 12 · Seat 45", tile().facts)
        clock = now + 30 * min
        val late = "Ankunft heute um 12:15 statt 12:10 in Köln Hbf"
        answers[late] = mapOf("arrival_delay_min" to ("5" to "+5 min"))
        post("ICE 1234: Ankunft +5 min.", late, id = 2)
        assertEquals("arrives 12:15 (+5) · 3 h 55 min left", tile().detail)
    }

    @Test fun anotherTrainOrAChatIsIgnored() {
        post("Your journey starts", start.replace("ICE 1234", "ICE 999"))
        post("Friend", start, pkg = "app.chat", id = 2)
        assertEquals(emptyList<String>(), asked)
        assertNull(tile().facts)
    }

    @Test fun aSwappedCoachAndPlatformIsDropped() {
        answers[start] = mapOf("coach" to ("8" to "coach 12"), "platform" to ("12" to "platform 8"), "seat" to ("45" to "seat 45"))
        post("Your journey starts", start)
        assertEquals("Seat 45", tile().facts)
    }

    @Test fun anOlderSeatArrivingLateDoesNotOverwriteANewerOne() {
        val change = "ICE 1234: your new seat is seat 61 in coach 12."
        answers[change] = mapOf("seat" to ("61" to "seat 61"))
        post("Seat change", change, at = now + 5 * min, id = 2)
        post("Your journey starts", start, at = now)
        assertEquals("Platform 8 · B · Coach 12 · Seat 61", tile().facts)
    }

    @Test fun reusedTagReadsEachChangedTextOnce() {
        post("Your journey starts", start); post("Your journey starts", start)
        assertEquals(1, asked.size)
        clock = now + 30 * min
        post("ICE 1234: arrival is delayed by 5 min.", delay) // same id and tag, new text
        assertEquals(2, asked.size)
    }

    @Test fun dismissalAndRestartKeepTheFactsTheTripsEndDeletesThem() {
        post("Your journey starts", start)
        listener.onNotificationRemoved(sbn("Your journey starts", start, now))
        assertEquals("Platform 8 · B · Coach 12 · Seat 45", tile().facts)
        // A new process: the database opened again, a fresh store.
        db.close(); db = MisuraDb.open(ctx, dbName)
        assertEquals("Platform 8 · B · Coach 12 · Seat 45", tile(RoomTripFactStore(db, cipher)).facts)
        clock = trip.end + com.misura.core.nextup.LATE_NEWS_MS
        runBlocking { RoomTripFactStore(db, cipher).read(clock) }
        assertEquals(0, runBlocking { db.dao().tripFacts() }.size)
    }

    /** Codex P2c: after an update or restart mid-trip, what is already in the shade is read when the listener connects. */
    @Test fun whatIsInTheShadeIsReadWhenTheListenerConnects() {
        val shade = org.robolectric.Shadows.shadowOf(listener)
        shade.addActiveNotification(sbn("Your journey starts", start, now))
        listener.onListenerConnected()
        runBlocking { scope.coroutineContext[Job]!!.children.toList().joinAll() }
        assertEquals("Platform 8 · B · Coach 12 · Seat 45", tile().facts)
    }

    /** Codex P3f: with the key unavailable, nothing is written (never coach and seat in plain text); the text can be read again later. */
    @Test fun noKeyNoRowNeverPlainText() {
        val broken = RoomTripFactStore(db, StorageCipher({ error("keystore unavailable") }, { }))
        feed(broken)
        post("Your journey starts", start)
        assertEquals(0, runBlocking { db.dao().tripFacts() }.size)
        feed(store) // the key is back: a fresh reader (a restart) reads the same text again
        post("Your journey starts", start)
        assertEquals("Platform 8 · B · Coach 12 · Seat 45", tile().facts)
    }

    /** Codex P2b through the route: a departure-only delay leaves the arrival and keeps the platform until the train leaves. */
    @Test fun aDepartureDelayLeavesTheArrival() {
        val late = "Departure today at 08:30 AM instead of 08:10 AM from Hamburg Hbf"
        answers[late] = mapOf("departure_time" to ("08:30 AM" to "Departure today at 08:30 AM"))
        post("ICE 1234: departure is delayed by 20 min.", late)
        post("Your journey starts", start, id = 2)
        clock = trip.begin + 5 * min
        tile().let { assertEquals("Next · train", it.label); assertEquals("Platform 8 · B · Coach 12 · Seat 45", it.facts); assertEquals("+20 min · in 15 min · Hamburg Hbf", it.detail) }
        clock = trip.begin + 25 * min
        tile().let { assertEquals("Coach 12 · Seat 45", it.facts); assertEquals("arrives 12:10 · 3 h 35 min left", it.detail) }
    }

    /** Codex P2a through the route: a first delay a minute after the scheduled arrival lands on today's trip, not tomorrow's. */
    @Test fun lateNewsLandsOnTodaysTrip() {
        calendar = listOf(trip, trip.copy(begin = trip.begin + 24 * 60 * min, end = trip.end + 24 * 60 * min))
        clock = trip.end + min
        post("ICE 1234: arrival is delayed by 5 min.", delay)
        assertEquals(setOf("1:${trip.begin}"), runBlocking { db.dao().tripFacts() }.map { it.key }.toSet())
        assertEquals("arrives 12:15 (+5) · 4 min left", tile().detail)
    }

    /** Codex: the 3 → 4 upgrade on a real version-3 database (the checked-in schema's own statements); Room validates the result. */
    @Test fun versionThreeUpgradesKeepingItsRows() {
        db.close(); ctx.deleteDatabase(dbName)
        val schema = org.json.JSONObject(java.io.File("schemas/com.misura.phone.store.MisuraDb/3.json").readText()).getJSONObject("database")
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(ctx).name(dbName)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    val entities = schema.getJSONArray("entities")
                    for (i in 0 until entities.length()) {
                        val e = entities.getJSONObject(i)
                        db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", e.getString("tableName")))
                    }
                    val setup = schema.getJSONArray("setupQueries")
                    for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                    db.execSQL("INSERT INTO sessions VALUES ('s', 1, '{}')")
                }
                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build())
        helper.writableDatabase; helper.close()
        db = MisuraDb.open(ctx, dbName); store = RoomTripFactStore(db, cipher); feed(store)
        assertEquals("s", runBlocking { db.dao().session("s") }!!.id)
        post("Your journey starts", start)
        assertEquals("Platform 8 · B · Coach 12 · Seat 45", tile().facts)
    }

    /** Rule 1: a notification is judged by its post time. Yesterday's journey text, replayed from the shade this morning, stays yesterday's. */
    @Test fun yesterdaysShadeReplayedThisMorningStaysYesterdays() {
        val day = 24 * 60 * min
        val yesterday = trip.copy(begin = trip.begin - day, end = trip.end - day)
        calendar = listOf(yesterday, trip)
        org.robolectric.Shadows.shadowOf(listener).addActiveNotification(sbn("Your journey starts", start, now - day))
        listener.onListenerConnected() // this morning, 07:50
        runBlocking { scope.coroutineContext[Job]!!.children.toList().joinAll() }
        assertEquals(setOf("1:${yesterday.begin}"), runBlocking { db.dao().tripFacts() }.map { it.key }.toSet())
        assertNull(tile().facts)
        // Without yesterday's event in the calendar any more, the old text attaches to nothing (a fresh reader: a restart).
        calendar = listOf(trip)
        runBlocking { db.dao().pruneTripFacts(Long.MAX_VALUE) }
        feed(store)
        listener.onListenerConnected()
        runBlocking { scope.coroutineContext[Job]!!.children.toList().joinAll() }
        assertEquals(0, runBlocking { db.dao().tripFacts() }.size)
    }

    /** Rule 2: a trip's lifetime runs on its estimated times. An 08:00–08:20 train leaving 08:30 keeps its tile and platform past 08:20,
     *  and its coach and seat survive until a late arrival update brings the tile back. */
    @Test fun aShortTrainLeavingLateKeepsItsTileAndFacts() {
        val short = CalEvent(1, "ICE 1234 to Köln Hbf", "Hamburg Hbf", "", now + 10 * min, now + 30 * min) // 08:00 → 08:20
        calendar = listOf(short)
        val late = "Departure today at 08:30 AM instead of 08:00 AM from Hamburg Hbf"
        answers[late] = mapOf("departure_time" to ("08:30 AM" to "Departure today at 08:30 AM"))
        post("Your journey starts", start)
        post("ICE 1234: departure is delayed by 30 min.", late, id = 2)
        clock = short.end + 2 * min // 08:22: past the scheduled arrival, still waiting on the platform
        tile().let { assertEquals("Next · train", it.label); assertEquals("Platform 8 · B · Coach 12 · Seat 45", it.facts) }
        clock = now + 50 * min // 08:40: past even the estimated end; no arrival news yet, the facts are still kept
        assertEquals(1, runBlocking { db.dao().tripFacts().size })
        val arrives = "Arrival today at 08:52 AM instead of 08:20 AM in Köln Hbf"
        answers[arrives] = mapOf("arrival_time" to ("08:52 AM" to "Arrival today at 08:52 AM"))
        post("ICE 1234: arrival is delayed by 32 min.", arrives, id = 3)
        tile().let { assertEquals("Coach 12 · Seat 45", it.facts); assertEquals("arrives 08:52 (+32) · 12 min left", it.detail) }
    }
}

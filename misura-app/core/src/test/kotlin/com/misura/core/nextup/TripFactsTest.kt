package com.misura.core.nextup

import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.ToolCall
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

private val Int.min get() = this * 60_000L
private const val RAIL = "de.hafas.android.db"

/** Synthetic notifications in the shape the rail app sends (16 Dec samples, never their text). */
internal object Rail {
    const val START = "Your journey starts\nICE 1234 from Hamburg Hbf, direction: Köln Hbf, departure according to the timetable at 08:10 AM from platform 8, Platform section B, coach 12, seat 45."
    const val PROMO = "Check-in now for a relaxed train ride\nWelcome to the ICE 1234. With our check-in, you can validate your ticket yourself and travel more comfortably."
    const val DELAY = "ICE 1234: arrival is delayed by 5 min.\nArrival today at 12:15 PM instead of 12:10 PM in Köln Hbf"
    const val GERMAN = "Deine Reise beginnt\nICE 1234 von Hamburg Hbf, Richtung Köln Hbf, Abfahrt laut Fahrplan um 08:10 von Gleis 8, Abschnitt B, Wagen 12, Platz 45."
    const val GERMAN_DELAY = "ICE 1234: Ankunft +5 min.\nAnkunft heute um 12:15 statt 12:10 in Köln Hbf"
    const val OTHER = "Your journey starts\nICE 999 from Hamburg Hbf, direction: Köln Hbf, departure according to the timetable at 08:10 AM from platform 3, coach 7, seat 11."

    /** What a well-behaved model answers for each fixture: field to (value, phrase). */
    val answers: Map<String, Map<String, Pair<String, String>>> = mapOf(
        START to mapOf("platform" to ("8" to "platform 8"), "section" to ("B" to "Platform section B"), "coach" to ("12" to "coach 12"), "seat" to ("45" to "seat 45")),
        PROMO to emptyMap(),
        DELAY to mapOf("arrival_delay_min" to ("5" to "delayed by 5 min"), "arrival_time" to ("12:15 PM" to "Arrival today at 12:15 PM")),
        GERMAN to mapOf("platform" to ("8" to "Gleis 8"), "section" to ("B" to "Abschnitt B"), "coach" to ("12" to "Wagen 12"), "seat" to ("45" to "Platz 45")),
        GERMAN_DELAY to mapOf("arrival_delay_min" to ("5" to "+5 min")),
        OTHER to mapOf("platform" to ("3" to "platform 3"), "coach" to ("7" to "coach 7"), "seat" to ("11" to "seat 11")),
    )

    fun args(fields: Map<String, Pair<String, String>>) = JsonObject(fields.flatMap { (k, vp) -> listOf(k to JsonPrimitive(vp.first), "${k}_phrase" to JsonPrimitive(vp.second)) }.toMap())
}

/** Answers by the notification text the call carries; [override] replaces the answer for one text (a misbehaving model). */
internal class ScriptedBrain(var override: Map<String, Map<String, Pair<String, String>>> = emptyMap(), var raw: Map<String, JsonObject> = emptyMap()) : Brain {
    val asked = mutableListOf<String>()
    override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
        val text = turns.single().content["parts"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content
        asked += text
        val fields = override[text] ?: Rail.answers[text] ?: emptyMap()
        return BrainReply.Calls(JsonObject(emptyMap()), listOf(ToolCall("1", tools.single().name, raw[text] ?: Rail.args(fields))))
    }
}

internal class MemoryStore : TripFactStore {
    val rows = HashMap<String, Pair<Long, TripFacts>>()
    override suspend fun read(now: Long) = rows.filterValues { (until, _) -> now < until }.mapValues { it.value.second }
    override suspend fun merge(key: String, trip: CalEvent, update: Map<TripField, String?>, at: Long) {
        val f = (rows[key]?.second ?: TripFacts()).merge(update, at)
        rows[key] = keepUntil(trip, f) to f
    }
}

class TripFactsTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = ZonedDateTime.of(2026, 12, 8, 7, 50, 0, 0, zone).toInstant().toEpochMilli()
    private val trip = CalEvent(1, "ICE 1234 to Köln Hbf", "Hamburg Hbf", "", now + 20.min, now + 260.min) // 08:10 → 12:10
    private val brain = ScriptedBrain()
    private val store = MemoryStore()
    private var clock = now
    private var calendar = listOf(trip)
    // The per-trip window waits on this clock: a wait moves it on, as time would.
    private val reader = TripFactReader(brain, { calendar }, store, { clock }, { zone }, sleep = { kotlinx.coroutines.yield(); clock += it })
    private fun tile() = runBlocking { nextUp(calendar, clock, setOf(RAIL), zone, store.read(clock)) }!!
    private fun post(text: String, at: Long = clock, key: String = "rail|1") = runBlocking { reader.posted(key, RAIL, at, text) }

    @Test fun journeyThenDelayBuildTheLine() {
        post(Rail.START)
        tile().facts shouldBe "Platform 8 · B · Coach 12 · Seat 45"
        post(Rail.PROMO, key = "rail|2")
        tile().facts shouldBe "Platform 8 · B · Coach 12 · Seat 45"
        clock = now + 30.min; post(Rail.DELAY, key = "rail|3")
        tile().let { it.facts shouldBe "Coach 12 · Seat 45"; it.detail shouldBe "arrives 12:15 (+5) · 3 h 55 min left" }
    }

    @Test fun germanWordingReadsTheSame() {
        post(Rail.GERMAN)
        tile().facts shouldBe "Platform 8 · B · Coach 12 · Seat 45"
        clock = now + 30.min; post(Rail.GERMAN_DELAY, key = "rail|2")
        tile().detail shouldBe "arrives 12:15 (+5) · 3 h 55 min left"
    }

    @Test fun anotherTrainOrAnotherAppIsNeverRead(): Unit = runBlocking {
        post(Rail.OTHER)
        reader.posted("x|1", "app.chat", now, Rail.START)
        brain.asked shouldBe emptyList()
        tile().facts shouldBe null
    }

    @Test fun anOlderNotificationArrivingLateChangesNothing() {
        val seatChange = "Seat change\nICE 1234: your new seat is seat 61 in coach 12."
        brain.override = mapOf(seatChange to mapOf("seat" to ("61" to "seat 61")))
        post(seatChange, at = now + 5.min, key = "rail|9")
        post(Rail.START, at = now)
        tile().facts shouldBe "Platform 8 · B · Coach 12 · Seat 61"
    }

    @Test fun eachTextIsReadOnceEvenWhenTheTagIsReused() {
        post(Rail.START); post(Rail.START)
        brain.asked.size shouldBe 1
        clock = now + 30.min; post(Rail.DELAY) // same key, new text
        brain.asked.size shouldBe 2
    }

    /** Astra's bear case: a number quoted verbatim can still land in the wrong field. */
    @Test fun aSwappedValueIsDroppedASwappedPhraseIsTheAcceptedLimit() {
        // The model puts the platform's number in coach but quotes the coach phrase: the value is not in its phrase, dropped.
        brain.override = mapOf(Rail.START to mapOf("coach" to ("8" to "coach 12"), "platform" to ("12" to "platform 8"), "seat" to ("45" to "seat 45")))
        post(Rail.START)
        tile().facts shouldBe "Seat 45"
        // A bare number as its own phrase says nothing about the field: dropped.
        checked(Rail.START, "12", "12") shouldBe null
        // Not in the notification word for word: dropped.
        checked(Rail.START, "12", "car 12") shouldBe null
        // Value and phrase swapped together pass the check: the limit SYSTEM.md records.
        checked(Rail.START, "8", "platform 8") shouldBe "8"
    }

    @Test fun clockTimesCountAgainstTheSchedule() {
        minutesFrom("12:15 PM", trip.end, zone) shouldBe 5
        minutesFrom("12:15", trip.end, zone) shouldBe 5
        minutesFrom("11:58", trip.end, zone) shouldBe -12
        minutesFrom("00:20", ZonedDateTime.of(2026, 12, 8, 23, 50, 0, 0, zone).toInstant().toEpochMilli(), zone) shouldBe 30
    }

    @Test fun anExplicitWithdrawalClearsOnlyThatField() {
        post(Rail.START)
        val cancel = "Reservation cancelled\nICE 1234: your seat reservation was cancelled."
        brain.raw = mapOf(cancel to JsonObject(mapOf("withdrawn" to JsonPrimitive("seat"), "withdrawn_phrase" to JsonPrimitive("your seat reservation was cancelled"))))
        post(cancel, at = now + 1.min, key = "rail|5")
        tile().facts shouldBe "Platform 8 · B · Coach 12"
    }

    /** The tile ends with the delayed arrival; the facts stay for the late-news window after it, then go. */
    @Test fun factsEndWithTheDelayedTrip() {
        post(Rail.START); clock = now + 30.min; post(Rail.DELAY, key = "rail|2")
        clock = trip.end + 4.min
        tile().detail shouldBe "arrives 12:15 (+5) · 1 min left"
        clock = trip.end + 5.min
        runBlocking { nextUp(calendar, clock, setOf(RAIL), zone, store.read(clock)) } shouldBe null
        clock = trip.end + 5.min + LATE_NEWS_MS - 1
        runBlocking { store.read(clock).size } shouldBe 1
        clock = trip.end + 5.min + LATE_NEWS_MS
        runBlocking { store.read(clock) } shouldBe emptyMap()
    }

    /** Rule 1 (post time, not arrival order): an older post of a notification, read after a newer one of it, never displaces the newer. */
    @Test fun anOlderPostReadLateNeverDisplacesANewerOne(): Unit = runBlocking {
        val older = "ICE 1234 from Hamburg Hbf now leaves from platform 7."
        val newer = "ICE 1234 from Hamburg Hbf now leaves from platform 9."
        brain.override = mapOf(older to mapOf("platform" to ("7" to "platform 7")), newer to mapOf("platform" to ("9" to "platform 9")))
        post(Rail.PROMO, key = "rail|2") // takes this trip's call for the window
        // The newer post (08:00) is handed over first, the older (07:58) after it, both while the window is taken.
        val a = launch { reader.posted("rail|1", RAIL, now + 10.min, newer) }
        val b = launch { reader.posted("rail|1", RAIL, now + 8.min, older) }
        a.join(); b.join()
        brain.asked.drop(1) shouldBe listOf(newer)
        tile().facts shouldBe "Platform 9"
    }

    /** Codex P2a: a first delay posted just after the scheduled arrival still lands, and on today's trip, not tomorrow's with the same number. */
    @Test fun lateNewsLandsOnTheNearestOccurrence() {
        val tomorrow = trip.copy(begin = trip.begin + 24 * 60.min, end = trip.end + 24 * 60.min)
        calendar = listOf(trip, tomorrow)
        clock = trip.end + 1.min
        post(Rail.DELAY)
        runBlocking { store.read(clock).keys } shouldBe setOf(tripKey(trip.id, trip.begin))
        tile().detail shouldBe "arrives 12:15 (+5) · 4 min left"
    }

    /** Codex P2b: a departure-only delay moves the departure, not the arrival; the platform stays until the train really leaves. */
    @Test fun aDepartureDelayKeepsTheArrivalAndThePlatform() {
        val late = "ICE 1234: departure is delayed by 20 min.\nDeparture today at 08:30 AM instead of 08:10 AM from Hamburg Hbf, platform 8."
        brain.override = mapOf(late to mapOf("departure_delay_min" to ("20" to "departure is delayed by 20 min"), "platform" to ("8" to "platform 8")))
        post(late)
        clock = trip.begin + 5.min // 08:15: the scheduled departure has passed, the train has not left
        tile().let {
            it.label shouldBe "Next · train"; it.facts shouldBe "Platform 8"
            it.detail shouldBe "+20 min · in 15 min · Hamburg Hbf"
        }
        clock = trip.begin + 25.min // 08:35: on the way; the arrival is still the calendar's
        tile().let { it.label shouldBe "On the way"; it.detail shouldBe "arrives 12:10 · 3 h 35 min left" }
    }

    /** Codex P2d: a notification whose text changes every few seconds costs one call per trip per window, and the latest text is the one read. */
    @Test fun aCountdownIsReadOncePerWindowLatestTextWins(): Unit = runBlocking {
        val texts = (0 until 20).map { "ICE 1234 from Hamburg Hbf leaves in ${20 * 60 - it * 3} seconds from platform 8." }
        brain.override = texts.associateWith { mapOf("platform" to ("8" to "platform 8")) }
        // Twenty posts 3 s apart, each its own coroutine as the feed launches them; the window holds all but the first and the last.
        val running = texts.mapIndexed { i, t -> launch { reader.posted("rail|1", RAIL, now + i * 3_000L, t) } }
        running.forEach { it.join() }
        brain.asked shouldBe listOf(texts.first(), texts.last())
    }
}

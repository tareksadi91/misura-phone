package com.misura.core.nextup

import com.misura.core.nextup.NextKind.CALL
import com.misura.core.nextup.NextKind.CAR
import com.misura.core.nextup.NextKind.FLIGHT
import com.misura.core.nextup.NextKind.PLACE
import com.misura.core.nextup.NextKind.TRAIN
import com.misura.core.shortcut.LinkTemplate
import com.misura.core.shortcut.Target
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

private val Int.min get() = this * 60_000L

class NextUpRulesTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val now = ZonedDateTime.of(2026, 12, 8, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val db = setOf("de.hafas.android.db")
    private val none = emptySet<String>()

    private fun ev(title: String, location: String = "", description: String = "") = CalEvent(1, title, location, description, now, now + 60.min)

    private fun mk(title: String, location: String, description: String, startsIn: Long?, startedAgo: Long?, lasts: Long, id: Long): CalEvent {
        val begin = if (startedAgo != null) now - startedAgo else now + (startsIn ?: 30.min)
        return CalEvent(id, title, location, description, begin, begin + lasts)
    }
    private fun train(startsIn: Long? = null, startedAgo: Long? = null, lasts: Long = 240.min, title: String = "Train to Hamburg Hbf", id: Long = 1) =
        mk(title, "Berlin Hbf", "", startsIn, startedAgo, lasts, id)
    private fun flight(startsIn: Long? = null, startedAgo: Long? = null, lasts: Long = 240.min, title: String = "Flight to Lisbon", id: Long = 1) =
        mk(title, "Berlin BER", "", startsIn, startedAgo, lasts, id)
    private fun call(startsIn: Long? = null, startedAgo: Long? = null, lasts: Long = 30.min, title: String = "Weekly", id: Long = 1) =
        mk(title, "", "Join: https://meet.google.com/abc-defg-hij", startsIn, startedAgo, lasts, id)
    private fun place(startsIn: Long? = null, startedAgo: Long? = null, lasts: Long = 60.min, title: String = "Dentist", id: Long = 1) =
        mk(title, "Hauptstraße 5, 10115 Berlin", "", startsIn, startedAgo, lasts, id)

    @Test fun tripsByPhrasingInEveryLanguage() {
        classify(ev("Train to Hamburg Hbf")) shouldBe TRAIN; classify(ev("Zug nach Hamburg Hbf")) shouldBe TRAIN
        classify(ev("ICE 1007")) shouldBe TRAIN; classify(ev("TGV 6611 Paris → Lyon")) shouldBe TRAIN
        classify(ev("Flight to Lisbon (LH 1172)")) shouldBe FLIGHT; classify(ev("Flug nach Lissabon")) shouldBe FLIGHT
        classify(ev("Flight LH 1172 → Lisbon")) shouldBe null
        classify(ev("Car rental pickup")) shouldBe CAR; classify(ev("Mietwagen Abholung")) shouldBe CAR
    }

    @Test fun explicitPhrasingBeatsAmbiguousNumber() {
        classify(ev("Flight to Rome (FR 1234)")) shouldBe FLIGHT
        classify(ev("FR 9512 Roma → Milano")) shouldBe null
        classify(ev("Zug FR 9512 Roma → Milano")) shouldBe null
    }

    @Test fun ambiguousCodesAndArrowsStayQuiet() {
        classify(ev("FR 1234 London → Dublin")) shouldBe null
        classify(ev("Q4 2026 → Q1 2027 planning")) shouldBe null
        classify(ev("LH 1172 → Lisbon")) shouldBe null
        classify(ev("U2 5121 to Rome")) shouldBe null
        classify(ev("ICE 1007")) shouldBe TRAIN
    }

    @Test fun tripWordsAnywhere() {
        classify(ev("My train home")) shouldBe null
        classify(ev("Train the new hires")) shouldBe null
        classify(ev("Meeting in Zug")) shouldBe null
        classify(ev("Train to Hamburg Hbf")) shouldBe TRAIN
        classify(ev("Return flight")) shouldBe null
        classify(ev("Flight planning meeting", description = "https://meet.google.com/abc-defg-hij")) shouldBe CALL
        classify(ev("Car rental pickup", location = "Berlin Hbf (ICE 1007)")) shouldBe CAR
        classify(ev("Training day")) shouldBe null
        nextUp(listOf(flight(startsIn = 60.min, title = "Flight to Rome (FR 1234)")), now, none, zone)!!.title shouldBe "FR 1234 10:60 → Rome (FR 1234)".replace("10:60", "11:00")
    }

    @Test fun carWithLocationNavigates() {
        val c = nextUp(listOf(mk("Car rental pickup", "Hauptstraße 5, 10115 Berlin", "", 30.min, null, 60.min, 4)), now, none, zone)!!
        c.action shouldBe "Navigate"
        c.open shouldBe NextOpen.Link(Target.Link(LinkTemplate.MAPS_NAV, "Hauptstraße 5, 10115 Berlin"))
    }

    @Test fun nonTripsStayQuiet() {
        classify(ev("Q4 2026 review")) shouldBe null; classify(ev("2026 → 2027 planning")) shouldBe null
        classify(ev("School pickup")) shouldBe null; classify(ev("Re: 2 things")) shouldBe null
        classify(ev("Standup", location = "Online")) shouldBe null
        classify(ev("Standup", location = "https://example.com/room")) shouldBe null
    }

    @Test fun callsAndPlaces() {
        classify(ev("Weekly", description = "Join: https://meet.google.com/abc-defg-hij")) shouldBe CALL
        classify(ev("Dentist", location = "Hauptstraße 5, 10115 Berlin")) shouldBe PLACE
        classify(ev("Sync", location = "Room 2")) shouldBe PLACE           // accepted limit
        classify(ev("Train to Hamburg Hbf", location = "Berlin Hbf")) shouldBe TRAIN   // trip beats place
    }

    @Test fun windows() {
        nextUp(listOf(train(startsIn = 121.min)), now, db, zone) shouldBe null
        nextUp(listOf(train(startsIn = 119.min)), now, db, zone)!!.label shouldBe "Next · train"
        nextUp(listOf(call(startsIn = 11.min)), now, none, zone) shouldBe null
        nextUp(listOf(call(startsIn = 9.min)), now, none, zone)!!.action shouldBe "Join"
        nextUp(listOf(place(startsIn = 59.min)), now, none, zone)!!.action shouldBe "Navigate"
        nextUp(listOf(place(startedAgo = 1.min)), now, none, zone) shouldBe null   // place shows until start
        nextUp(listOf(flight(startsIn = 179.min)), now, none, zone)!!.label shouldBe "Next · flight"
        nextUp(listOf(flight(startsIn = 181.min)), now, none, zone) shouldBe null
    }

    @Test fun onTheWay() {
        val t = nextUp(listOf(train(startedAgo = 60.min, lasts = 240.min, title = "Train to Hamburg Hbf")), now, db, zone)!!
        t.onTheWay shouldBe true; t.label shouldBe "On the way"; t.progress shouldBe 0.25f
        t.detail shouldStartWith "arrives "                                    // "arrives HH:mm · 3 h left"
        t.detail shouldBe "arrives 13:00 · 3 h left"
        nextUp(listOf(train(startedAgo = 50.min, lasts = 240.min)), now, db, zone)!!.detail shouldBe "arrives 13:10 · 3 h 10 min left"
        nextUp(listOf(train(startedAgo = 195.min, lasts = 240.min)), now, db, zone)!!.detail shouldBe "arrives 10:45 · 45 min left"
    }

    @Test fun upcomingBeatsOngoing() {
        val ride = train(startedAgo = 60.min, lasts = 240.min); val c = call(startsIn = 5.min)
        nextUp(listOf(ride, c), now, db, zone)!!.kind shouldBe CALL
        nextUp(listOf(ride), now, db, zone)!!.kind shouldBe TRAIN
    }

    @Test fun brokenEndFallsBackOnlyWhenInvalid() {
        val broken = train(startedAgo = 20.min, lasts = 0.min)
        nextUp(listOf(broken), now, db, zone)!!.onTheWay shouldBe false
        nextUp(listOf(train(startedAgo = 31.min, lasts = 0.min)), now, db, zone) shouldBe null
        nextUp(listOf(call(startedAgo = 11.min, lasts = 10.min)), now, none, zone) shouldBe null   // valid short call ended
    }

    @Test fun sameMinuteTripWins() { nextUp(listOf(call(startsIn = 5.min), train(startsIn = 5.min)), now, db, zone)!!.kind shouldBe TRAIN }

    @Test fun earliestUpcomingWins() {
        nextUp(listOf(train(startsIn = 90.min, id = 1), place(startsIn = 20.min, id = 2)), now, db, zone)!!.eventId shouldBe 2
    }

    @Test fun targets() {
        nextUp(listOf(train(startsIn = 30.min)), now, db, zone)!!.open shouldBe NextOpen.Link(Target.Link(LinkTemplate.DB_JOURNEYS, ""))
        nextUp(listOf(train(startsIn = 30.min)), now, db, zone)!!.fallbackPkg shouldBe "de.hafas.android.db"
        nextUp(listOf(train(startsIn = 30.min, id = 7)), now, none, zone)!!.open shouldBe NextOpen.Event(7)
        nextUp(listOf(flight(startsIn = 60.min, id = 8)), now, none, zone)!!.open shouldBe NextOpen.Event(8)
        nextUp(listOf(place(startsIn = 30.min)), now, none, zone)!!.open shouldBe NextOpen.Link(Target.Link(LinkTemplate.MAPS_NAV, "Hauptstraße 5, 10115 Berlin"))
        nextUp(listOf(call(startsIn = 5.min)), now, none, zone)!!.open shouldBe NextOpen.Link(Target.Link(LinkTemplate.CALL_JOIN, "https://meet.google.com/abc-defg-hij"))
    }

    @Test fun detailDropsTheTitlesNumberOnly() {
        fun d(title: String, location: String, kind: (Long) -> CalEvent = { mk(title, location, "", it, null, 240.min, 1) }) =
            nextUp(listOf(kind(30.min)), now, db, zone)!!
        d("Train to München", "ICE 1007 Berlin Hbf").let { it.title shouldBe "ICE 1007 10:30 → München"; it.detail shouldBe "in 30 min · Berlin Hbf" }
        d("Train to München Hbf", "München Hbf").detail shouldBe "in 30 min · München Hbf"          // place words stay
        d("Train to München", "ICE 1007").detail shouldBe "in 30 min"                              // nothing left: time only
        d("Flight to Lisbon (LH 1172)", "LH 1172, BER T1").detail shouldBe "in 30 min · BER T1"
    }

    @Test fun placeShowsThePartBeforeTheFirstComma() {
        fun d(location: String) = nextUp(listOf(mk("Lunch", location, "", 30.min, null, 60.min, 1)), now, none, zone)!!.detail
        d("Simitdchi Cafe & Backhaus, Oranienstr. 12, 10999 Berlin") shouldBe "Simitdchi Cafe & Backhaus"
        d("Hauptstraße 5") shouldBe "Hauptstraße 5"
        d(", Room 2") shouldBe ", Room 2"
    }

    @Test fun copy() {
        val t = nextUp(listOf(train(startsIn = 30.min)), now, db, zone)!!
        t.title shouldBe "10:30 → Hamburg Hbf"; t.detail shouldBe "in 30 min · Berlin Hbf"; t.action shouldBe "Open trip"
        nextUp(listOf(train(startsIn = 30.min, title = "ICE 1007 Berlin → Hamburg Hbf")), now, none, zone)!!.let {
            it.title shouldBe "ICE 1007 10:30 → Hamburg Hbf"; it.action shouldBe "Open event"
        }
        val c = nextUp(listOf(call(startsIn = 5.min, title = "Weekly sync")), now, none, zone)!!
        c.label shouldBe "Next · 10:05"; c.title shouldBe "Weekly sync"; c.detail shouldBe "in 5 min · Meet"
        nextUp(listOf(call(startedAgo = 2.min)), now, none, zone)!!.detail shouldBe "now · Meet"
        nextUp(listOf(place(startsIn = 30.min)), now, none, zone)!!.detail shouldBe "Hauptstraße 5"
        nextUp(listOf(mk("Car rental pickup", "", "", 30.min, null, 60.min, 3)), now, none, zone)!!.action shouldBe "Open event"
    }

    private fun late(min: Int, id: Long = 1, begin: Long) = mapOf(tripKey(id, begin) to TripFacts().merge(mapOf(TripField.ARRIVAL_DELAY to "$min"), 0))

    /** 13 Dec trip: the rail app said the train was late; the tile kept the calendar's time. Ported from the rail-notes path: the kept delay of this trip moves its arrival. */
    @Test fun theKeptDelayForThisTripMovesTheArrival() {
        val t = train(startedAgo = 60.min, lasts = 240.min, title = "ICE 1234 to Hamburg Hbf")
        nextUp(listOf(t), now, db, zone, late(36, begin = t.begin))!!.detail shouldBe "arrives 13:36 (+36) · 3 h 36 min left"
        // Another trip's facts, or none, change nothing.
        nextUp(listOf(t), now, db, zone, late(36, id = 2, begin = t.begin))!!.detail shouldBe "arrives 13:00 · 3 h left"
        nextUp(listOf(t), now, db, zone)!!.detail shouldBe "arrives 13:00 · 3 h left"
        // Before departure: the delay leads the line; the calendar's times stay as they are.
        val soon = train(startsIn = 20.min, title = "ICE1234 to Hamburg Hbf")
        nextUp(listOf(soon), now, db, zone, late(36, begin = soon.begin))!!.detail shouldBe "+36 min · in 20 min · Berlin Hbf"
        // On time again (0) reads as no delay.
        nextUp(listOf(t), now, db, zone, late(0, begin = t.begin))!!.detail shouldBe "arrives 13:00 · 3 h left"
        // Past the calendar's end but still late: the tile stays until the delayed arrival.
        val over = train(startedAgo = 250.min, lasts = 240.min, title = "ICE 1234 to Hamburg Hbf")
        nextUp(listOf(over), now, db, zone, late(36, begin = over.begin))!!.detail shouldBe "arrives 10:26 (+36) · 26 min left"
        nextUp(listOf(over), now, db, zone) shouldBe null
    }

    /** 16 Dec: the facts line. Platform · section · coach · seat before, coach · seat on the way; gate · seat for a flight; none = no line. */
    @Test fun factsLineByKindAndStage() {
        val f = TripFacts().merge(mapOf(TripField.PLATFORM to "8", TripField.SECTION to "B", TripField.COACH to "12", TripField.SEAT to "45"), 0)
        val soon = train(startsIn = 20.min, title = "ICE 1234 to Hamburg Hbf")
        nextUp(listOf(soon), now, db, zone, mapOf(tripKey(1, soon.begin) to f))!!.facts shouldBe "Platform 8 · B · Coach 12 · Seat 45"
        val on = train(startedAgo = 20.min, title = "ICE 1234 to Hamburg Hbf")
        nextUp(listOf(on), now, db, zone, mapOf(tripKey(1, on.begin) to f))!!.facts shouldBe "Coach 12 · Seat 45"
        nextUp(listOf(soon), now, db, zone)!!.facts shouldBe null
        nextUp(listOf(soon), now, db, zone, mapOf(tripKey(1, soon.begin) to TripFacts().merge(mapOf(TripField.SECTION to "B"), 0)))!!.facts shouldBe "Section B"
        val fl = flight(startsIn = 60.min, title = "Flight to Lisbon (LH 1172)")
        val g = TripFacts().merge(mapOf(TripField.GATE to "B44", TripField.SEAT to "23A", TripField.COACH to "3"), 0)
        nextUp(listOf(fl), now, none, zone, mapOf(tripKey(1, fl.begin) to g))!!.facts shouldBe "Gate B44 · Seat 23A"
        // A withdrawn seat leaves the rest.
        val w = f.merge(mapOf(TripField.SEAT to null), 1)
        nextUp(listOf(soon), now, db, zone, mapOf(tripKey(1, soon.begin) to w))!!.facts shouldBe "Platform 8 · B · Coach 12"
    }

    // 18 Dec (Home widgets): nextUp only exposes the estimated times it already computes, for Home's urgency order; its pick is unchanged.
    @Test fun exposesTheEstimatedTimesWithDelays() {
        val t = train(startsIn = 30.min)
        nextUp(listOf(t), now, db, zone)!!.let { it.estimatedBegin shouldBe t.begin; it.estimatedEnd shouldBe t.end }
        val f = mapOf(tripKey(1, t.begin) to TripFacts().merge(mapOf(TripField.DEPARTURE_DELAY to "5", TripField.ARRIVAL_DELAY to "12"), 0))
        nextUp(listOf(t), now, db, zone, f)!!.let { it.estimatedBegin shouldBe t.begin + 5.min; it.estimatedEnd shouldBe t.end + 12.min; it.begin shouldBe t.begin }
        val broken = CalEvent(2, "Weekly", "", "https://meet.google.com/abc-defg-hij", now + 5.min, now + 5.min)
        nextUp(listOf(broken), now, db, zone)!!.estimatedEnd shouldBe broken.begin + 30.min
    }
}

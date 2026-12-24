package com.misura.core.widget

import com.misura.core.shortcut.LinkTemplate
import com.misura.core.shortcut.SettingsPage
import com.misura.core.shortcut.Target
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

private val Int.min get() = this * 60_000L

class HabitTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val app = "com.example.audio"
    private fun at(d: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, d, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private fun spec(from: String = "04:00", until: String = "12:00", done: DoneRule = DoneRule(finish = true), whenDone: WhenDone = WhenDone.TICK) =
        HabitSpec(title = "Daily practice", target = Target.App(app), window = HabitWindow(from, until), done = done, whenDone = whenDone)
    private val installed = { p: String -> p == app }

    // The description (spec §6)
    @Test fun parsesTheSpecShape() {
        val h = parseHabit("""{ "kind": "habit", "title": "Daily practice", "target": {"type": "app", "pkg": "$app"},
            "window": { "from": "04:00", "until": "12:00" }, "done": { "finish": true }, "whenDone": "tick", "size": "medium" }""")
        h.title shouldBe "Daily practice"; h.app shouldBe app; h.done.finish shouldBe true; h.size shouldBe Size.MEDIUM
        h.refusal(installed) shouldBe null
        parseHabit("""{ "kind": "habit", "title": "Stretch", "target": {"type": "app", "pkg": "$app"},
            "window": { "from": "18:00", "until": "04:00" }, "done": { "tap": true }, "whenDone": "hide", "size": "small" }""").let {
            it.done.tap shouldBe true; it.whenDone shouldBe WhenDone.HIDE; it.size shouldBe Size.SMALL; it.refusal(installed) shouldBe null
        }
    }

    @Test fun refusesWithAReason() {
        spec().copy(target = Target.App("not.installed")).refusal(installed)!! shouldContain "installed"
        spec().copy(target = Target.Settings(SettingsPage.WIFI)).refusal(installed)!! shouldContain "app"
        spec(done = DoneRule()).refusal(installed)!! shouldContain "one"
        spec(done = DoneRule(finish = true, tap = true)).refusal(installed)!! shouldContain "one"
        spec(from = "25:00").refusal(installed)!! shouldContain "window"
        spec(from = "10:00", until = "10:00").refusal(installed)!! shouldContain "window"
        spec().copy(title = " ").refusal(installed)!! shouldContain "title"
        spec().copy(kind = "clock").refusal(installed)!! shouldContain "habit"
        spec().copy(target = Target.Link(LinkTemplate.MAPS_ROUTE, "Elsewhere")).refusal { true }!! shouldContain "link"
    }

    // The 04:00 accounting day and the window
    @Test fun aSessionAfterMidnightCountsForTheEveningBefore() {
        accountingDay(at(18, 1, 30), zone) shouldBe LocalDate.of(2026, 12, 17)
        accountingDay(at(18, 4, 0), zone) shouldBe LocalDate.of(2026, 12, 18)
        accountingDay(at(18, 3, 59), zone) shouldBe LocalDate.of(2026, 12, 17)
    }

    @Test fun windowsLiveInsideTheAccountingDay() {
        spec().window(LocalDate.of(2026, 12, 18), zone) shouldBe Span(at(18, 4), at(18, 12))
        spec(from = "04:00", until = "04:00").window(LocalDate.of(2026, 12, 18), zone) shouldBe Span(at(18, 4), at(19, 4)) // all day
        spec(from = "22:00", until = "02:00").window(LocalDate.of(2026, 12, 18), zone) shouldBe Span(at(18, 22), at(19, 2))
    }

    @Test fun showsInsideTheWindowUntilDoneOrWithATickUntilItEnds() {
        spec().shows(at(18, 9), zone, done = false) shouldBe true
        spec().shows(at(18, 12), zone, done = false) shouldBe false
        spec().shows(at(18, 3), zone, done = false) shouldBe false
        spec().shows(at(18, 9), zone, done = true) shouldBe true
        spec(whenDone = WhenDone.HIDE).shows(at(18, 9), zone, done = true) shouldBe false
        spec(from = "22:00", until = "02:00").shows(at(19, 1), zone, done = false) shouldBe true
    }

    @Test fun urgencyIsTheEndOfTodaysWindow() {
        spec().urgency(at(18, 9), zone) shouldBe at(18, 12)
        spec(from = "22:00", until = "02:00").urgency(at(19, 1), zone) shouldBe at(19, 2)
    }

    @Test fun swipeHidesUntilTheNextWindow() {
        spec().nextWindowStart(at(18, 9), zone) shouldBe at(19, 4)
        spec(from = "06:00").nextWindowStart(at(18, 5), zone) shouldBe at(18, 6)
        spec(from = "22:00", until = "02:00").nextWindowStart(at(19, 1), zone) shouldBe at(19, 22)
    }

    // Done
    @Test fun doneByAFinishedSessionOrByTheMark() {
        spec().isDone(Evidence(playedMs = 9.min, durationMs = 10.min, played = true), marked = false) shouldBe false
        spec().isDone(Evidence(finishedAt = 1, finishedMs = 9.min), marked = false) shouldBe true
        spec().isDone(Evidence(), marked = true) shouldBe true
        spec(done = DoneRule(tap = true)).isDone(Evidence(finishedAt = 1), marked = false) shouldBe false
    }

    // A description from before 18 Dec: the minutes rule becomes "finished a session"
    @Test fun aMinutesDescriptionMigratesToFinish() {
        val old = parseHabit("""{ "kind": "habit", "title": "Daily practice", "target": {"type": "app", "pkg": "$app"},
            "window": { "from": "04:00", "until": "12:00" }, "done": { "media": { "minutes": 10 } }, "whenDone": "tick", "size": "medium" }""")
        old.refusal(installed)!! shouldContain "minutes" // a new description with minutes is refused (tool, loader)
        old.migrated().done shouldBe DoneRule(finish = true) // a stored one is read as finish (the store's row decoder)
        old.migrated().refusal(installed) shouldBe null
        parseHabit(old.migrated().encode()).migrated() shouldBe old.migrated()
    }

    // The large tile's week
    @Test fun weekDotsAndCount() {
        val fri = LocalDate.of(2026, 12, 18)
        val w = week(setOf(fri.minusDays(4), fri.minusDays(3), fri.minusDays(1)), fri, DayOfWeek.MONDAY)
        w.dots shouldBe listOf(Dot.DONE, Dot.DONE, Dot.EMPTY, Dot.DONE, Dot.TODAY, Dot.EMPTY, Dot.EMPTY)
        w.done shouldBe 3; w.of shouldBe 4
        week(setOf(fri), fri, DayOfWeek.MONDAY).let { it.dots[4] shouldBe Dot.DONE; it.done shouldBe 1; it.of shouldBe 5 }
        week(emptySet(), fri, DayOfWeek.SUNDAY).dots.indexOf(Dot.TODAY) shouldBe 5
    }

    // The one line, generated from the rule
    @Test fun lineFromTheRule() {
        spec().line(Size.MEDIUM, done = null, week = null) shouldBe "Today's session"
        spec().line(Size.MEDIUM, done = null, week = null, evidence = Evidence(playedMs = 12.min + 30_000, durationMs = 20.min - 10_000, played = true)) shouldBe "12 of 20 min"
        spec().line(Size.MEDIUM, done = null, week = null, evidence = Evidence(playedMs = 3.min, durationMs = null, played = true)) shouldBe NO_AUTO_TICK
        spec(done = DoneRule(tap = true)).line(Size.MEDIUM, done = null, week = null) shouldBe "Today"
        spec().line(Size.LARGE, done = null, week = Week(emptyList(), 3, 4)) shouldBe "3 of 4 days"
        spec().line(Size.MEDIUM, done = DoneLine("7:40", 12), week = null) shouldBe "Done at 7:40 · 12 min"
        spec().line(Size.LARGE, done = DoneLine("7:40", null), week = Week(emptyList(), 4, 5)) shouldBe "Done at 7:40"
    }

    // Started by an app event (owner, 23 Dec: after the gym check-in)
    private val gym = AfterEvent("com.urbansportsclub", "check_in")
    private fun afterGym(whenDone: WhenDone = WhenDone.HIDE) = spec("04:00", "04:00", DoneRule(tap = true), whenDone).copy(after = gym)

    @Test fun anEventHabitShowsFromTheEventUntilDoneOrTheMaximum() {
        val h = afterGym(); val checkIn = at(23, 15, 55)
        h.shows(at(23, 15, 0), zone, done = false, event = null) shouldBe false // never seen
        h.shows(at(23, 15, 50), zone, done = false, event = checkIn) shouldBe false // before it
        h.shows(at(23, 16, 0), zone, done = false, event = checkIn) shouldBe true
        h.shows(at(23, 16, 30), zone, done = true, event = checkIn) shouldBe false // done, hide
        h.shows(at(23, 18, 54), zone, done = false, event = checkIn) shouldBe true
        h.shows(at(23, 18, 55), zone, done = false, event = checkIn) shouldBe false // three hours: never done, gone
        h.shows(at(24, 16, 0), zone, done = false, event = checkIn) shouldBe false // yesterday's check-in starts nothing today
        // Inside its window only: an evening-only habit ignores a morning check-in's first hours.
        h.copy(window = HabitWindow("17:00", "04:00")).shows(at(23, 16, 30), zone, false, checkIn) shouldBe false
        h.copy(window = HabitWindow("17:00", "04:00")).shows(at(23, 17, 30), zone, false, checkIn) shouldBe true
    }

    @Test fun aStartedEventHabitIsMoreUrgentThanOneWaitingForItsWindow() {
        val checkIn = at(23, 15, 55); val now = at(23, 16, 0)
        afterGym().urgency(now, zone, checkIn) shouldBe checkIn
        (afterGym().urgency(now, zone, checkIn) < spec("04:00", "17:00").urgency(now, zone)) shouldBe true
    }

    @Test fun aSwipedEventHabitStaysHiddenForThisEventOnly() {
        val checkIn = at(23, 15, 55)
        afterGym().nextWindowStart(at(23, 16, 0), zone, checkIn) shouldBe checkIn + AFTER_EVENT_MS
    }

    @Test fun onlyReviewedEventsAreKept() {
        afterGym().copy(target = Target.App(app)).refusal(installed) shouldBe null
        afterGym().copy(after = AfterEvent("com.urbansportsclub", "nope")).refusal(installed)!! shouldContain "reviewed"
        // A description without after encodes as before (pending pick cards keep their digest).
        spec().encode().contains("after") shouldBe false
    }
}

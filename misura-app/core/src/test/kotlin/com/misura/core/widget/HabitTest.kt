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
    private fun spec(from: String = "04:00", until: String = "12:00", done: DoneRule = DoneRule(media = MediaRule(10)), whenDone: WhenDone = WhenDone.TICK) =
        HabitSpec(title = "Daily practice", target = Target.App(app), window = HabitWindow(from, until), done = done, whenDone = whenDone)
    private val installed = { p: String -> p == app }

    // The description (spec §6)
    @Test fun parsesTheSpecShape() {
        val h = parseHabit("""{ "kind": "habit", "title": "Daily practice", "target": {"type": "app", "pkg": "$app"},
            "window": { "from": "04:00", "until": "12:00" }, "done": { "media": { "minutes": 10 } }, "whenDone": "tick", "size": "medium" }""")
        h.title shouldBe "Daily practice"; h.app shouldBe app; h.done.media shouldBe MediaRule(10); h.size shouldBe Size.MEDIUM
        h.refusal(installed) shouldBe null
        parseHabit("""{ "kind": "habit", "title": "Stretch", "target": {"type": "app", "pkg": "$app"},
            "window": { "from": "18:00", "until": "04:00" }, "done": { "tap": true }, "whenDone": "hide", "size": "small" }""").let {
            it.done.tap shouldBe true; it.whenDone shouldBe WhenDone.HIDE; it.size shouldBe Size.SMALL; it.refusal(installed) shouldBe null
        }
    }

    @Test fun refusesWithAReason() {
        spec().copy(target = Target.App("not.installed")).refusal(installed)!! shouldContain "installed"
        spec().copy(target = Target.Settings(SettingsPage.WIFI)).refusal(installed)!! shouldContain "app"
        spec(done = DoneRule(media = MediaRule(0))).refusal(installed)!! shouldContain "1"
        spec(done = DoneRule(media = MediaRule(181))).refusal(installed)!! shouldContain "180"
        spec(done = DoneRule()).refusal(installed)!! shouldContain "one"
        spec(done = DoneRule(media = MediaRule(10), tap = true)).refusal(installed)!! shouldContain "one"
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
    @Test fun doneByMinutesListenedOrByTheMark() {
        spec().isDone(playedMs = 9.min, marked = false) shouldBe false
        spec().isDone(playedMs = 10.min, marked = false) shouldBe true
        spec().isDone(playedMs = 0, marked = true) shouldBe true
        spec(done = DoneRule(tap = true)).isDone(playedMs = 60.min, marked = false) shouldBe false
    }

    // Media minutes: playing intervals from state changes
    @Test fun minutesSumAcrossPausesAndSessions() {
        val t = MediaTally().playing(at(18, 7)).stopped(at(18, 7, 4), zone).playing(at(18, 7, 10)).playing(at(18, 7, 12)).stopped(at(18, 7, 16), zone)
        t.playedOn(LocalDate.of(2026, 12, 18), at(18, 8), zone) shouldBe 10.min
    }

    @Test fun anOpenIntervalCountsAtRefresh() {
        val t = MediaTally().playing(at(18, 7))
        t.playedOn(LocalDate.of(2026, 12, 18), at(18, 7, 11), zone) shouldBe 11.min
        t.stopped(at(18, 7, 30), zone).stopped(at(18, 9), zone).playedOn(LocalDate.of(2026, 12, 18), at(18, 10), zone) shouldBe 30.min
    }

    @Test fun anIntervalAcrossFourSplitsBetweenDays() {
        val t = MediaTally().playing(at(18, 3, 50)).stopped(at(18, 4, 20), zone)
        t.playedOn(LocalDate.of(2026, 12, 17), at(18, 5), zone) shouldBe 10.min
        t.playedOn(LocalDate.of(2026, 12, 18), at(18, 5), zone) shouldBe 20.min
    }

    @Test fun tallyKeepsAWeekOnly() {
        val t = MediaTally(days = mapOf("2026-12-01" to 5.min, "2026-12-17" to 3.min)).pruned(LocalDate.of(2026, 12, 18))
        t.days.keys shouldBe setOf("2026-12-17")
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
        spec().line(Size.MEDIUM, done = null, week = null) shouldBe "Today's session · 10 min"
        spec(done = DoneRule(tap = true)).line(Size.MEDIUM, done = null, week = null) shouldBe "Today"
        spec().line(Size.LARGE, done = null, week = Week(emptyList(), 3, 4)) shouldBe "3 of 4 days this week"
        spec().line(Size.MEDIUM, done = DoneLine("7:40", 12), week = null) shouldBe "Done today at 7:40 · 12 min"
        spec().line(Size.LARGE, done = DoneLine("7:40", null), week = Week(emptyList(), 4, 5)) shouldBe "Done today at 7:40"
    }
}

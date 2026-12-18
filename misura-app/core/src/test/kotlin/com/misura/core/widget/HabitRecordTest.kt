package com.misura.core.widget

import com.misura.core.shortcut.Target
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** The stored habit (id, on/off, hidden-until, done history) read against the clock and the day's listened time. */
class HabitRecordTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(d: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, d, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val spec = HabitSpec(title = "Daily practice", target = Target.App("com.example.audio"), window = HabitWindow("04:00", "12:00"), done = DoneRule(finish = true))
    private val rec = HabitRecord("w1", spec, createdAt = 0)

    @Test fun unfinishedInsideTheWindow() {
        rec.today(Evidence(), at(18, 9), zone).let { it.shows shouldBe true; it.done shouldBe false; it.urgency shouldBe at(18, 12) }
    }

    @Test fun listenedEnoughIsRecordedOnceWithTheTimeItWasSeen() {
        val finished = Evidence(finishedAt = at(18, 7, 32), finishedMs = 11 * 60_000L)
        val r = rec.withEvidence(finished, at(18, 7, 40), zone)
        r.done shouldBe listOf(DoneMark("2026-12-18", at(18, 7, 32), 11)) // when the session was finished, not when Misura looked
        r.withEvidence(finished, at(18, 8), zone) shouldBe r
        rec.withEvidence(Evidence(playedMs = 9 * 60_000L, durationMs = 20 * 60_000L, played = true), at(18, 7, 40), zone) shouldBe rec
        r.today(Evidence(), at(18, 9), zone).let { it.done shouldBe true; it.mark shouldBe r.done.single(); it.shows shouldBe true }
    }

    @Test fun yesterdaysMarkIsNotToday() {
        rec.markDone(at(17, 8), zone).today(Evidence(), at(18, 9), zone).done shouldBe false
    }

    @Test fun offOrHiddenNeverShows() {
        rec.copy(enabled = false).today(Evidence(), at(18, 9), zone).shows shouldBe false
        rec.hide(at(18, 9), zone).let { it.hiddenUntil shouldBe at(19, 4); it.today(Evidence(), at(18, 10), zone).shows shouldBe false; it.today(Evidence(), at(19, 5), zone).shows shouldBe true }
    }

    @Test fun hideWhenDoneIsGone() {
        rec.copy(spec = spec.copy(whenDone = WhenDone.HIDE)).markDone(at(18, 8), zone).today(Evidence(), at(18, 9), zone).shows shouldBe false
    }

    @Test fun historyKeepsTwoWeeks() {
        var r = rec
        for (d in 1..20) r = r.markDone(at(d, 9), zone)
        r.done.size shouldBe 14; r.done.last().day shouldBe "2026-12-20"
    }

    @Test fun weekReadsTheHistory() {
        rec.markDone(at(14, 9), zone).markDone(at(16, 9), zone).week(at(18, 9), zone, java.time.DayOfWeek.MONDAY).let { it.done shouldBe 2; it.of shouldBe 4 }
    }

    // Round 3: the week counts only days since the widget was made; on its first day the line is the day's minutes.
    @Test fun aWidgetMadeTodayCountsNoEarlierDays() {
        val made = HabitRecord("w2", spec.copy(size = Size.LARGE), createdAt = at(18, 8))
        made.week(at(18, 9), zone, java.time.DayOfWeek.MONDAY).let { it.done shouldBe 0; it.of shouldBe 0 }
        made.line(at(18, 9), zone, java.time.DayOfWeek.MONDAY, null) shouldBe "Today's session"
        made.week(at(20, 9), zone, java.time.DayOfWeek.MONDAY).of shouldBe 2
        made.line(at(20, 9), zone, java.time.DayOfWeek.MONDAY, null) shouldBe "0 of 2 days"
    }
}

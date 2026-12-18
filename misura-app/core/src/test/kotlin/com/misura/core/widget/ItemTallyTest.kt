package com.misura.core.widget

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

private val Int.min get() = this * 60_000L

/** 18 Dec (owner, Astra): done = one item's playing time today reached 90 % of its length. Only playing time counts, per item, per 04:00 day. */
class ItemTallyTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(d: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2026, 12, d, h, m, 0, 0, zone).toInstant().toEpochMilli()
    private val today = LocalDate.of(2026, 12, 18)

    @Test fun aFullPlayTicksAtNinetyPercent() {
        val t = ItemTally().playing("a", 20.min, at(18, 7), zone).stopped(at(18, 7, 20), zone)
        t.today(today, at(18, 8), zone).let { it.finished shouldBe true; it.finishedAt shouldBe at(18, 7, 18) }
    }

    @Test fun pausesAddUpForTheSameItem() {
        val t = ItemTally().playing("a", 20.min, at(18, 7), zone).stopped(at(18, 7, 10), zone).playing("a", 20.min, at(18, 9), zone).stopped(at(18, 9, 8), zone)
        t.today(today, at(18, 10), zone).let { it.finished shouldBe true; it.finishedAt shouldBe at(18, 9, 8) }
    }

    @Test fun seekingToTheEndDoesNotTick() {
        // Two minutes played, then a seek to the end (positions are never read): two minutes of a twenty-minute item.
        val t = ItemTally().playing("a", 20.min, at(18, 7), zone).stopped(at(18, 7, 2), zone)
        t.today(today, at(18, 8), zone).let { it.finished shouldBe false; it.playedMs shouldBe 2.min; it.durationMs shouldBe 20.min }
    }

    @Test fun halfYesterdayAndHalfTodayDoesNotTick() {
        val t = ItemTally().playing("a", 20.min, at(17, 21), zone).stopped(at(17, 21, 10), zone).playing("a", 20.min, at(18, 7), zone).stopped(at(18, 7, 10), zone)
        t.today(today, at(18, 8), zone).finished shouldBe false
        t.today(LocalDate.of(2026, 12, 17), at(18, 8), zone).finished shouldBe false
    }

    @Test fun switchingItemsWhilePlayingSplitsTheTime() {
        val t = ItemTally().playing("a", 20.min, at(18, 7), zone).playing("b", 10.min, at(18, 7, 12), zone).stopped(at(18, 7, 21), zone)
        t.items.getValue("a").days["2026-12-18"] shouldBe 12.min
        t.items.getValue("b").days["2026-12-18"] shouldBe 9.min
        t.today(today, at(18, 8), zone).let { it.finished shouldBe true; it.finishedAt shouldBe at(18, 7, 21) } // b reached 9 of 10
    }

    @Test fun aFinishStaysWhenTheNextItemStarts() {
        val t = ItemTally().playing("a", 10.min, at(18, 7), zone).playing("b", 30.min, at(18, 7, 10), zone)
        t.today(today, at(18, 7, 15), zone).let { it.finished shouldBe true; it.finishedAt shouldBe at(18, 7, 9) }
    }

    @Test fun anOpenIntervalCountsAtRefreshAndShowsProgress() {
        val t = ItemTally().playing("a", 20.min, at(18, 7), zone)
        t.today(today, at(18, 7, 12), zone).let { it.finished shouldBe false; it.playedMs shouldBe 12.min; it.durationMs shouldBe 20.min }
        t.today(today, at(18, 7, 19), zone).finished shouldBe true
    }

    @Test fun anItemWithoutALengthNeverTicksAndSaysSo() {
        val t = ItemTally().playing("a", null, at(18, 7), zone).stopped(at(18, 8), zone)
        t.today(today, at(18, 9), zone).let { it.finished shouldBe false; it.played shouldBe true; it.durationMs shouldBe null }
    }

    @Test fun anIntervalAcrossFourSplitsBetweenDays() {
        val t = ItemTally().playing("a", 20.min, at(18, 3, 50), zone).stopped(at(18, 4, 20), zone)
        t.items.getValue("a").days shouldBe mapOf("2026-12-17" to 10.min, "2026-12-18" to 20.min)
        t.today(today, at(18, 5), zone).finished shouldBe true // 20 of 20 today
    }

    @Test fun keepsAWeekOnly() {
        val t = ItemTally(items = mapOf("old" to ItemTally.Item(10.min, mapOf("2026-12-01" to 5.min)), "new" to ItemTally.Item(10.min, mapOf("2026-12-17" to 3.min)))).pruned(today)
        t.items.keys shouldBe setOf("new")
    }

    // Review (Codex P2): a length that arrives during play, or after the time was played, still counts.
    @Test fun aLengthLearnedDuringPlayStillTicks() {
        val t = ItemTally().playing("a", null, at(18, 7), zone).playing("a", 10.min, at(18, 7, 2), zone).stopped(at(18, 7, 10), zone)
        t.items.getValue("a").days["2026-12-18"] shouldBe 10.min
        t.today(today, at(18, 8), zone).finished shouldBe true
    }

    @Test fun aLengthLearnedAfterThePlayStillTicks() {
        val t = ItemTally().playing("a", null, at(18, 7), zone).stopped(at(18, 7, 9) + 30_000, zone)
            .playing("a", 10.min, at(18, 8), zone).stopped(at(18, 8) + 1_000, zone)
        t.today(today, at(18, 9), zone).finished shouldBe true
    }

    // Review (Codex P1): the open interval needs no stored entry for its item.
    @Test fun anOpenIntervalWithoutAStoredItemDoesNotBreak() {
        val open = ItemTally(current = "a", since = at(18, 7), currentMs = null)
        open.playing("a", 10.min, at(18, 7, 5), zone).stopped(at(18, 7, 10), zone).today(today, at(18, 8), zone).finished shouldBe true
    }
}

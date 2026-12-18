package com.misura.core.widget

import com.misura.core.widget.CandidateKind.HABIT
import com.misura.core.widget.CandidateKind.NEXT_UP
import com.misura.core.widget.Size.LARGE
import com.misura.core.widget.Size.MEDIUM
import com.misura.core.widget.Size.SMALL
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * The one allocator of Home's room (spec §3). Heights are in rows here: a line = 1, the next-up tile = 1 unless said, so
 * "the tile fits with n lines" reads as `space = n + 1`, exactly like `HomeTileShortcutsTest`'s `upTo(n)`.
 */
class HomeSurfaceTest {
    private fun room(space: Float, tasks: Int = 0, shortcuts: Int = 6, floor: Int = 3, margin: Float = 0f) =
        HomeRoom(space = space, row = 1f, margin = margin, tasks = tasks, shortcuts = shortcuts, floor = floor)
    private fun nextUp(urgency: Long = 10, tile: Float = 1f) = Candidate("next-up", NEXT_UP, urgency, done = false, tiles = mapOf(MEDIUM to tile), line = false)
    private fun habit(id: String = "h", urgency: Long = 20, done: Boolean = false, medium: Float? = 2f, large: Float? = null) =
        Candidate(id, HABIT, urgency, done, listOfNotNull(medium?.let { MEDIUM to it }, large?.let { LARGE to it }).toMap(), line = true)

    // Only next-up: every layout is today's (the old shortcutsBesideTile sweep, pinned).
    @Test fun onlyNextUpIsTodaysLayoutAcrossEveryHeight() {
        for (tasks in 0..6) for (kept in 0..6) for (floor in 0..4) for (space in 0..14) for (tile in listOf(1f, 2f, 3f)) {
            // Only what the line fit (homeFit) can hand over: tasks + kept within the six-line budget and the height.
            if (tasks + kept > 6 || tasks + kept > space) continue
            val s = homeSurface(room(space.toFloat(), tasks, kept, floor), listOf(nextUp(tile = tile)))
            val fits = { n: Int -> (tasks + n) * 1f + tile <= space }
            val todayKeep = run {
                val fl = minOf(floor, kept)
                if (kept <= fl || fits(kept) || !fits(fl)) kept else (kept downTo fl).first { fits(it) }
            }
            val todayTile = fits(todayKeep)
            s.shortcuts shouldBe todayKeep
            s.widgets shouldBe (if (todayTile) listOf(Placed("next-up", MEDIUM)) else emptyList())
        }
    }

    @Test fun nothingButShortcutsKeepsTheLineFit() {
        val s = homeSurface(room(4f, tasks = 1, shortcuts = 3), emptyList())
        s.shortcuts shouldBe 3; s.widgets shouldBe emptyList(); s.spare shouldBe 0f
    }

    // One slot (owner, 18 Dec): next-up holds it whenever it has something; the habit is a line right after the slot, before shortcuts.
    @Test fun withNextUpTheHabitIsALineRightAfterTheSlotBeforeShortcuts() {
        val s = homeSurface(room(30f), listOf(habit(urgency = 5, large = 3f), nextUp(urgency = 10)))
        s.widgets shouldBe listOf(Placed("next-up", MEDIUM), Placed("h", SMALL)); s.shortcuts shouldBe 5 // six-line budget: 3 + habit + 2
    }

    @Test fun withoutNextUpTheHabitTileTakesTheSlotAtItsOwnSize() {
        homeSurface(room(30f), listOf(habit(large = 3f))).widgets shouldBe listOf(Placed("h", LARGE))
        // Next-up gone again: the same habit takes the slot back at its own size.
        homeSurface(room(30f), listOf(habit(large = 3f), nextUp())).widgets.first() shouldBe Placed("next-up", MEDIUM)
    }

    @Test fun nextUpThatDoesNotFitLeavesTheSlotEmpty() {
        // Next-up wins the slot even when only the habit's tile would fit: no tile at all, the habit stays a line.
        val s = homeSurface(room(5f, shortcuts = 3), listOf(nextUp(tile = 3f), habit(medium = 1f)))
        s.widgets shouldBe listOf(Placed("h", SMALL))
    }

    @Test fun aDoneHabitTakesTheSlotOnlyWhenNoUnfinishedOneHasATile() {
        homeSurface(room(30f, shortcuts = 3), listOf(habit("d", 1, done = true), habit("u", 9))).widgets shouldBe
            listOf(Placed("u", MEDIUM), Placed("d", SMALL))
        homeSurface(room(30f, shortcuts = 3), listOf(habit("d", 1, done = true), habit("u", 9, medium = null))).widgets shouldBe
            listOf(Placed("d", MEDIUM), Placed("u", SMALL))
    }

    @Test fun linesAreUnfinishedByUrgencyThenDone() {
        homeSurface(room(30f, shortcuts = 0), listOf(nextUp(), habit("d", 1, done = true), habit("b", 7), habit("a", 6))).widgets shouldBe
            listOf(Placed("next-up", MEDIUM), Placed("a", SMALL), Placed("b", SMALL), Placed("d", SMALL))
    }

    @Test fun shortScreenHabitShrinksToItsLineBeforeNextUpGoes() {
        // 3 shortcuts + next-up tile (1) + habit line (1) = 5; the habit tile (2) would need 6.
        val s = homeSurface(room(5f), listOf(habit(urgency = 5), nextUp(urgency = 10)))
        s.widgets shouldBe listOf(Placed("next-up", MEDIUM), Placed("h", SMALL))
        s.shortcuts shouldBe 3
    }

    @Test fun nextUpYieldsLastOnlyWhenEvenItsTileCannotFit() {
        val s = homeSurface(room(4.5f), listOf(nextUp(tile = 2f), habit()))
        s.widgets shouldBe listOf(Placed("h", SMALL)); s.shortcuts shouldBe 3
    }

    @Test fun theFirstThreeShortcutsNeverMove() {
        val s = homeSurface(room(3f), listOf(nextUp(), habit()))
        s.shortcuts shouldBe 3; s.widgets shouldBe emptyList()
    }

    @Test fun unfinishedHabitTakesALineBeforeShortcutsFourToSix() {
        val s = homeSurface(room(6f), listOf(habit(medium = 9f)))
        s.widgets shouldBe listOf(Placed("h", SMALL)); s.shortcuts shouldBe 5 // six-line budget: 3 + habit + 2
    }

    @Test fun aDoneTickSinksBelowShortcuts() {
        val s = homeSurface(room(6f), listOf(habit(done = true, medium = 9f)))
        s.shortcuts shouldBe 6; s.widgets shouldBe emptyList()
        homeSurface(room(6f, shortcuts = 5), listOf(habit(done = true, medium = 9f))).widgets shouldBe listOf(Placed("h", SMALL))
    }

    @Test fun aDoneTileStillShowsFromSpareRoom() {
        val s = homeSurface(room(10f), listOf(habit(done = true)))
        s.shortcuts shouldBe 6; s.widgets shouldBe listOf(Placed("h", MEDIUM))
    }

    @Test fun oneTileTheMostUrgentOthersAsLines() {
        val s = homeSurface(room(30f, shortcuts = 3), listOf(habit("a", 5), habit("b", 6), habit("c", 7)))
        s.widgets shouldBe listOf(Placed("a", MEDIUM), Placed("b", SMALL), Placed("c", SMALL))
    }

    @Test fun largeShrinksToMediumBeforeItsLine() {
        homeSurface(room(30f), listOf(habit(large = 3f))).widgets shouldBe listOf(Placed("h", LARGE))
        homeSurface(room(6f, shortcuts = 3), listOf(habit(large = 4f))).widgets shouldBe listOf(Placed("h", MEDIUM))
    }

    @Test fun aSmallHabitStaysALine() {
        homeSurface(room(30f), listOf(habit(medium = null))).widgets shouldBe listOf(Placed("h", SMALL))
    }

    @Test fun sixTasksLeaveNoHabitLine() {
        homeSurface(room(30f, tasks = 6, shortcuts = 0), listOf(habit(medium = null))).widgets shouldBe emptyList()
        // Shrink before vanish reads both ways: with no line left, a habit that has a tile size takes it when the height holds it.
        homeSurface(room(30f, tasks = 6, shortcuts = 0), listOf(habit())).widgets shouldBe listOf(Placed("h", MEDIUM))
        homeSurface(room(7f, tasks = 6, shortcuts = 0), listOf(habit())).widgets shouldBe emptyList()
    }

    @Test fun sixTasksStillLeaveRoomForNextUpAsToday() {
        homeSurface(room(30f, tasks = 6, shortcuts = 0), listOf(nextUp())).widgets shouldBe listOf(Placed("next-up", MEDIUM))
    }

    @Test fun theMarginIsKeptBelowTilesOnly() {
        homeSurface(room(6f, shortcuts = 6, margin = 0.5f), emptyList()).shortcuts shouldBe 6
        homeSurface(room(5f, shortcuts = 4, margin = 0.5f), listOf(nextUp())).let { it.shortcuts shouldBe 3; it.widgets shouldBe listOf(Placed("next-up", MEDIUM)) }
    }

    @Test fun spareIsWhatIsLeftForTheFactsLine() {
        homeSurface(room(10f, shortcuts = 6, margin = 0.5f), listOf(nextUp())).spare shouldBe 2.5f
    }

    // Review round 1 (Codex P2): a line freed by growing one widget goes to a widget skipped earlier before shortcuts 4–6 take it.
    @Test fun aWidgetSkippedForWantOfALineIsRefitBeforeShortcutsFourToSix() {
        val s = homeSurface(room(30f, tasks = 2, shortcuts = 6), listOf(habit("a", 5), habit("b", 6, medium = null)))
        s.widgets shouldBe listOf(Placed("a", MEDIUM), Placed("b", SMALL)); s.shortcuts shouldBe 3
    }

    // Review round 1 (Codex P2): the widget being renamed is reserved as its line, whatever the room, like a renamed shortcut.
    @Test fun theWidgetBeingEditedKeepsItsLineWhateverTheRoom() {
        val editing = habit("e", 9).copy(editing = true)
        for (space in listOf(30f, 6f, 3f, 0f)) homeSurface(room(space, tasks = 3), listOf(editing, nextUp())).widgets.first { it.id == "e" } shouldBe Placed("e", SMALL)
        homeSurface(room(30f, tasks = 6, shortcuts = 0), listOf(editing)).widgets shouldBe listOf(Placed("e", SMALL))
    }

    @Test fun ordersBySoonerFirstIdBreaksTies() {
        homeSurface(room(30f, shortcuts = 3), listOf(habit("b", 5), habit("a", 5))).widgets shouldBe listOf(Placed("a", MEDIUM), Placed("b", SMALL))
    }
}

class NextUpUrgencyTest {
    private fun n(begin: Long, end: Long) = com.misura.core.nextup.NextUp(1, begin, com.misura.core.nextup.NextKind.TRAIN, false, "", "", "", null, "",
        com.misura.core.nextup.NextOpen.Event(1), null, estimatedBegin = begin, estimatedEnd = end)
    @Test fun startBeforeEndOnceUnderWay() {
        n(100, 200).urgency(50) shouldBe 100
        n(100, 200).urgency(100) shouldBe 200
    }
}

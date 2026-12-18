package com.misura.phone

import com.misura.core.widget.Candidate
import com.misura.core.widget.CandidateKind
import com.misura.core.widget.HomeRoom
import com.misura.core.widget.Size
import com.misura.core.widget.homeSurface
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which kept shortcuts stay beside the next-up tile (six shortcuts, 10 Dec; Codex P2 on order and the noted line), now through Home's
 * one allocator (18 Dec): Home's floor and keep rules around core's homeSurface. Rows are 1 high and the room holds every kept line;
 * the tile is as high as the room minus [upTo], so it fits with up to [upTo] lines. The expectations are the ones the old trade had.
 */
class HomeTileShortcutsTest {
    private val six = listOf("1", "2", "3", "4", "5", "6")
    private fun beside(fit: List<String>, noted: String?, upTo: Int?): List<String> {
        val space = fit.size.toFloat()
        val tile = listOfNotNull(upTo?.let { Candidate("next-up", CandidateKind.NEXT_UP, 0, false, mapOf(Size.MEDIUM to space - it), line = false) })
        val n = homeSurface(HomeRoom(space = space, row = 1f, margin = 0f, tasks = 0, shortcuts = fit.size,
            floor = shortcutFloor(fit, noted)), tile).shortcuts
        return keepShortcuts(fit, noted, n)
    }

    @Test fun tileFitsWithAllNothingGoes() = assertEquals(six, beside(six, null, 6))

    @Test fun newestGoFirstDownToThree() {
        assertEquals(listOf("1", "2", "3", "4"), beside(six, null, 4))
        assertEquals(listOf("1", "2", "3"), beside(six, null, 3))
    }

    @Test fun neverBelowThreeTheTileYieldsInstead() = assertEquals(six, beside(six, null, 2))

    @Test fun aNotedLineAfterTheThirdStaysAndTheFirstThreeToo() {
        assertEquals(listOf("1", "2", "3", "5"), beside(six, "5", 4))
        assertEquals(six, beside(six, "5", 3)) // three plus the noted one don't fit: the tile yields
    }

    @Test fun aNotedLineAmongTheFirstThreeKeepsTheOrder() = assertEquals(listOf("1", "2", "3"), beside(six, "1", 3))

    @Test fun noTileNothingChanges() = assertEquals(six, beside(six, null, null))

    @Test fun fewerThanThreeShortcutsAllStay() = assertEquals(listOf("1", "2"), beside(listOf("1", "2"), "2", 1))
}

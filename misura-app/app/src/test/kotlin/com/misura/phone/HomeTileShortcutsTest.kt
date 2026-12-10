package com.misura.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** Which kept shortcuts stay beside the next-up tile (six shortcuts, 10 Dec; Codex P2 on order and the noted line). */
class HomeTileShortcutsTest {
    private val six = listOf("1", "2", "3", "4", "5", "6")
    private fun upTo(n: Int): (Int) -> Boolean = { it <= n }

    @Test fun tileFitsWithAllNothingGoes() = assertEquals(six, shortcutsBesideTile(six, null, upTo(6)))

    @Test fun newestGoFirstDownToThree() {
        assertEquals(listOf("1", "2", "3", "4"), shortcutsBesideTile(six, null, upTo(4)))
        assertEquals(listOf("1", "2", "3"), shortcutsBesideTile(six, null, upTo(3)))
    }

    @Test fun neverBelowThreeTheTileYieldsInstead() = assertEquals(six, shortcutsBesideTile(six, null, upTo(2)))

    @Test fun aNotedLineAfterTheThirdStaysAndTheFirstThreeToo() {
        assertEquals(listOf("1", "2", "3", "5"), shortcutsBesideTile(six, "5", upTo(4)))
        assertEquals(six, shortcutsBesideTile(six, "5", upTo(3))) // three plus the noted one don't fit: the tile yields
    }

    @Test fun aNotedLineAmongTheFirstThreeKeepsTheOrder() = assertEquals(listOf("1", "2", "3"), shortcutsBesideTile(six, "1", upTo(3)))

    @Test fun noTileNothingChanges() = assertEquals(six, shortcutsBesideTile(six, null) { false })
}

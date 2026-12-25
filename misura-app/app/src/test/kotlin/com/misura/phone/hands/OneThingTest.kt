package com.misura.phone.hands

import io.kotest.matchers.shouldBe
import org.junit.Test

class OneThingTest {
    private fun b(l: Int, t: Int, r: Int, bt: Int) = intArrayOf(l, t, r, bt)

    /** Phone, 25 Dec (bounds from the log): after the scroll repair moved an episode up, its buttons named its title too and resolved to
     *  the whole row (0,1869,1080,2392) around the title's tile (42,1914,1038,2040); two tiles, so the repair gave up. One thing. */
    @Test fun aRowAroundTheTitleTileIsTheSameThing() {
        oneThing(listOf(b(42, 1914, 1038, 2040), b(0, 1869, 1080, 2392), b(0, 1869, 1080, 2392)))!!.toList() shouldBe listOf(42, 1914, 1038, 2040)
    }
    /** Codex: "Money" and "Money - 2011 Remaster" are two rows; neither holds the other, so nothing is picked (the model scrolls). */
    @Test fun twoRowsSideBySideAreTwoThings() {
        oneThing(listOf(b(0, 400, 1080, 560), b(0, 560, 1080, 720))) shouldBe null
        oneThing(emptyList()) shouldBe null
    }
}

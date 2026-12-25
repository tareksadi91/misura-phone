package com.misura.phone.hands

import io.kotest.matchers.shouldBe
import org.junit.Test

class PlainestTitleTest {
    private fun seen(i: Int, words: String) = Seen(i, words, intArrayOf(0, i * 100, 100, i * 100 + 50), false, words)

    /** Phone, 25 Dec: after the scroll repair moved an episode up, its buttons ("More options for <title>") matched too and gave a second
     *  tile, so the repair gave up. The title line itself is the one hit. */
    @Test fun theTitleLineWinsOverButtonsThatNameIt() {
        val s = listOf(seen(1, "Big Ideas Episode"), seen(2, "Download Big Ideas Episode"), seen(3, "More options for Big Ideas Episode"), seen(4, "Another show"))
        plainestTitleHits(s, "big ideas episode") { true }.map { it.index } shouldBe listOf(1)
    }
    @Test fun firstWordsStillMatchAndAFilteredOutElementDoesNotCount() {
        val s = listOf(seen(1, "Big Ideas Episode / 45 min"), seen(2, "Download Big Ideas Episode"))
        plainestTitleHits(s, "Big Ideas") { true }.map { it.index } shouldBe listOf(1)
        plainestTitleHits(s, "Big Ideas") { it.index != 1 }.map { it.index } shouldBe listOf(2)
        plainestTitleHits(s, "Nothing here") { true } shouldBe emptyList()
    }
}

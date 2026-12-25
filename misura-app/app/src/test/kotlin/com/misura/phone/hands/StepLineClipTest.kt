package com.misura.phone.hands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Step lines end on a whole word with "…" instead of stopping mid-word (owner, 25 Dec: "cut off… looks a bit broken"). */
class StepLineClipTest {
    private val goal = "the first 3 episodes of the Followed list under Podcasts on Home, any length"

    @Test fun longGoalEndsOnAWordWithAnEllipsis() {
        val line = clipWords(goal, 60)
        assertTrue(line, line.endsWith("…"))
        assertTrue(line, line.length <= 60)
        assertTrue(line, goal.startsWith(line.removeSuffix("…") + " ") || goal.startsWith(line.removeSuffix("…") + ","))
    }

    @Test fun shortTextStaysWhole() = assertEquals("find two episodes", clipWords("find two episodes", 60))

    @Test fun oneLongWordIsStillCut() = assertEquals("abcdefghi…", clipWords("abcdefghijklmnop", 10))
}

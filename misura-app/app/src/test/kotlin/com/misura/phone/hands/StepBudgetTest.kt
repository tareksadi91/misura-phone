package com.misura.phone.hands

import io.kotest.matchers.shouldBe
import org.junit.Test

/** Owner, 11 Dec: shopping runs that were still finding things stopped at a flat 25 steps. A run now goes on while it makes progress. */
class StepBudgetTest {
    @Test fun aRunWithoutProgressStopsAtItsPatience() {
        val b = StepBudget(patience = 25, ceiling = 60)
        (0 until 25).all { b.step(it, 0) } shouldBe true
        b.step(25, 0) shouldBe false
    }
    @Test fun eachNewThingGivesItsPatienceBackUpToTheCeiling() {
        val b = StepBudget(patience = 25, ceiling = 60)
        (0 until 22).forEach { b.step(it, 0) }
        b.step(22, 1) shouldBe true          // first thing at step 22 (Kleinanzeigen, 11 Dec)
        b.left(22) shouldBe 25
        b.step(46, 1) shouldBe true; b.step(47, 1) shouldBe false
        val c = StepBudget(patience = 25, ceiling = 60)
        (0 until 60).all { c.step(it, it) } shouldBe true
        c.step(60, 60) shouldBe false; c.left(59) shouldBe 1
    }
}

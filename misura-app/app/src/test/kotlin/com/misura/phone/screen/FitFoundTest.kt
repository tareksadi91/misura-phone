package com.misura.phone.screen

import io.kotest.matchers.shouldBe
import org.junit.Test

/** Real-scale mockup, owner's phone (11 Dec): carousel 366 dp with a 197 dp photo, map gap 9 dp. */
class FitFoundTest {
    private fun fit(available: Float, hasMap: Boolean = true) = fitFound(available, cards = 366f, photoFull = 197f, hasMap = hasMap)

    @Test fun theMapTakesWhatIsLeft() { fit(529f) shouldBe Fit(154f, 1f, 197f, 1f) } // one message waiting
    @Test fun theMapFadesBetween120And60AndNeverJumps() {
        fit(366f + 9f + 90f) shouldBe Fit(90f, .5f, 197f, 1f)
        fit(366f + 9f + 60f).mapAlpha shouldBe 0f
        fit(366f + 9f + 1f).map shouldBe 1f // still shrinking, not cut to 0
    }
    @Test fun photosShrinkTogetherOnlyOnceTheMapIsGone() { fit(320f) shouldBe Fit(0f, 0f, 151f, 1f) } // three messages
    @Test fun photosFadeBetween60And30() { fit(366f - 152f) shouldBe Fit(0f, 0f, 45f, .5f); fit(366f - 170f).photoAlpha shouldBe 0f }
    @Test fun neverNegative() { fit(10f) shouldBe Fit(0f, 0f, 0f, 0f) }
    @Test fun withoutAMapPhotosAreFirst() { fit(600f, hasMap = false) shouldBe Fit(0f, 0f, 197f, 1f); fit(320f, hasMap = false) shouldBe Fit(0f, 0f, 151f, 1f) }
}

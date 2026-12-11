package com.misura.phone.hands

import org.junit.Test

/** Phone, 11 Dec: asked to check Amazon for headphones, the hand went for "Buy New" and the gate asked the owner, who didn't know why. */
class HandPromptTest {
    @Test fun aFindOrCheckGoalNeverTapsABuyButton() {
        assert("When the goal only finds, checks or compares, never tap a button that buys, books, pays, reserves or adds to a cart" in HAND_PROMPT)
    }
}

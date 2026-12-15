package com.misura.phone.hands

import org.junit.Test

/** Phone, 11 Dec: asked to check Amazon for headphones, the hand went for "Buy New" and the gate asked the owner, who didn't know why. */
class HandPromptTest {
    @Test fun aFindOrCheckGoalNeverTapsABuyButton() {
        assert("When the goal only finds, checks or compares, never tap a button that buys, books, pays, reserves or adds to a cart" in HAND_PROMPT)
    }

    /** Walk 15 Dec: sending in a chat, the hand tapped a video attachment; its viewer took the sound and ended the live conversation. */
    @Test fun neverOpensMediaUnlessAsked() {
        assert("Never open an attachment, file, image, video or voice note, and never play anything, unless the goal asks for it" in HAND_PROMPT)
    }
}

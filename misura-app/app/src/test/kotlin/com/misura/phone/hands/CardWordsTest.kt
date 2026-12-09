package com.misura.phone.hands

import io.kotest.matchers.shouldBe
import org.junit.Test

class CardWordsTest {
    // A tester's Clock card read "tap “DELETE / Delete”?" (Nov 2026).
    @Test fun `text and label that differ only in case read as one word`() {
        cardWords("DELETE / Delete") shouldBe "Delete"
        cardWords("Send / Send message") shouldBe "Send / Send message"
        cardWords("Submit") shouldBe "Submit"
    }
}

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
    @Test fun `a button keeps its own words when they fit and a long label never gives a word picked out of it`() {
        buttonWord("Delete post") shouldBe "Delete post"
        buttonWord("Submit and pay") shouldBe "Submit and pay"
        buttonWord("Text note. Buy oat milk. ") shouldBe "Go ahead"
        buttonWord("Delete note: Call the landlord") shouldBe "Delete"
        buttonWord("Text note. Groceries for the weekend, then buy oat milk") shouldBe "Go ahead"
        buttonWord("DELETE / Delete") shouldBe "Delete"
    }
}

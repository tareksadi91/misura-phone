package com.misura.core.widget

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.time.LocalDateTime
import java.time.ZoneId

class AppEventsTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(s: String) = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val checkIn = appEvent("com.urbansportsclub", "check_in")!!
    // The pass as its window reads in tree order (phone, 23 Dec), with invented venue words.
    private fun pass(shown: String) = listOf("Navigate Up", "Share", "[member]", "Check-in:", shown, " · 03:15:23", "Venue", "Some Gym", "Activity", "Fitness")

    @Test fun theCheckInPassGivesTheTimeItShows() {
        checkIn.seenIn(pass("Dec 23, 15:55"), at("2026-12-23T19:11"), zone) shouldBe at("2026-12-23T15:55")
        // Reopened hours later: the same event, not a new one.
        checkIn.seenIn(pass("Dec 23, 15:55"), at("2026-12-23T22:40"), zone) shouldBe at("2026-12-23T15:55")
    }

    @Test fun noYearShownMeansTheLatestOneNotInTheFuture() {
        checkIn.seenIn(pass("Dec 31, 18:00"), at("2027-01-01T09:00"), zone) shouldBe at("2026-12-31T18:00")
        checkIn.seenIn(pass("Dec 23, 15:56"), at("2026-12-23T15:55"), zone) shouldBe at("2026-12-23T15:56") // a clock a minute apart
    }

    @Test fun otherScreensShowNoEvent() {
        checkIn.seenIn(listOf("Point at the QR code to scan", "Check in now by scanning this venue's QR code."), at("2026-12-23T19:11"), zone) shouldBe null
        checkIn.seenIn(pass("23. Dez., 15:55"), at("2026-12-23T19:11"), zone) shouldBe null // another app language: fails closed
        checkIn.seenIn(listOf("Check-in:"), at("2026-12-23T19:11"), zone) shouldBe null
    }

    @Test fun eventsAreLookedUpByAppAndId() {
        appEvent("com.urbansportsclub", "nope") shouldBe null
        appEvent("other.app", "check_in") shouldBe null
    }
}

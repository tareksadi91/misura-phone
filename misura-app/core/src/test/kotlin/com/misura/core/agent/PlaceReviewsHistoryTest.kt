package com.misura.core.agent

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

/** Reviews cost tokens once (14 Dec): the model reads them in the exchange that fetched them, never in a later one. */
class PlaceReviewsHistoryTest {
    private fun user(text: String) = Turn("user", buildJsonObject { put("role", "user"); put("parts", buildJsonArray { add(buildJsonObject { put("text", text) }) }) })
    private val found = Turn("user", Json.parseToJsonElement(
        """{"role":"user","parts":[{"functionResponse":{"name":"find_places","response":{"places":[{"placeId":"A","label":"Alpha","photos":[{"name":"p"}],"reviews":["Best flat white"],"distanceMeters":110}]}}}]}""").let { it as JsonObject })

    @Test fun reviewsAreVisibleRightAfterTheSearchAndGoneInLaterExchanges() {
        val sameExchange = forModel(listOf(user("nearest coffee"), found))
        sameExchange.last().toString().contains("Best flat white") shouldBe true
        sameExchange.last().toString().contains("\"photos\"") shouldBe false // photo references stay out, as before
        val later = forModel(listOf(user("nearest coffee"), found, user("and a bakery?")))
        later[1].toString().contains("Best flat white") shouldBe false
        later[1].toString().contains("distanceMeters") shouldBe true // the rest of the result stays
    }

    @Test fun storedHistoryStillHasTheReviewsAndFactsKeepTheirDistance() {
        placeFacts(listOf(user("x"), found))["A"]!!.distanceMeters shouldBe 110
    }

    @Test fun reasonsShowOnOtherCardsAndTheLineOnThePick() {
        val facts = mapOf("A" to PlaceFact("A", "Alpha", why = "old grounded"), "B" to PlaceFact("B", "Bravo", why = "old grounded"), "C" to PlaceFact("C", "Charlie", why = "old grounded"))
        val shown = reasonedFacts(facts, Places(listOf("A", "B", "C"), "A", "Alpha is the one.", mapOf("B" to "Great pretzels, few seats")))
        shown["A"]!!.why shouldBe "Alpha is the one."
        shown["B"]!!.why shouldBe "Great pretzels, few seats"
        shown["C"]!!.why shouldBe null
    }

    @Test fun distanceComesFromTheLatestResultIncludingNone() {
        val later = Turn("user", Json.parseToJsonElement("""{"role":"user","parts":[{"functionResponse":{"name":"find_places","response":{"places":[{"placeId":"A","label":"Alpha"}]}}}]}""") as JsonObject)
        placeFacts(listOf(user("x"), found, user("later"), later))["A"]!!.distanceMeters shouldBe null
    }
}

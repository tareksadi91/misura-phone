package com.misura.phone.voice.live

import io.kotest.matchers.shouldBe
import org.junit.Test

class VoiceKeywordsTest {
    @Test fun eachSourceHasItsCapDuplicatesGoAndTheWholeListStaysShort() {
        val places = (1..30).map { "Place $it" } + "Stachus"
        voiceKeywords(listOf(" Stachus ", "stachus", "Café  Frischhut", "x") to 3, listOf("STACHUS", "Wiebke") to 5).let {
            it shouldBe listOf("Stachus", "Café Frischhut", "Wiebke") // trimmed, spaces folded, one-letter and repeated names dropped
        }
        voiceKeywords(places to 20, listOf("Wiebke") to 12).size shouldBe 21
        voiceKeywords(places to 50, (1..30).map { "Name $it" } to 50).size shouldBe 40
        voiceKeywords(listOf("A".repeat(41)) to 5) shouldBe emptyList()
        // a name with a character the provider refuses would fail the whole voice session: it is left out, the rest stays
        voiceKeywords(listOf("Home > Work", "a<b", "x{y}", "Zeit für Brot & Co.", "O'Brien", "Saint-Denis") to 10) shouldBe listOf("Zeit für Brot & Co.", "O'Brien", "Saint-Denis")
    }
}

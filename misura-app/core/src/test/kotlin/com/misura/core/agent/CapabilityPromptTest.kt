package com.misura.core.agent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CapabilityPromptTest {
    @Test fun missingGoogleUsesInstalledMapsAndKeepsNativeLookupFirst() {
        val prompt = systemPrompt(null, setOf("find_places", "show_places", "directions"))
        prompt.contains("call show_places") shouldBe false
        prompt.contains("broad find_places search") shouldBe false
        prompt.contains("call directions with") shouldBe false
        prompt.contains("Want me to take you there?") shouldBe false
        prompt.contains("installed Maps") shouldBe true
        prompt.contains("call look_up once") shouldBe true
        prompt.contains("needs_browser") shouldBe true
        prompt.contains("Never open a browser") shouldBe false
        prompt.contains("lookup_id") shouldBe true
        prompt.contains("currently available find_places") shouldBe false
    }

    @Test fun configuredGoogleKeepsDirectToolsAndConditionalBrowserFallback() {
        val prompt = systemPrompt("Fixture briefing")
        prompt.contains("call show_places") shouldBe true
        prompt.contains("broad find_places search") shouldBe true
        prompt.contains("call directions with") shouldBe true
        // 4 Dec walk: one place found, no offer; the owner's later "navigate me there" left the thread. The offer keeps the yes in it.
        prompt.contains("Want me to take you there?") shouldBe true
        prompt.contains("needs_browser") shouldBe true
        prompt.contains("Never open a browser") shouldBe false
        prompt.contains("use find_places rather than look_up") shouldBe true
        prompt.contains("old failure does not describe this turn's access") shouldBe true
        prompt.contains("Never invent place IDs") shouldBe true
        prompt.endsWith("Fixture briefing") shouldBe true
    }

    /** Walk, 11 Dec: a question about a meeting went through the calendar and mail apps. A tool that has the answer comes first. */
    @Test fun aDirectToolComesBeforeDrivingAnApp() {
        val prompt = systemPrompt("Fixture briefing")
        assert("A tool that has what is asked comes first; use_app is only for what no tool can do." in prompt)
        assert("description and attendees" in prompt)
    }

    /** Phone, 11 Dec: Kleinanzeigen and Vinted found 4 things, Amazon then asked before a tap; after "no" only "Left it." showed. */
    @Test fun aNoAfterFindingThingsStillShowsThem() {
        assert("unless use_app already returned items for this request: then call show_items with them and the line \"Left it.\"" in systemPrompt("Fixture briefing"))
    }
}

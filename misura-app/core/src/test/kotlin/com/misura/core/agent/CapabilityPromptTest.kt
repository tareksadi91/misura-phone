package com.misura.core.agent

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CapabilityPromptTest {
    @Test fun missingGoogleUsesInstalledMapsAndKeepsNativeLookupFirst() {
        val prompt = systemPrompt(null, setOf("find_places", "show_places", "directions"))
        prompt.contains("call show_places") shouldBe false
        prompt.contains("Make one find_places search") shouldBe false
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
        prompt.contains("Make one find_places search") shouldBe true
        // 15 Dec walk: "cafes I might like" searched plain cafes; a "for me" ask carries one clear preference in that search.
        prompt.contains("one clear, established preference") shouldBe true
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
    /** Phone, 22 Dec: "three podcasts of the ones I follow" became a goal "Go to Your Library and filter to Podcasts": the main model chose
     *  the screens, so the hand never looked where new episodes are. A goal says what and why; the hand finds the way (Astra). */
    @Test fun aGoalSaysWhatToFindNotWhichScreensToOpen() {
        for (prompt in listOf(systemPrompt("Fixture briefing"), systemPrompt(null, setOf("find_places", "show_places", "directions")))) {
            prompt.contains("never which screens, tabs or menus to pass through on the way") shouldBe true
            // Codex P2: a screen the owner asked to end up on ("open my Library tab") is the request, not a route.
            prompt.contains("A screen the user named as where they want to end up stays in the goal") shouldBe true
            prompt.contains("a route you looked up for this phone goes in as given") shouldBe true
        }
    }
}

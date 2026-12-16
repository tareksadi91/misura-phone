package com.misura.phone.brain

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Three reads in a row each say which site they went to (owner, 16 Dec: "read the results page" three times read oddly). */
class ListingsLabelTest {
    private val tool = ListingsTool(null, ReadPages())
    private fun read(url: String) = buildJsonObject { put("url", JsonPrimitive(url)) }

    @Test fun eachReadNamesItsSite() {
        assertEquals("Reading kleinanzeigen.de", tool.label(read("https://www.kleinanzeigen.de/s-nothing-ear-3/k0")))
        assertEquals("Reading ebay.de", tool.label(read("https://www.ebay.de/sch/i.html?_nkw=nothing+ear+3")))
        val pick = buildJsonObject { put("url", JsonPrimitive("https://www.ebay.de/sch/i.html")); put("pick", JsonArray(emptyList())) }
        assertEquals("Checking listings from ebay.de", tool.label(pick))
    }

    @Test fun noReadableLinkKeepsThePlainLabel() {
        assertEquals("Reading that results page", tool.label(read("not a link")))
    }
}

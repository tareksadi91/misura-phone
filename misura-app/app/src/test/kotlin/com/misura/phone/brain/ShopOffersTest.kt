package com.misura.phone.brain

import com.misura.core.agent.*
import com.misura.phone.store.StorageCipher
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator

/**
 * shop_search / read_listings through the production route: Agent -> RouteTool -> tool -> Exa fixture (TinyHttp) -> itemFacts.
 * Every page, title, price, seller place and host here is invented (example.test); never paste a real listing.
 */
class ShopOffersTest {
    private val now = 1_700_000_000_000L
    private val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ aes }, {})
    private fun route(search: SearchProvider = SearchProvider.EXA, searchKey: String? = "fixture-exa-key") = ModelRoute(ModelProvider.VERTEX, "fixture-model", null,
        "fixture-hand", null, null, null, "fixture-google-token", "fixture-project", search, searchKey, false, false)
    private fun jpeg(tag: String) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + "IMG-$tag".toByteArray()
    private fun page(url: String, title: String, text: String, image: String? = null) = buildJsonObject {
        put("url", url); put("title", title); put("text", text); image?.let { put("image", it) }
    }
    private fun exa(results: List<JsonObject>, crawled: Set<String> = results.map { it.getValue("url").jsonPrimitive.content }.toSet()) = buildJsonObject {
        put("results", JsonArray(results)); put("statuses", buildJsonArray { results.forEach { r ->
            val u = r.getValue("url").jsonPrimitive.content
            add(buildJsonObject { put("id", u); put("status", "success"); put("source", if (u in crawled) "crawled" else "cached") }) } })
    }.toString()
    private fun JsonObject.urls() = getValue("urls").jsonArray.map { it.jsonPrimitive.content }

    private fun call(name: String, args: JsonObject): BrainReply {
        val content = buildJsonObject { put("role", "model"); putJsonArray("parts") { add(callPart(null, name, args)) } }
        return BrainReply.Calls(content, listOf(ToolCall(null, name, args)))
    }
    private class Store : SessionStore {
        val sessions = mutableMapOf<String, Session>(); val history = mutableMapOf<String, MutableList<Turn>>()
        override suspend fun load(id: String) = sessions[id]
        override suspend fun save(s: Session) { sessions[s.id] = s }
        override suspend fun turns(id: String) = history[id].orEmpty().toList()
        override suspend fun append(id: String, t: Turn) { history.getOrPut(id) { mutableListOf() }.add(t) }
        override suspend fun delete(id: String) { sessions.remove(id); history.remove(id) }
        override suspend fun recent(limit: Int) = sessions.values.take(limit)
    }
    private class Ran(val result: JsonObject, val items: Map<String, ItemFact>, val toolsOffered: List<String>)

    private suspend fun CoroutineScope.ask(exa: TinyHttp, dir: File, tool: String, args: JsonObject, route: ModelRoute = route()): Ran {
        val context = ModelRoutes({ route }, exa.base).capture()
        val offered = mutableListOf<String>()
        var round = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                if (round == 0) offered += tools.map { it.name }
                return if (round++ == 0) call(tool, args) else BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "done") } } }, "done")
            }
        }
        val store = Store()
        val agent = Agent(store, brain, shopTools(dir, cipher, exa.base) { now }, System::currentTimeMillis, this, turnContext = { context },
            unavailableTools = { shopUnavailable(ModelRouteContext.current().route) })
        val id = agent.start("a floor lamp", TurnOrigin.OWNER)
        withTimeout(10_000) { while (store.load(id)?.status == SessionStatus.THINKING) delay(10) }
        val turns = store.turns(id)
        val result = turns.flatMap { (it.content["parts"] as? JsonArray).orEmpty() }.mapNotNull { ((it as? JsonObject)?.get("functionResponse") as? JsonObject)?.get("response") as? JsonObject }.lastOrNull() ?: buildJsonObject { }
        return Ran(result, itemFacts(turns), offered)
    }
    private fun imageServer(image: (String) -> ByteArray?) = TinyHttp { r -> (if (image(r.path) != null) 200 else 404) to "" }.also { it.binaryFor = image }
    private fun tmp() = Files.createTempDirectory("shop").toFile()
    private fun photoOf(i: ItemFact) = i.photo?.let { cipher.decrypt(File(it).readBytes()) }

    private fun lampListing(img: String) = "# Floor lamp fixture\n\n## 94 € VB\n\nVersand ab 2,49 €\n\n12345 Examplestadt\n\nZustand Gut\n\nA lamp. $img"

    @Test fun searchTurnsEachPageIntoItsOwnOfferComparisonOrLead() = runBlocking<Unit> {
        imageServer { p -> if (p == "/lamp-1.jpg") jpeg("lamp-1") else null }.use { img ->
        val results = listOf(
            page("https://market.example.test/l/lamp-1", "Floor lamp fixture", lampListing(""), "${img.base}/lamp-1.jpg"),
            page("https://market.example.test/l/lamp-1#photos", "Floor lamp fixture", lampListing(""), "${img.base}/lamp-1.jpg"),   // same destination: one card
            page("https://market.example.test/l/lamp-2", "Brass lamp fixture", "# Brass lamp fixture\n\n## 90 € VB  130 €\n\nZustand Neuwertig", "${img.base}/missing.jpg"),
            page("https://shop.example.test/p/arc-lamp", "Arc lamp fixture", "Arc lamp fixture\nPrice 84,99 € incl. VAT\nIn stock, 84,99 €"),
            page("https://compare.example.test/c/lamp", "Lamp prices", "Lamp prices\n\nab 139,75 €\n\n30 Angebote\n\n149,00 € 155,50 €"),
            page("https://blog.example.test/best-lamps", "Best lamps", "Top picks 59,99 € and 129,99 €"))
        TinyHttp { r -> 200 to exa(results, crawled = results.map { it.getValue("url").jsonPrimitive.content }.filter { "shop.example" !in it }.toSet()) }.use { http ->
            val ran = ask(http, tmp(), "shop_search", buildJsonObject { put("query", "floor lamp") })
            val req = Json.parseToJsonElement(http.requests.single().body).jsonObject
            http.requests.single().path shouldBe "/search"
            http.requests.single().headers["x-api-key"] shouldBe "fixture-exa-key"
            req.getValue("contents").jsonObject.getValue("text").jsonObject.getValue("maxCharacters").jsonPrimitive.int shouldBe 4000
            req.getValue("contents").jsonObject.containsKey("maxAgeHours") shouldBe true

            val byUrl = ran.items.values.associateBy { it.url }
            byUrl.size shouldBe 4
            byUrl.getValue("https://market.example.test/l/lamp-1").let {
                listOf(it.price, it.source, it.condition, it.place, it.kind, it.checked) shouldBe listOf("94 € VB", "market.example.test", "Gut", "12345 Examplestadt", KIND_OFFER, now)
                photoOf(it)!!.contentEquals(jpeg("lamp-1")) shouldBe true
            }
            byUrl.getValue("https://market.example.test/l/lamp-2").let { listOf(it.price, it.condition, it.photo) shouldBe listOf("90 € VB", "Neuwertig", null) }
            byUrl.getValue("https://shop.example.test/p/arc-lamp").let { listOf(it.price, it.kind, it.checked) shouldBe listOf("84,99 €", KIND_OFFER, null) }
            byUrl.getValue("https://compare.example.test/c/lamp").let { listOf(it.price, it.kind, it.detail) shouldBe listOf("ab 139,75 €", KIND_COMPARISON, "30 Angebote") }
            ran.result.getValue("leads").jsonArray.map { it.jsonObject.getValue("url").jsonPrimitive.content } shouldBe listOf("https://blog.example.test/best-lamps")
            ran.items.keys.size shouldBe 4
        } }
    }

    @Test fun aPageWithSeveralPricesAndNoHeadingPriceIsALeadNeverACard() = runBlocking<Unit> {
        val results = listOf(page("https://shop.example.test/c/lamps", "Lamps", "Lamp A 19,99 €\nLamp B 49,00 €\nLamp C 120,00 €"))
        TinyHttp { 200 to exa(results) }.use { http ->
            val ran = ask(http, tmp(), "shop_search", buildJsonObject { put("query", "lamp") })
            ran.items shouldBe emptyMap()
            ran.result.getValue("leads").jsonArray.size shouldBe 1
        }
    }

    // Live check 13 Dec + Codex P2s: a monthly rate, two products' headings, a range, and an amount after "<digit> " are never a card's price.
    @Test fun aMonthlyRateTwoHeadingsARangeOrASplitNumberIsNeverAPrice() = runBlocking<Unit> {
        val results = listOf(
            page("https://compare.example.test/c/lamp", "Lamp prices", "Lamp prices\n\nAb 25,73 €/Mon.\n\n149,00 €\n\n155,00 €"),
            page("https://shop.example.test/two", "Two lamps", "# Lamp A\n\n## 40 €\n\n# Lamp B\n\n## 90 €"),
            page("https://shop.example.test/range", "Lamps", "Lamps from our range 40–90 €"),
            page("https://shop.example.test/split", "Lamp 3", "Fixture Lamp 3 149 €"))
        TinyHttp { 200 to exa(results) }.use { http ->
            val ran = ask(http, tmp(), "shop_search", buildJsonObject { put("query", "lamp") })
            ran.items shouldBe emptyMap()
            ran.result.getValue("leads").jsonArray.size shouldBe 4
        }
    }

    // Codex P2: a city results page is as deep as its listings ("/s-city/lamps/k0" vs "/l/lamp-1/ID-1"); its listings are still read.
    @Test fun aResultsPageAsDeepAsItsListingsStillGivesItsListings() = runBlocking<Unit> {
        val resultsPage = "https://market.example.test/s-city/lamps/k0"
        val links = (1..3).map { "https://market.example.test/l/lamp-$it/ID-$it" }
        val text = "# Lamps\n\n[Help](https://market.example.test/help)\n" + links.joinToString("\n") { "[Lamp]($it)" }
        TinyHttp { r ->
            val urls = Json.parseToJsonElement(r.body).jsonObject.urls()
            200 to if (urls == listOf(resultsPage)) exa(listOf(page(resultsPage, "Lamps", text)))
                else exa(urls.map { u -> page(u, "Lamp", "# Lamp\n\n## 20 € VB") })
        }.use { http ->
            val ran = ask(http, tmp(), "read_listings", buildJsonObject { put("url", resultsPage) })
            ran.items.values.map { it.url }.toSet() shouldBe links.toSet()
        }
    }

    @Test fun listingsReadFromAResultsPageKeepTheirOwnPriceLinkAndPhotoWhateverTheOrder() = runBlocking<Unit> {
        imageServer { p -> Regex("/(\\d+)\\.jpg").matchEntire(p)?.let { jpeg(it.groupValues[1]) } }.use { img ->
        val listing = { n: Int -> "https://market.example.test/l/lamp-$n/ID-$n" }
        val shuffled = listOf(7, 2, 11, 5, 1, 9, 3, 12, 6, 4, 10, 8)   // 12 links on the page: only the first ten (in page order) are read
        val resultsPage = "https://market.example.test/s-lamps/k0"
        val text = "# Lamps\n\n" + shuffled.joinToString("\n") { "[Lamp $it](${listing(it)})" } +
            "\n[About](https://market.example.test/about)\n[Elsewhere](https://other.example.test/l/x/1)\n[Self](https://market.example.test/s-lamps/k0)"
        TinyHttp { r ->
            val urls = Json.parseToJsonElement(r.body).jsonObject.urls()
            200 to if (urls == listOf(resultsPage)) exa(listOf(page(resultsPage, "Lamps", text)))
                else exa(urls.reversed().map { u -> val n = Regex("lamp-(\\d+)").find(u)!!.groupValues[1].toInt()
                    page(u, "Lamp $n", "# Lamp $n\n\n## ${10 + n} € VB\n\nZustand Gut\n\n${"%05d".format(n)} Examplestadt", "${img.base}/$n.jpg") })
        }.use { http ->
            val ran = ask(http, tmp(), "read_listings", buildJsonObject { put("url", resultsPage) })
            http.requests.size shouldBe 2
            Json.parseToJsonElement(http.requests[0].body).jsonObject.getValue("maxAgeHours").jsonPrimitive.int shouldBe 0
            Json.parseToJsonElement(http.requests[1].body).jsonObject.urls() shouldBe shuffled.take(10).map(listing)
            ran.items.size shouldBe 10
            ran.items.values.forEach { i ->
                val n = Regex("lamp-(\\d+)").find(i.url!!)!!.groupValues[1].toInt()
                listOf(i.price, i.title, i.place, i.checked) shouldBe listOf("${10 + n} € VB", "Lamp $n", "${"%05d".format(n)} Examplestadt", now)
                photoOf(i)!!.contentEquals(jpeg("$n")) shouldBe true
            }
        } }
    }

    @Test fun aResultsPageWithNoListingLinksSendsTheModelToTheApp() = runBlocking<Unit> {
        val p = "https://market.example.test/s-lamps/k0"
        TinyHttp { 200 to exa(listOf(page(p, "Lamps", "# Lamps\n\nNothing to click here."))) }.use { http ->
            val ran = ask(http, tmp(), "read_listings", buildJsonObject { put("url", p) })
            ran.result.getValue("error").jsonPrimitive.content shouldContain "use the app"
            ran.items shouldBe emptyMap()
            http.requests.size shouldBe 1
        }
    }

    @Test fun theToolsAreOfferedOnlyWhenTheSelectedSearchIsExaWithAKey() = runBlocking<Unit> {
        TinyHttp { 200 to exa(emptyList()) }.use { http ->
            val shop = setOf("shop_search", "read_listings")
            shop.all { it in ask(http, tmp(), "shop_search", buildJsonObject { put("query", "x") }).toolsOffered } shouldBe true
            for (r in listOf(route(SearchProvider.TAVILY, "k"), route(SearchProvider.NATIVE, null), route(SearchProvider.EXA, "  ")))
                ask(http, tmp(), "shop_search", buildJsonObject { put("query", "x") }, r).toolsOffered.none { it in shop } shouldBe true
        }
    }

    // The card's last line: a web find says where it was read, in what shape and place, and (only if read fresh) when; an app find says its app.
    @Test fun aWebCardsSourceLineNamesSourceConditionPlaceAndCheckTime() {
        val zone = java.time.ZoneId.of("UTC")
        val web = ItemFact("w", "Lamp", url = "https://market.example.test/l/1", source = "market.example.test", condition = "Gut", place = "12345 Examplestadt", checked = 1_700_000_000_000L)
        com.misura.phone.screen.itemSourceLine(web, zone) shouldBe "market.example.test · Gut · 12345 Examplestadt · checked 22:13"
        com.misura.phone.screen.itemSourceLine(web.copy(condition = null, place = null, checked = null), zone) shouldBe "market.example.test"
        com.misura.phone.screen.itemSourceLine(ItemFact("a", "Jacket", app = "Fixture app", pkg = "com.example.shop"), zone) shouldBe "Fixture app"
    }
}

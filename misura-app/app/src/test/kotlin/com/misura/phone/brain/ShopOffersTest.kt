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
 * read_listings through the production route: Agent -> RouteTool -> tool -> Exa fixture (TinyHttp) -> itemFacts.
 * The page texts copy the SHAPE of real Exa `/contents` answers with inline links (14 Dec: a headings marketplace, a bullets marketplace,
 * a link-label marketplace, a page with no listing links); every title, price, place and host is invented (example.test). Never paste a real listing.
 */
class ShopOffersTest {
    private val now = 1_700_000_000_000L
    private val aes = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ aes }, {})
    private fun route(search: SearchProvider = SearchProvider.EXA, searchKey: String? = "fixture-exa-key") = ModelRoute(ModelProvider.VERTEX, "fixture-model", null,
        "fixture-hand", null, null, null, "fixture-google-token", "fixture-project", search, searchKey, false, false)
    private fun jpeg(tag: String) = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + "IMG-$tag".toByteArray()
    private fun body(r: TinyHttp.Req) = Json.parseToJsonElement(r.body).jsonObject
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
    private class Ran(val results: List<JsonObject>, val items: Map<String, ItemFact>, val toolsOffered: List<String>, val log: List<String>)

    private fun resultsOf(turns: List<Turn>) = turns.flatMap { (it.content["parts"] as? JsonArray).orEmpty() }
        .mapNotNull { ((it as? JsonObject)?.get("functionResponse") as? JsonObject)?.get("response") as? JsonObject }
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    /** One conversation: round n makes calls[n] (built from the tool results so far), then the model says "done". */
    private suspend fun CoroutineScope.ask(exa: TinyHttp, dir: File, calls: List<(List<JsonObject>) -> Pair<String, JsonObject>>, route: ModelRoute = route()): Ran {
        val context = ModelRoutes({ route }, exa.base).capture()
        val offered = mutableListOf<String>()
        var round = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                if (round == 0) offered += tools.map { it.name }
                val c = calls.getOrNull(round++)?.invoke(resultsOf(turns))
                return if (c != null) call(c.first, c.second) else BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "done") } } }, "done")
            }
        }
        val store = Store()
        val log = java.util.concurrent.CopyOnWriteArrayList<String>()
        val agent = Agent(store, brain, shopTools(dir, cipher, exa.base, now = { now }, log = { log += it }), System::currentTimeMillis, this, turnContext = { context },
            unavailableTools = { shopUnavailable(ModelRouteContext.current().route) })
        val id = agent.start("find me a used floor lamp", TurnOrigin.OWNER)
        withTimeout(10_000) { while (store.load(id)?.status == SessionStatus.THINKING) delay(10) }
        val turns = store.turns(id)
        return Ran(resultsOf(turns), itemFacts(turns), offered, log.toList())
    }
    private fun tmp() = Files.createTempDirectory("shop").toFile()
    private fun photoOf(i: ItemFact) = i.photo?.let { cipher.decrypt(File(it).readBytes()) }
    private fun read(url: String): (List<JsonObject>) -> Pair<String, JsonObject> = { READ_LISTINGS to buildJsonObject { put("url", url) } }
    /** A pick on the [which]-th successful read of this conversation (-1 = the latest), named by its read id. */
    private fun pick(url: String, vararg picks: JsonObject, which: Int = -1): (List<JsonObject>) -> Pair<String, JsonObject> = { rs ->
        val reads = rs.mapNotNull { it.str("read") }
        READ_LISTINGS to buildJsonObject { put("url", url); (if (which < 0) reads.lastOrNull() else reads.getOrNull(which))?.let { put("read", it) }; putJsonArray("pick") { picks.forEach { add(it) } } }
    }
    /** [title] is what a model might still send: the card never takes it (its title is the block's own). */
    private fun p(block: Int, title: String, price: String? = null, url: String? = null) = buildJsonObject {
        put("block", block); put("title", title); price?.let { put("price", it) }; url?.let { put("url", it) }
    }

    /**
     * Exa fixture: the results page for the first call (one `/contents`, crawled), then the batched photo call for the picked listings,
     * answered in reverse order; [noImage] answers without an image.
     */
    private fun exa(page: String, text: String, img: String, noImage: Set<String> = emptySet()) = TinyHttp { r ->
        val urls = body(r).urls()
        200 to buildJsonObject {
            if (urls == listOf(page)) {
                putJsonArray("results") { addJsonObject { put("id", page); put("url", page); put("title", "Results"); put("text", text); put("image", "$img/logo.jpg") } }
                putJsonArray("statuses") { addJsonObject { put("id", page); put("status", "success"); put("source", "crawled") } }
            } else putJsonArray("results") { urls.reversed().forEach { u -> addJsonObject {
                put("id", u); put("url", u); put("title", "Listing"); put("text", "x")
                if (u !in noImage) put("image", "$img/" + u.substringAfterLast('/').substringBefore('?') + ".jpg")
            } } }
        }.toString()
    }
    private fun images() = TinyHttp { r -> (if (r.path.endsWith(".jpg")) 200 else 404) to "" }.also { s -> s.binaryFor = { path -> jpeg(path.removePrefix("/").removeSuffix(".jpg")) } }

    // Headings marketplace: "### [title](link)" per listing, a photo-count bullet and the place before each heading, an old price under the asking one.
    private val headingsPage = "https://market-a.example.test/s-floor-lamp/k0"
    private val headingsText = """
        Floor lamp market-a.example.test

        # 1 - 3 von 3 Ergebnissen für „floor lamp“

        ## Ergebnisse

        - [3](https://market-a.example.test/s-anzeige/floor-lamp-brass/1001-1)

        12345 Examplestadt 10.12.2026

        ### [Floor lamp brass](https://market-a.example.test/s-anzeige/floor-lamp-brass/1001-1)

        - Marke: Fixture - Farbe: Gold Die Lampe ist kaum benutzt...

        60 € VB

        Direkt kaufen Versand möglich
        - [2](https://market-a.example.test/s-anzeige/tausche-floor-lamp/1002-1)

        23456 Otherstadt 07.12.2026

        ### [Tausche floor lamp gegen Sofa](https://market-a.example.test/s-anzeige/tausche-floor-lamp/1002-1)

        Ich tausche meine Lampe gegen ein kleines Sofa...
        - [4](https://market-a.example.test/s-anzeige/floor-lamp-arc/1003-1)

        34567 Thirdstadt 17.11.2026

        ### [Floor lamp arc](https://market-a.example.test/s-anzeige/floor-lamp-arc/1003-1)

        Bogenlampe, wenig benutzt...

        90 € VB

        130 €

        Direkt kaufen Versand möglich

        Copyright © 2005-2026 Fixture B.V.
    """.trimIndent()

    // Bullets marketplace: one top-level bullet per listing, review links inside it, a price range, shipping text, a "just listed" bullet above its title link.
    private val bulletsPage = "https://shop-b.example.test/sch/i.html?_nkw=floor+lamp"
    private val bulletsText = """
        Floor lamp kaufen | Fixture

        - [Floor lamp Messing 150 cm](https://shop-b.example.test/itm/2001)

        LAMP BRASS

        Gebraucht | Gewerblich

        [4.0 von 5 Sternen.](https://shop-b.example.test/p/77?iid=2001#UserReviews)

        [1 Produktbewertung - Floor lamp Messing 150 cm](https://shop-b.example.test/p/77?iid=2001#UserReviews)

        EUR 50,15 Sofort-Kaufen Gratis Lieferung

        fixture-seller 99,4% positiv (2.569)

        Weitere Optionen
        - [Floor lamp Schwarz gereinigt](https://shop-b.example.test/itm/2002)

        Gebraucht | Privat

        EUR 19,99 bis EUR 27,99 Sofort-Kaufen Gratis Lieferung

        Weitere Optionen
        - GERADE EINGESTELLT

        [Floor lamp Weiß](https://shop-b.example.test/itm/2003)

        Neu (Sonstige) | Privat

        EUR 93,00 0 Gebote oder Preisvorschlag +EUR 6,99 Lieferung

        Weitere Optionen
    """.trimIndent()

    // Link-label marketplace: no repeated headings or bullets; each listing is one link whose label holds title and both amounts, the amounts repeated outside it.
    private val labelsPage = "https://market-c.example.test/catalog?search_text=floor%20lamp"
    private val labelsText = """
        Items | Fixture

        # Items

        Search results

        [,, Floor lamp linen, brand: Fixture, condition: Very good, 30.00 €, 32.20 €](https://market-c.example.test/items/3001-floor-lamp-linen?referrer=catalog)

        Fixture

        Very good

        €30.00

        €32.20 incl.

        [,, Floor lamp oak, brand: Fixture, condition: Good, 45.00 €, 48.10 €](https://market-c.example.test/items/3002-floor-lamp-oak?referrer=catalog)

        Fixture

        Good

        €45.00

        €48.10 incl.
    """.trimIndent()

    // No listing links: a gallery of prices with no destination, and listing links with no price.
    private val noLinksPage = "https://market-d.example.test/suche/?keywords=floor+lamp"
    private val noLinksText = """
        Kostenlose Kleinanzeigen | Fixture

        ## Kleinanzeigen Galerie

        Floor lamp vintage

        30 € Festpreis

        1.100 € VB

        - [Verschenken](https://market-d.example.test/verschenken/)
        - [Tauschbörse](https://market-d.example.test/tauschen/)

        ## Neueste Kleinanzeigen

        - [Lamp shade 1 min.](https://market-d.example.test/a/1/)
        - [Other thing 2 min.](https://market-d.example.test/a/2/)

        ## Tipps

        Text about the site.
    """.trimIndent()

    private data class Card(val title: String, val price: String?, val url: String?)
    private fun Ran.cards() = items.values.map { Card(it.title, it.price, it.url) }.toSet()

    @Test fun onlyListingsWithTheirOwnPriceAndDestinationBecomeCards() = runBlocking<Unit> {
        images().use { img ->
            // Headings: a priceless swap listing never borrows the next listing's price; the arc lamp keeps its asking price beside its old one.
            exa(headingsPage, headingsText, img.base, noImage = setOf("https://market-a.example.test/s-anzeige/floor-lamp-arc/1003-1")).use { http ->
                val ran = ask(http, tmp(), listOf(read(headingsPage), pick(headingsPage,
                    p(1, "Floor lamp brass", "60 € VB"),
                    p(2, "Tausche floor lamp gegen Sofa", "90 € VB"),   // the next listing's price: refused
                    p(2, "Tausche floor lamp gegen Sofa"),             // no price shown: a card that says so
                    p(3, "Floor lamp arc", "90 € VB"))))
                http.requests.size shouldBe 2
                body(http.requests[0]).let { b ->
                    b.urls() shouldBe listOf(headingsPage)
                    b.getValue("livecrawl").jsonPrimitive.content shouldBe "always"
                    b.getValue("text").jsonObject.getValue("linkStyle").jsonPrimitive.content shouldBe "full"
                }
                body(http.requests[1]).urls() shouldBe listOf("https://market-a.example.test/s-anzeige/floor-lamp-brass/1001-1",
                    "https://market-a.example.test/s-anzeige/tausche-floor-lamp/1002-1", "https://market-a.example.test/s-anzeige/floor-lamp-arc/1003-1")
                ran.results.first().toString() shouldContain "Floor lamp brass"   // the model sees the numbered blocks
                ran.cards() shouldBe setOf(
                    Card("Floor lamp brass", "60 € VB", "https://market-a.example.test/s-anzeige/floor-lamp-brass/1001-1"),
                    Card("Tausche floor lamp gegen Sofa", null, "https://market-a.example.test/s-anzeige/tausche-floor-lamp/1002-1"),
                    Card("Floor lamp arc", "90 € VB", "https://market-a.example.test/s-anzeige/floor-lamp-arc/1003-1"))
                ran.results.last().getValue("refused").jsonArray.single().jsonObject.getValue("why").jsonPrimitive.content shouldContain "Ich tausche meine Lampe"
                val byUrl = ran.items.values.associateBy { it.url }
                photoOf(byUrl.getValue("https://market-a.example.test/s-anzeige/floor-lamp-brass/1001-1"))!!.contentEquals(jpeg("1001-1")) shouldBe true
                photoOf(byUrl.getValue("https://market-a.example.test/s-anzeige/tausche-floor-lamp/1002-1"))!!.contentEquals(jpeg("1002-1")) shouldBe true
                byUrl.getValue("https://market-a.example.test/s-anzeige/floor-lamp-arc/1003-1").photo shouldBe null   // no image: no photo, never a neighbour's
                ran.items.values.all { it.checked == now && it.source == "market-a.example.test" } shouldBe true
            }
            // Bullets: the review link is not the listing's destination, one end of a range is not a price, the whole range is.
            exa(bulletsPage, bulletsText, img.base).use { http ->
                val ran = ask(http, tmp(), listOf(read(bulletsPage), pick(bulletsPage,
                    p(1, "Floor lamp Messing 150 cm", "EUR 50,15", url = "https://shop-b.example.test/p/77?iid=2001#UserReviews"),
                    p(1, "Floor lamp Messing 150 cm", "EUR 50,15"),
                    p(2, "Floor lamp Schwarz gereinigt", "EUR 19,99"),
                    p(2, "Floor lamp Schwarz gereinigt", "EUR 19,99 bis EUR 27,99"),
                    p(3, "Floor lamp Weiß", "EUR 50,15"),               // block 1's price: refused
                    p(3, "Floor lamp Weiß", "EUR 93,00", url = "https://shop-b.example.test/itm/2003"))))
                ran.cards() shouldBe setOf(
                    Card("Floor lamp Messing 150 cm", "EUR 50,15", "https://shop-b.example.test/itm/2001"),
                    Card("Floor lamp Schwarz gereinigt", "EUR 19,99 bis EUR 27,99", "https://shop-b.example.test/itm/2002"),
                    Card("Floor lamp Weiß", "EUR 93,00", "https://shop-b.example.test/itm/2003"))
                ran.results.last().getValue("refused").jsonArray.size shouldBe 3
                body(http.requests[1]).urls() shouldBe listOf("https://shop-b.example.test/itm/2001", "https://shop-b.example.test/itm/2002", "https://shop-b.example.test/itm/2003")
                ran.items.values.forEach { photoOf(it)!!.contentEquals(jpeg(it.url!!.substringAfterLast('/'))) shouldBe true }
            }
            // Link labels: the price must be inside the listing's own label ("30.00 €"), not the copy under it ("€30.00"), and never the other listing's.
            exa(labelsPage, labelsText, img.base).use { http ->
                val ran = ask(http, tmp(), listOf(read(labelsPage), pick(labelsPage,
                    p(1, "Floor lamp linen", "€30.00"),
                    p(1, "Floor lamp linen", "30.00 €"),
                    p(2, "Floor lamp oak", "30.00 €"),
                    p(2, "Floor lamp oak", "45.00 €"))))
                ran.cards() shouldBe setOf(
                    Card("Floor lamp linen", "30.00 €", "https://market-c.example.test/items/3001-floor-lamp-linen?referrer=catalog"),
                    Card("Floor lamp oak", "45.00 €", "https://market-c.example.test/items/3002-floor-lamp-oak?referrer=catalog"))
            }
            // No listing has a destination of its own: no blocks, no cards, the model is sent to the app, no photo call.
            exa(noLinksPage, noLinksText, img.base).use { http ->
                val ran = ask(http, tmp(), listOf(read(noLinksPage), pick(noLinksPage, p(1, "Floor lamp vintage", "30 € Festpreis"))))
                ran.results.first().getValue("error").jsonPrimitive.content shouldContain "use the app"
                ran.items shouldBe emptyMap()
                http.requests.size shouldBe 1
            }
        }
    }

    // Codex P2 (rebuild review): the model's own words for the title dropped the variant ("…3a") or the accessory ("Boîtier …"); the card's title is the block's own.
    @Test fun aCardsTitleIsTheListingsOwnNeverTheModelsWords() = runBlocking<Unit> {
        images().use { img ->
            val page = "https://market-a.example.test/s-fixture-lamp-3/k0"
            val text = "# 1 - 2 von 2\n\n## Ergebnisse\n\n### [Fixture lamp 3a](https://market-a.example.test/s-anzeige/fixture-lamp-3a/4001-1)\n\nKaum benutzt...\n\n85 € VB\n\n" +
                "### [Fixture lamp 3](https://market-a.example.test/s-anzeige/fixture-lamp-3/4002-1)\n\nWie neu...\n\n95 € VB"
            exa(page, text, img.base).use { http ->
                ask(http, tmp(), listOf(read(page), pick(page, p(1, "Fixture lamp 3", "85 € VB")))).cards() shouldBe
                    setOf(Card("Fixture lamp 3a", "85 € VB", "https://market-a.example.test/s-anzeige/fixture-lamp-3a/4001-1"))
            }
            val labels = "https://market-c.example.test/catalog?search_text=fixture%20lamp%203"
            val ltext = "# Items\n\n[,, Fixture lamp 3 Boîtier, brand: Fixture, condition: Very good, 30.00 €, 32.20 €](https://market-c.example.test/items/5001-boitier?referrer=catalog)\n\n€30.00"
            exa(labels, ltext, img.base).use { http ->
                ask(http, tmp(), listOf(read(labels), pick(labels, p(1, "Fixture lamp 3", "30.00 €")))).cards().map { it.title } shouldBe
                    listOf("Fixture lamp 3 Boîtier")
            }
        }
    }

    // Phone run 14 Dec (M0 60): on the link-label shape the card's title was the whole label, facts and prices included. It is the label's first part.
    @Test fun aLinkLabelsTitleIsItsFirstPartNotTheWholeLabel() = runBlocking<Unit> {
        images().use { img ->
            val page = "https://market-c.example.test/catalog?search_text=fixture%20ear%203"
            val text = "# Items\n\nSearch results\n\n[,,Écouteurs intra Fixture Ear (3), brand: Fixture, condition: Very good, 90.00 €, 95.20 €](https://market-c.example.test/items/6001-ecouteurs?referrer=catalog)\n\nFixture\n\nVery good\n\n€90.00\n\n€95.20 incl.\n\n" +
                "[,, Fixture Ear (3) Bianche - Pari al Nuovo, brand: Fixture, condition: Very good, 110.00 €, 116.20 €](https://market-c.example.test/items/6002-bianche?referrer=catalog)\n\n€110.00"
            exa(page, text, img.base).use { http ->
                ask(http, tmp(), listOf(read(page), pick(page, p(1, "x", "90.00 €"), p(2, "x", "110.00 €")))).cards() shouldBe setOf(
                    Card("Écouteurs intra Fixture Ear (3)", "90.00 €", "https://market-c.example.test/items/6001-ecouteurs?referrer=catalog"),
                    Card("Fixture Ear (3) Bianche - Pari al Nuovo", "110.00 €", "https://market-c.example.test/items/6002-bianche?referrer=catalog"))
            }
        }
    }

    // Phone run 14 Dec: the trace said only the result's keys. Each read and pick now leaves one word-free line: host, shape, counts, why-codes; never page words.
    @Test fun readsAndPicksLeaveAWordFreeTraceLine() = runBlocking<Unit> {
        images().use { img ->
            exa(bulletsPage, bulletsText, img.base).use { http ->
                val ran = ask(http, tmp(), listOf(read(bulletsPage), pick(bulletsPage,
                    p(1, "x", "EUR 50,15", url = "https://shop-b.example.test/p/77?iid=2001#UserReviews"),
                    p(1, "x", "EUR 50,15"), p(2, "x", "EUR 19,99"), p(2, "x", "EUR 19,99 bis EUR 27,99"), p(3, "x", "EUR 50,15"), p(3, "x", "EUR 93,00")),
                    pick(bulletsPage, p(1, "x", "EUR 50,15"), which = 5)))
                ran.log shouldBe listOf(
                    "read_listings read host=shop-b.example.test shape=bullets blocks=3 shown=3 crawled=true",
                    "read_listings pick sent=6 kept=3 refused=3 why=url_mismatch,range_part,price_not_in_block photos=3",
                    "read_listings pick sent=1 kept=0 refused=1 why=no_read")
                val words = Regex("[a-z]+").findAll(bulletsText.lowercase()).map { it.value }.filter { it.length > 3 }.toSet() - setOf("shop", "example", "test", "https")
                ran.log.forEach { line -> words.filter { it in line.lowercase() }.filter { w -> line.lowercase().split(Regex("[^a-z_]+")).contains(w) } shouldBe emptyList() }
                ran.log.none { "€" in it || "EUR" in it || "lamp" in it.lowercase() || "nkw" in it } shouldBe true
            }
        }
    }

    // Codex P2 (rebuild review): a pick is checked only against the read it names; reading the page again replaces that read, a failed read leaves none.
    @Test fun aPickCountsOnlyOnTheReadItNames() = runBlocking<Unit> {
        images().use { img ->
            val page = "https://market-a.example.test/s-lamp/k0"
            fun v(n: Int) = "## Ergebnisse\n\n### [Lamp](https://market-a.example.test/s-anzeige/lamp/$n)\n\n85 € VB\n\n### [Other](https://market-a.example.test/s-anzeige/other/9$n)\n\n20 €"
            var reads = 0
            fun server(second: Int) = TinyHttp { r ->
                val urls = body(r).urls()
                if (urls == listOf(page)) { reads++
                    if (reads == 2 && second == 500) 500 to "{}" else 200 to buildJsonObject {
                        putJsonArray("results") { addJsonObject { put("id", page); put("url", page); put("text", v(reads)) } }
                        putJsonArray("statuses") { addJsonObject { put("id", page); put("status", "success"); put("source", "crawled") } } }.toString()
                } else 200 to buildJsonObject { putJsonArray("results") { urls.forEach { u -> addJsonObject { put("id", u); put("url", u); put("image", "${img.base}/x.jpg") } } } }.toString()
            }
            // Read twice (the page changed: block 1 is now another listing at the same price): the first read's pick makes no card, the second's opens the second listing.
            reads = 0
            server(200).use { http ->
                val ran = ask(http, tmp(), listOf(read(page), read(page), pick(page, p(1, "Lamp", "85 € VB"), which = 0), pick(page, p(1, "Lamp", "85 € VB"), which = 1)))
                ran.cards() shouldBe setOf(Card("Lamp", "85 € VB", "https://market-a.example.test/s-anzeige/lamp/2"))
                ran.results[2].containsKey("error") shouldBe true
            }
            // The second read fails: the first read's blocks are gone too.
            reads = 0
            server(500).use { http ->
                val ran = ask(http, tmp(), listOf(read(page), read(page), pick(page, p(1, "Lamp", "85 € VB"), which = 0)))
                ran.items shouldBe emptyMap()
                ran.results.last().containsKey("error") shouldBe true
            }
        }
    }

    // Codex P2 (rebuild review): a price is a whole amount: never a cut one ("EUR 19" of "EUR 19,99"), never one end of a range, never the tail of a grouped number.
    @Test fun aPriceIsAWholeAmountNeverPartOfOne() = runBlocking<Unit> {
        images().use { img ->
            val page = "https://shop-b.example.test/sch/i.html?_nkw=lamp"
            val text = "- [Lamp A](https://shop-b.example.test/itm/1)\n\nEUR 19,99 bis EUR 27,99 Sofort-Kaufen\n" +
                "- [Lamp B](https://shop-b.example.test/itm/2)\n\n1 299,99 € Festpreis\n" +
                "- [Lamp C](https://shop-b.example.test/itm/3)\n\nEUR 93,00 0 Gebote"
            exa(page, text, img.base).use { http ->
                val ran = ask(http, tmp(), listOf(read(page), pick(page,
                    p(1, "Lamp A", "EUR 19"), p(1, "Lamp A", "EUR 27"), p(1, "Lamp A", "EUR 19,99"), p(2, "Lamp B", "299,99 €"), p(3, "Lamp C", "EUR 93"),
                    p(1, "Lamp A", "EUR 19,99 bis EUR 27,99"), p(2, "Lamp B", "1 299,99 €"), p(3, "Lamp C", "EUR 93,00"))))
                ran.results.last().getValue("refused").jsonArray.size shouldBe 5
                ran.cards() shouldBe setOf(Card("Lamp A", "EUR 19,99 bis EUR 27,99", "https://shop-b.example.test/itm/1"),
                    Card("Lamp B", "1 299,99 €", "https://shop-b.example.test/itm/2"), Card("Lamp C", "EUR 93,00", "https://shop-b.example.test/itm/3"))
            }
        }
    }

    @Test fun theToolIsOfferedOnlyWhenTheSelectedSearchIsExaWithAKey() = runBlocking<Unit> {
        TinyHttp { 200 to """{"results":[]}""" }.use { http ->
            val offered = ask(http, tmp(), listOf(read(headingsPage))).toolsOffered
            (READ_LISTINGS in offered) shouldBe true
            offered.none { it == "shop_search" } shouldBe true
            for (r in listOf(route(SearchProvider.TAVILY, "k"), route(SearchProvider.NATIVE, null), route(SearchProvider.EXA, "  ")))
                (READ_LISTINGS in ask(http, tmp(), listOf(read(headingsPage)), r).toolsOffered) shouldBe false
        }
    }

    // The card's last line: a web find says where it was read and (only if read fresh) when; an app find says its app.
    @Test fun aWebCardsSourceLineNamesSourceAndCheckTime() {
        val zone = java.time.ZoneId.of("UTC")
        val web = ItemFact("w", "Lamp", url = "https://market.example.test/l/1", source = "market.example.test", checked = 1_700_000_000_000L)
        com.misura.phone.screen.itemSourceLine(web, zone) shouldBe "market.example.test · checked 22:13"
        com.misura.phone.screen.itemSourceLine(web.copy(checked = null), zone) shouldBe "market.example.test"
        com.misura.phone.screen.itemSourceLine(ItemFact("a", "Jacket", app = "Fixture app", pkg = "com.example.shop"), zone) shouldBe "Fixture app"
    }
}

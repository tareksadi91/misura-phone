package com.misura.phone.brain

import com.misura.core.agent.*
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID

internal const val SHOP_SEARCH = "shop_search"
internal const val READ_LISTINGS = "read_listings"
private const val EXA = "https://api.exa.ai"
private const val PHOTO_MAX = 3_000_000
private const val WEEK_MS = 7 * 24 * 3600 * 1000L

/** The shopping tools exist only while the selected search is Exa with a key: otherwise the model is never offered them. */
internal fun shopUnavailable(route: ModelRoute): Set<String> =
    if (route.searchProvider == SearchProvider.EXA && !route.searchKey.isNullOrBlank()) emptySet() else setOf(SHOP_SEARCH, READ_LISTINGS)

/** Both tools, bound per turn to the captured route's Exa key (like look_up). [files] holds the card photos (the same encrypted `items` store use_app fills). */
internal fun shopTools(files: File?, cipher: StorageCipher = StorageCipher.shared, testOrigin: String? = null, now: () -> Long = System::currentTimeMillis): List<Tool> =
    listOf(false, true).map { read ->
        RouteTool(ShopTool(read, null)) { ctx ->
            ShopTool(read, ctx.route.searchKey?.takeIf { ctx.route.searchProvider == SearchProvider.EXA && it.isNotBlank() }?.let {
                ExaOffers(it, fixedOrigin(testOrigin ?: EXA, EXA), files, cipher, now, testOrigin != null, java.util.Locale.getDefault().country.takeIf { c -> c.length == 2 }) })
        }
    }

internal class ShopTool(private val read: Boolean, private val offers: ExaOffers?) : Tool {
    override val app = WEB
    override val spec = if (read) ToolSpec(READ_LISTINGS, "Read a listings (search results) page of a shop or marketplace that you already have the link for, and get one card per listing on it. " +
        "Prices, photos and links come from each listing's own page. An error means the page can't be read this way: use the app instead.", schema("url" to "string", required = listOf("url")))
    else ToolSpec(SHOP_SEARCH, "Search the web for things to buy: shops, second-hand pages and price comparisons. Returns items (offers with a price, source, link, sometimes condition and photo; " +
        "kind comparison = a price-comparison page showing \"ab\" its lowest price, not an offer) and leads (pages with no single clear price, to read for ideas). Prices come from the pages themselves. " +
        "Private-seller marketplaces are often not in the web index.", schema("query" to "string", required = listOf("query")))
    override fun label(args: JsonObject) = if (read) "Reading that listings page" else "Searching the web for " + (args.field("query")?.trim()?.take(60) ?: "that")
    override fun summary(result: JsonObject) = (result["items"] as? JsonArray)?.size?.let { if (it == 1) "1 card found" else "$it cards found" }

    override suspend fun run(args: JsonObject): JsonObject {
        val o = offers ?: return buildJsonObject { put("error", "Web shopping search is not set up") }
        return try {
            withTimeoutOrNull(55_000) {
                if (read) o.readListings(args.field("url")?.trim().orEmpty()) else o.search(args.field("query")?.trim().orEmpty())
            } ?: buildJsonObject { put("error", "The web search timed out") }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { buildJsonObject { put("error", "Web search unavailable") } }
    }
}

/** What one page's text gives: a price read by code (the model never sees or supplies it), what kind of page, and the page's own words for condition and place. */
internal class Priced(val price: String, val kind: String, val detail: String? = null, val condition: String? = null, val place: String? = null)

// A per-unit amount ("25,73 €/Mon.") and a range ("40–90 €") are never a price. An amount right after "<digit> " ("1 299,99 €", "Ear 3 149 €")
// is never read: thousands or a model number, it can't be told apart, so no card (Codex P2).
private const val NUM = """(?:\d{1,3}(?:\.\d{3})+|\d+)(?:,\d{1,2})?"""
private const val PER = """(?!\s?/)"""
private val RANGE = Regex("""$NUM\s?[–-]\s?$NUM\s?€""")
private val AMOUNT = Regex("""(?<![\d.,])(?<!\d\s)($NUM)\s?(?:€|EUR\b)$PER""")
private val HEAD_PRICE = Regex("""^#{1,6}\s*($NUM\s?€(?:\s?VB)?)(?:\s+$NUM\s?€(?:\s?VB)?)?\s*$""")
private val FROM_PRICE = Regex("""^[^\p{L}\p{N}]*(ab|from)\s+($NUM\s?€)$PER""", RegexOption.IGNORE_CASE)
private val COUNT = Regex("""(\d+)\s+Angebote""")
private val CONDITION = Regex("""(?:Zustand|Condition)\s*:?\s*(\p{L}+)""")
private val PLACE = Regex("""^\d{5}\s+\p{L}[\p{L} .\-]{1,50}$""")

private fun cents(m: MatchResult): Long {
    val (int, frac) = m.groupValues[1].replace(".", "").split(",").let { it[0] to it.getOrElse(1) { "0" }.padEnd(2, '0') }
    return int.toLong() * 100 + frac.toLong()
}

/**
 * One page's markdown, by shape only (no site is named anywhere): a heading that is a price (a listing; the old price after it is dropped);
 * else a line starting "ab <amount>" (a comparison, "ab 139,75 €"); else exactly one distinct amount in the whole text (a shop page).
 * Anything else, such as several amounts, is no card: the page stays a lead.
 * ponytail: a line that starts "ab 4,90 €" about shipping would read as a comparison; the model sees the kind and the source, and a wrong "ab" is never an offer.
 */
internal fun priceOf(text: String): Priced? {
    val lines = text.lines().map { it.trim() }
    val condition = CONDITION.find(text)?.groupValues?.get(1)
    // One listing has one price heading; a page with several (two products, or a list) is no card.
    val heads = lines.mapNotNull { HEAD_PRICE.find(it)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ") }.distinct()
    if (heads.size > 1) return null
    heads.firstOrNull()?.let { return Priced(it, KIND_OFFER, condition = condition, place = lines.firstOrNull { l -> PLACE.matches(l) }) }
    lines.firstNotNullOfOrNull { FROM_PRICE.find(it) }?.let { m ->
        return Priced(m.groupValues[1].lowercase() + " " + m.groupValues[2].replace(Regex("\\s+"), " "), KIND_COMPARISON, detail = COUNT.find(text)?.let { "${it.groupValues[1]} Angebote" })
    }
    if (RANGE.containsMatchIn(text)) return null
    val all = AMOUNT.findAll(text).toList()
    if (all.map(::cents).distinct().size != 1) return null
    return Priced(all.first().groupValues[1] + " €", KIND_OFFER, condition = condition, place = lines.firstOrNull { PLACE.matches(it) })
}

private fun host(url: String) = runCatching { URI(url).host?.removePrefix("www.") }.getOrNull()
private fun destination(url: String) = url.substringBefore('#')
private fun httpsPage(url: String?) = url?.takeIf { it.length <= 500 && it.startsWith("https://") && it.none { c -> c.isWhitespace() || c.isISOControl() } && host(it) != null }

internal class ExaOffers(private val key: String, private val origin: String, private val files: File?, private val cipher: StorageCipher,
    private val now: () -> Long, private val localPhotos: Boolean, private val country: String?) {

    suspend fun search(query: String): JsonObject {
        if (query.isEmpty() || query.length > 400) return buildJsonObject { put("error", "A query of at most 400 characters is required") }
        return cards(post("/search", buildJsonObject {
            put("query", query); put("numResults", 8); country?.let { put("userLocation", it) }
            putJsonObject("contents") { putJsonObject("text") { put("maxCharacters", 4000) }; put("maxAgeHours", 1) }
        }))
    }

    /** The results page, then ONE batch read of its listing pages: each card is built from its own page, never paired across lists. */
    suspend fun readListings(url: String): JsonObject {
        val cant = buildJsonObject { put("error", "Can't read this page; use the app") }
        val page = httpsPage(url) ?: return cant
        val first = post("/contents", buildJsonObject {
            putJsonArray("urls") { add(page) }; putJsonObject("text") { put("maxCharacters", 20_000) }; put("maxAgeHours", 0); putJsonObject("extras") { put("links", 100) }
        }).let { r -> (r["results"] as? JsonArray)?.firstOrNull() as? JsonObject } ?: return cant
        val links = listingLinks(page, first)
        if (links.isEmpty()) return cant
        return cards(post("/contents", buildJsonObject {
            putJsonArray("urls") { links.forEach { add(it) } }; putJsonObject("text") { put("maxCharacters", 4000) }; put("maxAgeHours", 0)
        }))
    }

    /** Links on the same host in the largest first-path-segment family, in page order, at most ten. */
    private fun listingLinks(page: String, result: JsonObject): List<String> {
        // Listings are the biggest family of same-host links by first path segment (a results page is mostly listings), not "deeper" links:
        // a city results page is as deep as its listings (Codex P2).
        fun first(u: String) = runCatching { URI(u).path.split('/').firstOrNull { it.isNotEmpty() } }.getOrNull().orEmpty()
        val found = Regex("""\]\((https://[^)\s]+)\)""").findAll(result.field("text").orEmpty()).map { it.groupValues[1] } +
            ((result["extras"] as? JsonObject)?.get("links") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        val same = found.map(::destination).filter { httpsPage(it) != null && host(it) == host(page) && it != destination(page) }.distinct().toList()
        val family = same.groupingBy(::first).eachCount().maxByOrNull { it.value }?.key ?: return emptyList()
        return same.filter { first(it) == family }.take(10)
    }

    private suspend fun post(path: String, body: JsonObject) = searchPost(origin + path, mapOf("x-api-key" to key), body)

    /** Every result page becomes one card (offer or comparison) or one lead; the same destination twice is one. */
    private suspend fun cards(r: JsonObject): JsonObject {
        val crawled = (r["statuses"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { it.field("source") == "crawled" && it.field("status") == "success" }.mapNotNull { it.field("id") }.toSet()
        val seen = HashSet<String>(); val leads = mutableListOf<JsonObject>()
        class Card(val id: String, val page: JsonObject, val url: String, val priced: Priced)
        val cards = mutableListOf<Card>()
        (r["results"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.forEach { o ->
            val url = httpsPage(o.field("url")) ?: return@forEach
            if (!seen.add(destination(url))) return@forEach
            val priced = priceOf(o.field("text").orEmpty())
            if (priced != null && !o.field("title").isNullOrBlank()) cards += Card(UUID.randomUUID().toString(), o, url, priced)
            else if (leads.size < 10) leads += buildJsonObject { put("url", url); put("title", o.field("title")?.trim()?.take(120) ?: host(url) ?: url) }
        }
        val photos = coroutineScope { cards.map { c -> async { photo(c.page.field("image"), c.id) } }.awaitAll() }
        return buildJsonObject {
            put("items", buildJsonArray { cards.forEachIndexed { i, c ->
                add(buildJsonObject {
                    put("id", c.id); put("title", c.page.field("title")!!.trim()); put("price", c.priced.price); put("url", c.url); host(c.url)?.let { put("source", it) }
                    put("kind", c.priced.kind); c.priced.detail?.let { put("detail", it) }; c.priced.condition?.let { put("condition", it) }; c.priced.place?.let { put("place", it) }
                    if (c.page.field("url") in crawled) put("checked", now()); photos[i]?.let { put("photo", it) }
                })
            } })
            put("leads", JsonArray(leads))
        }
    }

    /** The page's own image into the encrypted item store, or null (no photo is better than a wrong one: the card set drops photos if any is missing). */
    private suspend fun photo(o: String?, id: String): String? {
        val dir = files ?: return null
        if (o == null || !(o.startsWith("https://") || (localPhotos && o.startsWith("http://127.0.0.1:")))) return null
        return try {
            val bytes = withTimeoutOrNull(12_000) { withContext(Dispatchers.IO) { download(o) } }?.takeIf { isImage(it) } ?: return null
            dropOldItemPhotos(dir)
            File(dir, "items").apply { mkdirs() }.resolve("$id.jpg").also { it.writeBytes(cipher.encrypt(bytes)) }.absolutePath
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    // No cookies, no credentials: a plain GET.
    private fun download(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 8000; c.readTimeout = 8000; c.useCaches = false
            if (c.responseCode !in 200..299) null else c.inputStream.use { it.readNBytes(PHOTO_MAX + 1) }.takeIf { it.size <= PHOTO_MAX }
        } finally { c.disconnect() }
    }

    private fun isImage(b: ByteArray): Boolean {
        fun at(i: Int, s: String) = b.size >= i + s.length && s.indices.all { b[i + it] == s[it].code.toByte() }
        return (b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte()) || (b.size > 4 && b[0] == 0x89.toByte() && at(1, "PNG")) ||
            at(0, "GIF8") || (at(0, "RIFF") && at(8, "WEBP"))
    }
}

/** Item photos older than a week go (the same sweep use_app does). */
internal fun dropOldItemPhotos(filesDir: File?) { File(filesDir, "items").listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - WEEK_MS }?.forEach { it.delete() } }

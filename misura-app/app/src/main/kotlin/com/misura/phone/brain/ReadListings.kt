package com.misura.phone.brain

import com.misura.core.agent.*
import com.misura.phone.hands.priceIn
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID

internal const val READ_LISTINGS = "read_listings"
private const val EXA = "https://api.exa.ai"
private const val PHOTO_MAX = 3_000_000
private const val WEEK_MS = 7 * 24 * 3600 * 1000L
private const val MAX_BLOCKS = 30
private const val MAX_CARDS = 10

/** The tool exists only while the selected search is Exa with a key: otherwise the model is never offered it. */
internal fun shopUnavailable(route: ModelRoute): Set<String> =
    if (route.searchProvider == SearchProvider.EXA && !route.searchKey.isNullOrBlank()) emptySet() else setOf(READ_LISTINGS)

/**
 * read_listings, bound per turn to the captured route's Exa key (like look_up). [files] holds the card photos (the same encrypted `items` store use_app fills).
 * [log] gets one word-free line per read and per pick (host, shape, counts, why-codes; never page words), for logcat and the run trace.
 */
internal fun shopTools(files: File?, cipher: StorageCipher = StorageCipher.shared, testOrigin: String? = null, now: () -> Long = System::currentTimeMillis,
    log: (String) -> Unit = {}): List<Tool> {
    val pages = ReadPages()
    return listOf(RouteTool(ListingsTool(null, pages, log)) { ctx ->
        ListingsTool(ctx.route.searchKey?.takeIf { ctx.route.searchProvider == SearchProvider.EXA && it.isNotBlank() }?.let {
            ExaListings(it, fixedOrigin(testOrigin ?: EXA, EXA), files, cipher, now, testOrigin != null, log) }, pages, log)
    })
}

internal class ListingsTool(private val exa: ExaListings?, private val pages: ReadPages, private val log: (String) -> Unit = {}) : Tool {
    override val app = WEB
    override val spec = ToolSpec(READ_LISTINGS, "Things to buy that can be shipped, or where the price matters more than the place: read a marketplace's search RESULTS page " +
        "before trying use_app. Build the results link yourself from the site's usual search address (for example https://www.kleinanzeigen.de/s-<words>/k0). " +
        "Call it with url alone: you get a read id and the page's listings as numbered blocks of the page's own text, each with its link. Read each block yourself and pick only " +
        "listings that are what the user asked for: the exact model or variant, not an accessory, part or bundle of something else. Then call it again with the same url, " +
        "that read id and pick: for each listing, its block number and its price copied exactly as that block shows it (a price range only whole, never one end; " +
        "leave price out only when the block shows none). The card's title is the listing's own. Code checks each pick against its block; a refused pick says what that block shows. " +
        "The cards come back as items for show_items. " +
        "When the place matters (near me, to pick up, a city, something bulky), use use_app instead. Always pick the good matches a page showed before looking anywhere else, " +
        "even one. Unless the user named a marketplace, compare up to three marketplaces that sell this kind of thing in the user's country, chosen for the item, " +
        "even when the first already had enough good matches; then show the best across them, and say in the answer why a marketplace you read gave nothing " +
        "(for example only other models). Use use_app only for a marketplace whose page gave an error here " +
        "or blocks that don't match the search (some sites ignore the query), never for one whose results you already read here: its app shows the same listings. " +
        "Shop and price-comparison pages are not listings: use look_up for prices there.",
        buildJsonObject {
            put("type", "OBJECT")
            putJsonObject("properties") {
                putJsonObject("url") { put("type", "STRING") }
                putJsonObject("read") { put("type", "STRING") }
                putJsonObject("pick") { put("type", "ARRAY"); put("items", schema("block" to "integer", "price" to "string", "url" to "string", "detail" to "string", required = listOf("block"))) }
            }
            put("required", JsonArray(listOf(JsonPrimitive("url"))))
        })
    // Named by the page's own site, so three reads in a row say where each went (owner, 16 Dec).
    override fun label(args: JsonObject): String {
        val site = args.field("url")?.let(::host)
        return if (args["pick"] != null) site?.let { "Checking listings from $it" } ?: "Checking those listings"
            else site?.let { "Reading $it" } ?: "Reading that results page"
    }
    override fun summary(result: JsonObject) = (result["items"] as? JsonArray)?.size?.let { if (it == 1) "1 card found" else "$it cards found" }

    override suspend fun run(args: JsonObject): JsonObject {
        val e = exa ?: return buildJsonObject { put("error", "Web shopping is not set up") }
        val url = args.field("url")?.trim().orEmpty()
        return try {
            withTimeoutOrNull(55_000) {
                val pick = args["pick"] as? JsonArray
                if (pick == null) e.read(url, pages) else e.pick(url, args.field("read")?.trim().orEmpty(), pick, pages)
            } ?: buildJsonObject { put("error", "The page read timed out; use the app") }.also { failed(args, url, "timeout") }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            failed(args, url, "failed")
            buildJsonObject { put("error", "Can't read this page; use the app") }
        }
    }

    private fun failed(args: JsonObject, url: String, code: String) {
        if (args["pick"] != null) { log("$READ_LISTINGS pick error=$code"); return }
        pages.drop(url)   // a failed read leaves no blocks for that page
        log("$READ_LISTINGS read host=${traceHost(url)} error=$code")
    }
}

/**
 * One listing on a results page: its text (links as their labels), the page it opens and where its title must stand.
 * [titleText] is the destination link's label, or an unlinked heading whose link is the price right under it.
 */
internal class Block(val text: String, val dest: String, val titleText: String)

/** A page's split: which shape was used (headings, bullets, links) and its blocks with a destination. */
internal class Split(val shape: String, val blocks: List<Block>)

private val LINK = Regex("""\[([^\[\]]*)\]\((https?://[^)\s]+)\)""")
private val HEADING = Regex("""^(#{1,6})\s+(.*)$""")
private val BULLET = Regex("""^[-*]\s""")

private fun labels(s: String) = LINK.replace(s) { it.groupValues[1] }
private fun blockText(lines: List<String>) = labels(lines.joinToString("\n")).replace(Regex("\n\\s*\n+"), "\n").trim()
private fun host(url: String) = runCatching { URI(url).host?.removePrefix("www.") }.getOrNull()
/** The page's host for a trace line ("kleinanzeigen.de"), or "-": a host only, never a path or query (they carry the search words). */
private fun traceHost(url: String) = host(url)?.takeIf { h -> h.all { it.isLetterOrDigit() || it == '.' || it == '-' } } ?: "-"
private fun httpsPage(url: String?) = url?.takeIf { it.length <= 500 && it.startsWith("https://") && it.none { c -> c.isWhitespace() || c.isISOControl() } && host(it) != null }

/**
 * A results page's listings, by the page's repeated structure alone (Astra, 14 Dec; no site is named). The first shape the page has wins, one shape per page:
 * (a) repeated headings: a level used at least twice (the most used, deeper on a tie); a block runs to the next heading of the same or a higher level;
 * (b) repeated top-level bullets: a block runs to the next one, paragraphs in between included;
 * (c) otherwise each link is a block of its own label only, nothing around it.
 * A block without a destination of its own is dropped: (a) the heading's link, or an unlinked heading with a linked amount on the next line;
 * (b) the block's first link; (c) the link. A failed pick is never retried with a looser shape.
 */
internal fun listingBlocks(markdown: String): Split {
    val lines = markdown.lines()
    val heads = lines.mapIndexedNotNull { i, l -> HEADING.find(l)?.let { i to it.groupValues[1].length } }
    val level = heads.groupingBy { it.second }.eachCount().filter { it.value >= 2 }.entries.maxWithOrNull(compareBy({ it.value }, { it.key }))?.key
    if (level != null) return Split("headings", heads.filter { it.second == level }.mapNotNull { (start, _) ->
        val part = lines.subList(start, heads.firstOrNull { it.first > start && it.second <= level }?.first ?: lines.size)
        val heading = HEADING.find(part[0])!!.groupValues[2]
        val own = LINK.find(heading)
        val under = part.drop(1).firstOrNull { it.isNotBlank() }?.trim()?.let { LINK.matchEntire(it) }?.takeIf { m -> m.groupValues[1].any(Char::isDigit) }
        when {
            own != null -> httpsPage(own.groupValues[2])?.let { Block(blockText(part), it, own.groupValues[1]) }
            under != null -> httpsPage(under.groupValues[2])?.let { Block(blockText(part), it, labels(heading)) }
            else -> null
        }
    })
    val bullets = lines.indices.filter { BULLET.containsMatchIn(lines[it]) }
    if (bullets.size >= 2) return Split("bullets", bullets.mapIndexedNotNull { k, start ->
        val part = lines.subList(start, bullets.getOrNull(k + 1) ?: lines.size)
        LINK.find(part.joinToString("\n"))?.let { m -> httpsPage(m.groupValues[2])?.let { Block(blockText(part), it, m.groupValues[1]) } }
    })
    // A label carries the title and then the listing's facts ("<title>, brand: …, condition: …, 90.00 €"): the title is its first comma-separated
    // part (phone run 14 Dec: the whole label was the card's title). A title with its own comma is cut there; never the model's words.
    return Split("links", LINK.findAll(markdown).mapNotNull { m -> httpsPage(m.groupValues[2])?.let {
        Block(m.groupValues[1].trim(), it, m.groupValues[1].trimStart { c -> !c.isLetterOrDigit() }.substringBefore(',')) } }.toList())
}

// One end of a range is never the price: "EUR 19,99" in "EUR 19,99 bis EUR 27,99" (Astra round 4); the whole range is.
private val RANGE_AFTER = Regex("""^\s*(bis|–|-)\s*(eur|€)?\s*\d""")
private val RANGE_BEFORE = Regex("""\d\s*(eur|€)?\s*(bis|–|-)\s*(eur|€)?\s*$""")
private fun notRangeEnd(before: String, after: String) = !RANGE_AFTER.containsMatchIn(after) && !RANGE_BEFORE.containsMatchIn(before.takeLast(30))
private val SHOWS_PRICE = Regex("""€|\bEUR\b""", RegexOption.IGNORE_CASE)

/**
 * The last few successful reads by read id, so a pick is checked against exactly the blocks that read showed (Codex P2: two reads of one page
 * shared block numbers). A new read of a page replaces its earlier one; a failed read of it drops it. In memory only.
 */
internal class ReadPages {
    class Page(val url: String, val blocks: List<Block>, val checked: Long?)
    private val reads = LinkedHashMap<String, Page>()
    @Synchronized fun put(p: Page): String {
        drop(p.url)
        val id = UUID.randomUUID().toString().take(8)
        reads[id] = p; while (reads.size > 4) reads.remove(reads.keys.first())
        return id
    }
    @Synchronized fun drop(url: String) { reads.values.removeAll { it.url == url } }
    @Synchronized fun get(id: String) = reads[id]
}

internal class ExaListings(private val key: String, private val origin: String, private val files: File?, private val cipher: StorageCipher,
    private val now: () -> Long, private val localPhotos: Boolean, private val log: (String) -> Unit = {}) {

    /** ONE `/contents` call, crawled now, with inline links; the blocks go to the model numbered, like the hand's numbered elements. */
    suspend fun read(url: String, pages: ReadPages): JsonObject {
        val cant = buildJsonObject { put("error", "Can't read this page as listings; use the app") }
        val page = httpsPage(url) ?: return cant.also { pages.drop(url); log("$READ_LISTINGS read host=${traceHost(url)} error=bad_url") }
        val r = post(buildJsonObject {
            putJsonArray("urls") { add(page) }; put("livecrawl", "always"); putJsonObject("text") { put("maxCharacters", 20_000); put("linkStyle", "full") }
        })
        val first = (r["results"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return cant.also { pages.drop(page); log("$READ_LISTINGS read host=${traceHost(page)} error=no_result") }
        val crawled = (r["statuses"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.any { it.field("source") == "crawled" && it.field("status") == "success" }
        val split = listingBlocks(first.field("text").orEmpty()); val blocks = split.blocks.take(MAX_BLOCKS)
        log("$READ_LISTINGS read host=${traceHost(page)} shape=${split.shape} blocks=${split.blocks.size} shown=${blocks.size} crawled=$crawled")
        if (blocks.isEmpty()) { pages.drop(page); return buildJsonObject { put("error", "No listings with a link of their own on this page; use the app") } }
        val read = pages.put(ReadPages.Page(page, blocks, if (crawled) now() else null))
        return buildJsonObject {
            put("url", page); put("read", read)
            putJsonArray("blocks") { blocks.forEachIndexed { i, b -> addJsonObject { put("block", i + 1); put("link", b.dest); put("text", b.text.take(700)) } } }
        }
    }

    /** Code checks each pick against its own block (the hand's onTile rule); the cards that pass get their photos from ONE batched call, keyed by URL. */
    suspend fun pick(url: String, read: String, picks: JsonArray, pages: ReadPages): JsonObject {
        val page = pages.get(read)?.takeIf { it.url == httpsPage(url) }
            ?: return buildJsonObject { put("error", "That read is gone or is of another page: read the page again (url alone) and pick with its read id") }
                .also { log("$READ_LISTINGS pick sent=${picks.size} kept=0 refused=${picks.size} why=no_read") }
        class Card(val id: String, val title: String, val price: String?, val dest: String, val detail: String?)
        val cards = mutableListOf<Card>(); val refused = mutableListOf<JsonObject>()
        val codes = mutableListOf<String>()
        fun no(n: Int?, why: String, code: String) { refused += buildJsonObject { n?.let { put("block", it) }; put("why", why) }; codes += code }
        for (p in picks.mapNotNull { it as? JsonObject }) {
            val n = (p["block"] as? JsonPrimitive)?.intOrNull
            val b = n?.let { page.blocks.getOrNull(it - 1) } ?: run { no(n, "not recorded: no such block", "no_block"); continue }
            val said = p.field("price")?.trim()?.takeIf { it.isNotEmpty() }
            val asked = p.field("url")?.trim()?.takeIf { it.isNotEmpty() }
            if (asked != null && asked != b.dest) { no(n, "not recorded: block $n links to ${b.dest}, not to that address", "url_mismatch"); continue }
            val price = said?.let { priceIn(b.text, it, ::notRangeEnd) }
            val priceOk = if (said == null) !SHOWS_PRICE.containsMatchIn(b.text) else price != null
            if (!priceOk || (price?.length ?: 0) > PRICE_MAX) {
                val code = when { said == null -> "shows_price"; price != null -> "too_long"; priceIn(b.text, said) != null -> "range_part"; else -> "price_not_in_block" }
                no(n, "not recorded: use the price exactly as block $n shows it (a range only whole). That block shows: ${b.text.take(300)}", code); continue }
            if (cards.any { it.dest == b.dest }) { no(n, "already recorded: block $n", "already"); continue }
            if (cards.size >= MAX_CARDS) { no(n, "not recorded: $MAX_CARDS cards are recorded already", "full"); continue }
            // The listing's own title, never the model's words (Codex P2: "Ear 3" for a 3a, a case named like the earbuds).
            val title = b.titleText.trimStart { !it.isLetterOrDigit() }.trim()
            if (title.isEmpty()) { no(n, "not recorded: block $n has no title of its own", "no_title"); continue }
            cards += Card(UUID.randomUUID().toString(), title, price, b.dest, p.field("detail")?.trim()?.take(80))
        }
        val images = if (cards.isEmpty()) emptyMap() else runCatching { imagesOf(cards.map { it.dest }) }.getOrElse { if (it is CancellationException) throw it; emptyMap() }
        val photos = coroutineScope { cards.map { c -> async { photo(images[c.dest], c.id) } }.awaitAll() }
        log("$READ_LISTINGS pick sent=${picks.size} kept=${cards.size} refused=${refused.size} why=${codes.joinToString(",").ifEmpty { "-" }} photos=${photos.count { it != null }}")
        return buildJsonObject {
            put("items", buildJsonArray { cards.forEachIndexed { i, c -> addJsonObject {
                put("id", c.id); put("title", c.title); c.price?.let { put("price", it) }; c.detail?.let { put("detail", it) }
                put("url", c.dest); host(c.dest)?.let { put("source", it) }; page.checked?.let { put("checked", it) }; photos[i]?.let { put("photo", it) }
            } } })
            if (refused.isNotEmpty()) put("refused", JsonArray(refused))
        }
    }

    /** Each listing page's own `image`, keyed by the URL asked for (never by answer order); a page without one has no photo. */
    private suspend fun imagesOf(urls: List<String>): Map<String, String> {
        val r = post(buildJsonObject { putJsonArray("urls") { urls.forEach { add(it) } }; putJsonObject("text") { put("maxCharacters", 200) } })
        val out = HashMap<String, String>()
        (r["results"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.forEach { o ->
            val u = listOfNotNull(o.field("id"), o.field("url")).firstOrNull { it in urls } ?: return@forEach
            o.field("image")?.let { out[u] = it }
        }
        return out
    }

    private suspend fun post(body: JsonObject) = searchPost("$origin/contents", mapOf("x-api-key" to key), body)

    /** The listing's own image into the encrypted item store, or null. */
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

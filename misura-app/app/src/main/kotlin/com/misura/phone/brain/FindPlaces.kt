package com.misura.phone.brain

import com.misura.core.agent.BrainError
import com.misura.core.agent.Tool
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.schema
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Real places from ONE Places text search (14 Dec: 0.4 s with reviews, against 16-28 s for Gemini's Maps grounding), with the
 * distance from the phone and up to 5 review texts each, so the model can say what is good or bad. [deep] keeps the old
 * grounded search for what reviews and place facts can't answer: ids and links then come only from Google's grounding data.
 */
class FindPlaces(
    private val tokens: TokenProvider,
    private val project: () -> String,
    private val vertexBase: String = VERTEX_BASE,
    private val placesBase: String = "https://places.googleapis.com/v1",
    private val model: String = "gemini-3.8-flash",
    /** Where the phone is now (fresh fix only), or null. Only used when the model names no place. */
    private val here: suspend () -> Pair<Double, Double>? = { null },
) : Tool {
    override val app = "com.google.android.apps.maps" // Maps grounding + Places: the step shows the Maps mark
    override val spec = ToolSpec(
        "find_places",
        "Find real places (restaurants, cafés, shops…) in about a second: up to 10, each with Google place id, Maps link, rating, opening hours (today and the week), distanceMeters from the phone when known " +
            "and up to 5 short review texts (reviews) to judge what is good or bad. rank = \"distance\" when the user asks for the nearest or closest, otherwise leave it out. " +
            "deep = true ONLY when the user asks about something reviews and place facts can't answer (e.g. one specific dish); it is a slow search (20-30 s), never the default and never a second search. " +
            "exact = true when the user named one specific place they want (a hotel, shop or venue by its name), not recommendations: a quick lookup (about 1 s instead of 10-20 s) " +
            "returning up to 5 places with that name, each with address, placeId and distanceMeters from the phone when known.",
        schema("query" to "string", "near" to "string", "day" to "string", "exact" to "boolean", "rank" to "string", "deep" to "boolean", required = listOf("query")),
    )

    override fun label(args: JsonObject): String {
        val query = (args["query"] as? JsonPrimitive)?.content?.trim()?.take(40) ?: "places"
        return "Searching $query" + ((args["near"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }?.let { " near $it" } ?: "")
    }
    /** Says what was searched, so two searches never read as the same line ("6 places found" twice). */
    override fun summary(result: JsonObject): String? {
        val n = (result["places"] as? JsonArray)?.size ?: 0
        val what = (result["query"] as? JsonPrimitive)?.content?.trim()?.take(40)?.let { " for $it" } ?: ""
        return when (n) { 0 -> "Nothing found$what"; 1 -> "1 place$what"; else -> "$n places$what" }
    }

    private data class Place(
        val label: String, val why: String?, var hours: String?, var placeId: String?, var mapsUri: String?,
        var lat: Double? = null, var lng: Double? = null, var week: List<String> = emptyList(),
        var rating: Double? = null, var ratingCount: Int? = null, var price: Int? = null, var kind: String? = null, var photos: List<JsonObject> = emptyList(),
        var reviews: List<String> = emptyList(), var distance: Int? = null,
    )

    override suspend fun run(args: JsonObject): JsonObject {
        val project = project()
        val token = tokens.token() ?: throw BrainError("no sign-in token", auth = true)
        val query = (args["query"] as? JsonPrimitive)?.content ?: return buildJsonObject { put("error", "query is required") }
        // A place the user named wins; "here"/"me" or no place means where the phone is now (SYSTEM §3 Location).
        val near = (args["near"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeUnless { it.isEmpty() || isHere(it) }
        val at = if (near == null) here() else null
        val day = (args["day"] as? JsonPrimitive)?.content ?: LocalDate.now().dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        // A named place (13 Dec walk: a hotel by name took five grounded searches, 11-23 s each): one Places text search, no Gemini, no details.
        if ((args["exact"] as? JsonPrimitive)?.content == "true") return exact(token, project, query, near, at)
        val deep = (args["deep"] as? JsonPrimitive)?.content == "true"
        val distanceFirst = (args["rank"] as? JsonPrimitive)?.content == "distance"
        val t0 = System.currentTimeMillis()
        var area = "grounded"
        val places = if (deep) grounded(token, project, query, near, at, day).also { ps ->
            // Grounding names that matched no source get their id from a quick text search (~1 s), so the model never has to re-run this ~30 s search.
            coroutineScope { ps.filter { it.placeId == null }.map { p -> async { runCatching { resolve(token, project, p, near, at) } } }.awaitAll() }
            coroutineScope { ps.filter { it.placeId != null }.map { p -> async { runCatching { details(token, project, p, day) } } }.awaitAll() }
        } else search(token, project, query, near, at, day, distanceFirst).let { (ps, a) -> area = a; ps }
        if (at != null) places.forEach { p -> val la = p.lat; val ln = p.lng; if (la != null && ln != null) p.distance = meters(at.first, at.second, la, ln) }
        val ordered = if (distanceFirst) places.sortedBy { it.distance ?: Int.MAX_VALUE } else places
        // Diagnostics (10 Dec walk): where the search ran, the area kind and rank sent to Google, how many places came back, how long it took. No query text, no coordinates.
        runCatching { android.util.Log.i("MisuraPlaces", "search near=${if (near != null) "named" else if (at != null) "phone" else "unknown"} places=${ordered.size} path=${if (deep) "deep" else "fast"} ms=${System.currentTimeMillis() - t0} area=$area rank=${if (distanceFirst) "distance" else "relevance"}") } // plain-JVM tests have no Log
        // The "you" dot on the places map: only a search around the phone keeps a fix; a named place or no fix drops it (NearYou).
        kotlin.coroutines.coroutineContext[com.misura.core.agent.RunningFor]?.session?.let { runCatching { com.misura.phone.hands.NearYou.keep(it, at, ordered.mapNotNull { p -> p.placeId }) } } // a dot never fails a search
        return buildJsonObject {
            put("query", query)
            // Coordinates go to Google only; the model just learns which kind of place was searched around.
            put("searchedNear", near ?: if (at != null) "where the phone is now" else "unknown: the phone's location is off, not allowed or not found")
            putJsonArray("places") {
                ordered.forEach { p ->
                    add(buildJsonObject {
                        put("label", p.label); p.why?.let { put("why", it) }; p.hours?.let { put("hours", it) }
                        if (p.week.isNotEmpty()) put("week", JsonArray(p.week.map { JsonPrimitive(it) }))
                        p.placeId?.let { put("placeId", it) }; p.mapsUri?.let { put("mapsUri", it) }
                        p.lat?.let { put("lat", it) }; p.lng?.let { put("lng", it) }
                        p.rating?.let { put("rating", it) }; p.ratingCount?.let { put("ratingCount", it) }; p.price?.let { put("price", it) }; p.kind?.let { put("kind", it) }
                        if (p.photos.isNotEmpty()) put("photos", JsonArray(p.photos))
                        p.distance?.let { put("distanceMeters", it) }
                        if (p.reviews.isNotEmpty()) put("reviews", JsonArray(p.reviews.map { JsonPrimitive(it) }))
                    })
                }
            }
        }
    }

    /**
     * One Places text search with everything a card and a recommendation need (hours, rating, price, kind, photos, reviews): no Gemini, no per-place calls.
     * With [byDistance] Google ranks by distance from the centre of a bias circle (the model asks for it on "nearest"); otherwise by relevance.
     * Around the phone a relevance search first looks only inside a walk-sized box (a 20 km bias with relevance filled all 10 slots with popular
     * places across town); a distance search uses a walk-sized circle on the phone instead, since DISTANCE needs a centre (15 Dec live calls: with
     * only the box "nearest" came back 1.3-1.8 km away, unordered; box + bias together is a 400). An empty first answer (sparse country) is searched
     * once more with the wide bias. A named place keeps the wide bias. Returns the places and the area kind used (box|circle|wide|named|none).
     */
    private suspend fun search(token: String, project: String, query: String, near: String?, at: Pair<Double, Double>?, day: String, byDistance: Boolean): Pair<List<Place>, String> {
        suspend fun once(area: String): List<Place> {
            val body = buildJsonObject {
                put("textQuery", query + (near?.let { " $it" } ?: "")); put("pageSize", 10)
                if (byDistance) put("rankPreference", "DISTANCE")
                at?.let { (lat, lng) ->
                    if (area == "box") putJsonObject("locationRestriction") { putJsonObject("rectangle") {
                        val dLat = WALK_BOX_M / 111_320.0; val dLng = WALK_BOX_M / (111_320.0 * Math.cos(Math.toRadians(lat)).coerceAtLeast(0.01))
                        putJsonObject("low") { put("latitude", lat - dLat); put("longitude", lng - dLng) }
                        putJsonObject("high") { put("latitude", lat + dLat); put("longitude", lng + dLng) }
                    } }
                    else putJsonObject("locationBias") { putJsonObject("circle") {
                        putJsonObject("center") { put("latitude", lat); put("longitude", lng) }; put("radius", if (area == "circle") WALK_BOX_M else 20_000.0)
                    } }
                }
            }
            val (code, text) = http("POST", "$placesBase/places:searchText", googleHeaders(token, project) + ("X-Goog-FieldMask" to
                "places.id,places.displayName,places.location,places.googleMapsUri,places.regularOpeningHours.weekdayDescriptions,places.rating,places.userRatingCount,places.priceLevel,places.primaryTypeDisplayName,places.photos,places.reviews"), body.toString())
            if (code == 401) throw BrainError("401", auth = true, code = "401")
            if (code >= 400) throw BrainError("places search $code", code = "places $code")
            return (Json.parseToJsonElement(text).jsonObject["places"] as? JsonArray).orEmpty().mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val name = ((o["displayName"] as? JsonObject)?.get("text") as? JsonPrimitive)?.content ?: return@mapNotNull null
                Place(name, null, null, o.str("id"), o.str("googleMapsUri")).also { fill(it, o, day) }
            }.take(10)
        }
        if (near != null) return once("named") to "named"
        if (at == null) return once("none") to "none"
        val first = if (byDistance) "circle" else "box"
        return once(first).let { if (it.isNotEmpty()) it to first else once("wide") to "wide" }
    }

    private suspend fun grounded(token: String, project: String, query: String, near: String?, at: Pair<Double, Double>?, day: String): List<Place> {
        val prompt = "List up to 10 real places for: $query${near?.let { " near $it" } ?: if (at != null) " near me" else ""}. " +
            "One per line, exactly: name | why it fits (at most 8 words) | opening hours on $day. Write - when hours are unknown. No other text."
        val body = buildJsonObject {
            putJsonArray("contents") { add(buildJsonObject { put("role", "user"); putJsonArray("parts") { add(buildJsonObject { put("text", prompt) }) } }) }
            putJsonArray("tools") { add(buildJsonObject { putJsonObject("googleMaps") {} }) }
            at?.let { (lat, lng) -> putJsonObject("toolConfig") { putJsonObject("retrievalConfig") { putJsonObject("latLng") { put("latitude", lat); put("longitude", lng) } } } }
        }
        // Grounded search measured at ~30 s on 10 Nov; the agent's 90 s turn limit still bounds it.
        val (code, text) = http("POST", vertexBase + vertexPath(model, project), googleHeaders(token, project), body.toString(), timeoutMs = 60_000)
        if (code == 401) throw BrainError("401", auth = true, code = "401")
        if (code >= 400) throw BrainError("places search $code", code = "places $code")
        val cand = (Json.parseToJsonElement(text).jsonObject["candidates"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return emptyList()
        val answer = (cand["content"]?.jsonObject?.get("parts") as? JsonArray).orEmpty().mapNotNull { (it.jsonObject["text"] as? JsonPrimitive)?.content }.joinToString("")
        val sources = ((cand["groundingMetadata"] as? JsonObject)?.get("groundingChunks") as? JsonArray).orEmpty()
            .mapNotNull { (it.jsonObject["maps"] as? JsonObject) }
            .map { m -> Triple(m.str("title")?.removeSuffix(" - Google Maps")?.trim().orEmpty(), m.str("placeId")?.removePrefix("places/"), m.str("uri")) }
        return answer.lines().mapNotNull { line ->
            val cols = line.trim().trimStart('-', '*', '•', ' ').replace(Regex("^\\d+[.)]\\s*"), "").replace("**", "").split("|").map { it.trim() }
            if (cols.size < 2 || cols[0].isEmpty()) return@mapNotNull null
            val match = sources.filter { it.first.equals(cols[0], ignoreCase = true) }.singleOrNull()
            Place(cols[0], cols[1].ifEmpty { null }, cols.getOrNull(2)?.takeIf { it.isNotEmpty() && it != "-" }, match?.second, match?.third)
        }.take(10) // matches "up to 10" in the prompt: the agent ranks the whole set by taste
    }

    /**
     * Up to 5 places for a name, straight from Places text search (biased to the phone when no place was named), with the distance from the
     * phone's fix. Every branch is kept, so "which one?" can be asked once with distances (Astra: first-hit-only would hide a second branch).
     */
    private suspend fun exact(token: String, project: String, query: String, near: String?, at: Pair<Double, Double>?): JsonObject {
        val body = buildJsonObject {
            put("textQuery", query + (near?.let { " $it" } ?: "")); put("pageSize", 5)
            at?.let { (lat, lng) -> putJsonObject("locationBias") { putJsonObject("circle") { putJsonObject("center") { put("latitude", lat); put("longitude", lng) }; put("radius", 20_000.0) } } }
        }
        val (code, text) = http("POST", "$placesBase/places:searchText", googleHeaders(token, project) +
            ("X-Goog-FieldMask" to "places.id,places.displayName,places.formattedAddress,places.location,places.googleMapsUri"), body.toString())
        if (code == 401) throw BrainError("401", auth = true, code = "401")
        if (code >= 400) throw BrainError("places search $code", code = "places $code")
        val found = (Json.parseToJsonElement(text).jsonObject["places"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.take(5)
        return buildJsonObject {
            put("query", query)
            put("searchedNear", near ?: if (at != null) "where the phone is now" else "unknown: the phone's location is off, not allowed or not found")
            putJsonArray("places") {
                found.forEach { o ->
                    val name = ((o["displayName"] as? JsonObject)?.get("text") as? JsonPrimitive)?.content ?: return@forEach
                    val loc = o["location"] as? JsonObject
                    val lat = (loc?.get("latitude") as? JsonPrimitive)?.doubleOrNull; val lng = (loc?.get("longitude") as? JsonPrimitive)?.doubleOrNull
                    add(buildJsonObject {
                        put("label", name); o.str("formattedAddress")?.let { put("address", it) }
                        o.str("id")?.let { put("placeId", it) }; o.str("googleMapsUri")?.let { put("mapsUri", it) }
                        lat?.let { put("lat", it) }; lng?.let { put("lng", it) }
                        if (at != null && lat != null && lng != null) put("distanceMeters", meters(at.first, at.second, lat, lng))
                    })
                }
            }
        }
    }

    /** Takes the top text-search hit only when its name is the same as the grounded name (no guessing at a lookalike). */
    private suspend fun resolve(token: String, project: String, p: Place, near: String?, at: Pair<Double, Double>?) {
        val body = buildJsonObject {
            put("textQuery", p.label + (near?.let { " $it" } ?: ""))
            at?.let { (lat, lng) -> putJsonObject("locationBias") { putJsonObject("circle") { putJsonObject("center") { put("latitude", lat); put("longitude", lng) }; put("radius", 20_000.0) } } }
        }
        val (code, text) = http("POST", "$placesBase/places:searchText", googleHeaders(token, project) + ("X-Goog-FieldMask" to "places.id,places.googleMapsUri,places.displayName"), body.toString())
        if (code >= 400) return
        val top = (Json.parseToJsonElement(text).jsonObject["places"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
        val name = ((top["displayName"] as? JsonObject)?.get("text") as? JsonPrimitive)?.content ?: return
        if (!name.equals(p.label, ignoreCase = true)) return
        p.placeId = top.str("id"); p.mapsUri = top.str("googleMapsUri")
    }

    private suspend fun details(token: String, project: String, p: Place, day: String) {
        val (code, text) = http("GET", "$placesBase/places/${p.placeId}", googleHeaders(token, project) + ("X-Goog-FieldMask" to "displayName,location,regularOpeningHours.weekdayDescriptions,rating,userRatingCount,priceLevel,primaryTypeDisplayName,photos,reviews"))
        if (code >= 400) return
        fill(p, Json.parseToJsonElement(text).jsonObject, day)
    }

    /** Location, hours, rating, price, kind, photos and reviews from a Places object (a details answer or a text-search hit: the same fields). */
    private fun fill(p: Place, d: JsonObject, day: String) {
        (d["location"] as? JsonObject)?.let { loc -> p.lat = (loc["latitude"] as? JsonPrimitive)?.doubleOrNull; p.lng = (loc["longitude"] as? JsonPrimitive)?.doubleOrNull }
        // The whole week stays in the result, so "when are they open?" follow-ups don't need another ~30 s search.
        p.week = ((d["regularOpeningHours"] as? JsonObject)?.get("weekdayDescriptions") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
        if (p.hours == null) p.hours = p.week.firstOrNull { it.startsWith("$day:", ignoreCase = true) }?.substringAfter(":")?.trim()
        p.rating = (d["rating"] as? JsonPrimitive)?.doubleOrNull
        p.ratingCount = (d["userRatingCount"] as? JsonPrimitive)?.intOrNull
        p.price = PRICE_LEVELS.indexOf((d["priceLevel"] as? JsonPrimitive)?.content).takeIf { it >= 0 }?.plus(1)
        p.kind = ((d["primaryTypeDisplayName"] as? JsonObject)?.get("text") as? JsonPrimitive)?.content
        // Photo names plus their authors: Places terms require showing the attribution with the photo.
        p.photos = (d["photos"] as? JsonArray).orEmpty().take(3).mapNotNull { e ->
            val ph = e as? JsonObject ?: return@mapNotNull null
            val name = ph.str("name") ?: return@mapNotNull null
            val a = ((ph["authorAttributions"] as? JsonArray)?.firstOrNull() as? JsonObject)
            buildJsonObject { put("name", name); a?.str("displayName")?.let { put("author", it) }; a?.str("uri")?.let { put("authorUri", it) } }
        }
        // Text only (no authors, no photos), so the model can say what is good or bad: at most 5, each cut to 300 characters to bound tokens.
        p.reviews = (d["reviews"] as? JsonArray).orEmpty().mapNotNull { r -> ((r as? JsonObject)?.get("text") as? JsonObject)?.str("text")?.trim()?.takeIf { it.isNotEmpty() }?.take(300) }.take(5)
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.content

    /** Straight-line metres (haversine), rounded to 10 m: enough to tell two branches apart. */
    private fun meters(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Int {
        val r = 6_371_000.0; val dLat = Math.toRadians(bLat - aLat); val dLng = Math.toRadians(bLng - aLng)
        val h = Math.sin(dLat / 2).let { it * it } + Math.cos(Math.toRadians(aLat)) * Math.cos(Math.toRadians(bLat)) * Math.sin(dLng / 2).let { it * it }
        return (2 * r * Math.asin(Math.sqrt(h)) / 10).roundToInt() * 10
    }

    private companion object {
        /** Half-width of the box a near-me search stays in, and the radius of the circle a nearest search ranks from: a walk, not the city (15 Dec review). */
        const val WALK_BOX_M = 3_000.0
        /** Index + 1 = the €-count we show; FREE and UNSPECIFIED show no price. */
        val HERE_WORDS = setOf("here", "right here", "me", "nearby", "location", "current location", "my location", "my current location", "where i am")
        /** "near  me", "Around me", "near my location"… all mean the phone, not a place called that. */
        fun isHere(near: String) = near.lowercase().split(Regex("\\s+")).joinToString(" ").removePrefix("near ").removePrefix("around ") in HERE_WORDS
        val PRICE_LEVELS = listOf("PRICE_LEVEL_INEXPENSIVE", "PRICE_LEVEL_MODERATE", "PRICE_LEVEL_EXPENSIVE", "PRICE_LEVEL_VERY_EXPENSIVE")
    }
}

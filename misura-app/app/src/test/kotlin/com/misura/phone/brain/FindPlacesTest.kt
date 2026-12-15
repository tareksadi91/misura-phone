package com.misura.phone.brain

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class FindPlacesTest {
    private fun grounded(lines: List<String>, chunks: List<Pair<String, String>>) = 200 to buildString {
        val text = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(lines.joinToString("\n")))
        append("""{"candidates":[{"content":{"role":"model","parts":[{"text":$text}]},"groundingMetadata":{"groundingChunks":[""")
        append(chunks.joinToString(",") { (title, id) -> """{"maps":{"uri":"https://maps.google.com/?cid=$id","title":"$title - Google Maps","placeId":"$id"}}""" })
        append("]}}]}")
    }
    private fun details(lat: Double, lng: Double, hours: List<String> = emptyList()) =
        200 to """{"location":{"latitude":$lat,"longitude":$lng},"regularOpeningHours":{"weekdayDescriptions":[${hours.joinToString(",") { "\"$it\"" }}]}}"""

    private val three = grounded(
        listOf("Izakaya Lisboa | Tokyo-style tavern | 19:00–01:00", "Lost In | terrace with a view | 12:30–00:00", "Faz Frio | classic Portuguese tavern | 12:00–01:00"),
        listOf("Izakaya Lisboa" to "ChIJa", "Lost In" to "ChIJb", "Faz Frio" to "ChIJc"))

    private fun tool(http: TinyHttp, here: suspend () -> Pair<Double, Double>? = { null }) =
        FindPlaces({ "t" }, { "test-project" }, vertexBase = http.base, placesBase = http.base + "/v1", here = here)
    private fun args(vararg kv: Pair<String, String>) = JsonObject(kv.associate { it.first to JsonPrimitive(it.second) })
    /** The slow grounded search is only for an explicit deep = true; everything else is one Places text search. */
    private fun deep(vararg kv: Pair<String, String>) = args(*kv, "deep" to "true")
    private fun JsonObject.places() = this["places"]!!.jsonArray.map { it.jsonObject }
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun groundedAnswerBecomesPlacesWithIds() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) three else 404 to "{}" }.use { http ->
            val p = tool(http).run(deep("query" to "dinner Príncipe Real")).places()
            p.map { it.s("label") } shouldBe listOf("Izakaya Lisboa", "Lost In", "Faz Frio")
            p.map { it.s("placeId") } shouldBe listOf("ChIJa", "ChIJb", "ChIJc")
            p[1].s("why") shouldBe "terrace with a view"
            p[1].s("mapsUri") shouldBe "https://maps.google.com/?cid=ChIJb"
        }
    }

    @Test fun placesDetailsAddCoordinates() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) three else details(38.71, -9.14) }.use { http ->
            val p = tool(http).run(deep("query" to "x")).places()
            p[0].s("lat") shouldBe "38.71"; p[0].s("lng") shouldBe "-9.14"
            val d = http.requests.first { it.path.startsWith("/v1/places/") }
            d.headers["x-goog-fieldmask"] shouldBe "displayName,location,regularOpeningHours.weekdayDescriptions,rating,userRatingCount,priceLevel,primaryTypeDisplayName,photos,reviews"
            d.headers["x-goog-user-project"] shouldBe "test-project"
        }
    }

    @Test fun placesFailureKeepsPlacesWithoutCoordinates() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) three else 403 to """{"error":{"message":"disabled"}}""" }.use { http ->
            val p = tool(http).run(deep("query" to "x")).places()
            p.size shouldBe 3
            p.all { it["lat"] == null } shouldBe true
        }
    }

    @Test fun noGroundingChunksStillReturnsNames() = runBlocking<Unit> {
        TinyHttp { grounded(listOf("Prado | natural wine | 19:00–23:00"), emptyList()) }.use { http ->
            val p = tool(http).run(deep("query" to "x")).places().single()
            p.s("label") shouldBe "Prado"; p["placeId"] shouldBe null
        }
    }

    @Test fun atMostTenPlaces() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) grounded((1..12).map { "P$it | why | 10:00" }, emptyList()) else 404 to "{}" }.use { http ->
            tool(http).run(deep("query" to "x")).places().size shouldBe 10
        }
    }

    @Test fun prefixedPlaceIdIsNormalised() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) grounded(listOf("Prado | wine | 19:00"), listOf("Prado" to "places/ChIJp")) else details(1.0, 2.0) }.use { http ->
            tool(http).run(deep("query" to "x")).places().single().s("placeId") shouldBe "ChIJp"
            http.requests.single { it.method == "GET" }.path shouldBe "/v1/places/ChIJp"
        }
    }

    @Test fun overlappingTitlesStayUnresolved() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) grounded(listOf("Prado | wine | 19:00"), listOf("Prado" to "ChIJ1", "Prado" to "ChIJ2", "Prado Mercearia" to "ChIJ3")) else details(1.0, 2.0) }.use { http ->
            tool(http).run(deep("query" to "x")).places().single()["placeId"] shouldBe null
        }
    }

    @Test fun hoursForTheRequestedDay() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) grounded(listOf("Lost In | view | -"), listOf("Lost In" to "ChIJb"))
            else details(1.0, 2.0, listOf("Friday: 12:30 PM – 12:00 AM", "Saturday: 12:30 PM – 1:00 AM")) }.use { http ->
            tool(http).run(deep("query" to "x", "day" to "Saturday")).places().single().s("hours") shouldBe "12:30 PM – 1:00 AM"
            http.requests.first { it.method == "POST" }.body shouldContain "Saturday"
        }
    }

    @Test fun fullWeekIsKeptForFollowUps() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) grounded(listOf("Lost In | view | 19:00"), listOf("Lost In" to "ChIJb"))
            else details(1.0, 2.0, listOf("Friday: 12:30 PM – 12:00 AM", "Saturday: 12:30 PM – 1:00 AM")) }.use { http ->
            val p = tool(http).run(deep("query" to "x")).places().single()
            p["week"].toString() shouldBe """["Friday: 12:30 PM – 12:00 AM","Saturday: 12:30 PM – 1:00 AM"]"""
        }
    }

    private val rich = 200 to """{"location":{"latitude":52.5,"longitude":13.4},"rating":4.6,"userRatingCount":812,"priceLevel":"PRICE_LEVEL_MODERATE",
        "primaryTypeDisplayName":{"text":"Korean restaurant","languageCode":"en"},
        "photos":[${(1..4).joinToString(",") { """{"name":"places/ChIJa/photos/p$it","widthPx":800,"authorAttributions":[{"displayName":"Author $it","uri":"https://maps.google.com/contrib/$it"}]}""" }}]}"""

    @Test fun detailsAddRatingPriceKindAndPhotos() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) three else rich }.use { http ->
            val p = tool(http).run(deep("query" to "x")).places()[0]
            p["rating"]!!.jsonPrimitive.content shouldBe "4.6"
            p["ratingCount"]!!.jsonPrimitive.content shouldBe "812"
            p["price"]!!.jsonPrimitive.content shouldBe "2"
            p.s("kind") shouldBe "Korean restaurant"
            val photos = p["photos"]!!.jsonArray.map { it.jsonObject }
            photos.map { it.s("name") } shouldBe listOf("places/ChIJa/photos/p1", "places/ChIJa/photos/p2", "places/ChIJa/photos/p3")
            photos[0].s("author") shouldBe "Author 1"
            photos[0].s("authorUri") shouldBe "https://maps.google.com/contrib/1"
        }
    }

    @Test fun missingEnrichmentFieldsAreAbsent() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) three else details(38.71, -9.14) }.use { http ->
            val p = tool(http).run(deep("query" to "x")).places()[0]
            listOf("rating", "ratingCount", "price", "kind", "photos").forEach { p.containsKey(it) shouldBe false }
        }
    }

    @Test fun freePriceIsAbsent() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) three else 200 to """{"priceLevel":"PRICE_LEVEL_FREE"}""" }.use { http ->
            tool(http).run(deep("query" to "x")).places()[0].containsKey("price") shouldBe false
        }
    }

    @Test fun labelUsesQueryAndNear() {
        val t = FindPlaces({ "t" }, { "test-project" })
        t.label(args("query" to "bibimbap", "near" to "Kreuzberg")) shouldBe "Searching bibimbap near Kreuzberg"
        t.label(args("query" to "a".repeat(60))) shouldBe "Searching " + "a".repeat(40)
    }

    @Test fun summaryCountsPlaces() {
        val t = FindPlaces({ "t" }, { "test-project" })
        fun r(n: Int) = Json.parseToJsonElement("""{"places":[${List(n) { "{}" }.joinToString(",")}]}""").jsonObject
        t.summary(r(6)) shouldBe "6 places"
        t.summary(r(1)) shouldBe "1 place"
        t.summary(r(0)) shouldBe "Nothing found"
        val q = Json.parseToJsonElement("""{"query":"restaurants in Kreuzberg","places":[{},{}]}""").jsonObject
        t.summary(q) shouldBe "2 places for restaurants in Kreuzberg" // two searches never read as the same line
    }

    private val twoOneGrounded = grounded(listOf("Namsan | quiet | 12–22", "Kimchi Princess | lively | 17–24"), listOf("Namsan" to "ChIJn"))

    @Test fun missingIdIsResolvedByTextSearchWhenTheNameMatches() = runBlocking<Unit> {
        TinyHttp { r -> when {
            r.path.contains("generateContent") -> twoOneGrounded
            r.path == "/v1/places:searchText" -> 200 to """{"places":[{"id":"ChIJk","googleMapsUri":"https://maps/k","displayName":{"text":"Kimchi Princess"}}]}"""
            else -> details(52.5, 13.4)
        } }.use { http ->
            val p = tool(http).run(deep("query" to "bibimbap", "near" to "Kreuzberg")).places()
            p[1].s("placeId") shouldBe "ChIJk"
            p[1].s("mapsUri") shouldBe "https://maps/k"
            p[1].s("lat") shouldBe "52.5"
            val q = http.requests.single { it.path == "/v1/places:searchText" }
            q.body shouldContain "Kimchi Princess"; q.body shouldContain "Kreuzberg"
            q.headers["x-goog-fieldmask"] shouldBe "places.id,places.googleMapsUri,places.displayName"
        }
    }

    @Test fun textSearchWithADifferentNameStaysUnresolved() = runBlocking<Unit> {
        TinyHttp { r -> when {
            r.path.contains("generateContent") -> twoOneGrounded
            r.path == "/v1/places:searchText" -> 200 to """{"places":[{"id":"ChIJz","displayName":{"text":"Kimchi Palace"}}]}"""
            else -> details(52.5, 13.4)
        } }.use { http ->
            tool(http).run(deep("query" to "bibimbap")).places()[1]["placeId"] shouldBe null
        }
    }

    private val munich = 48.137 to 11.575
    private val one = grounded(listOf("Prado | wine | 19:00"), emptyList())
    private fun TinyHttp.groundingBody() = Json.parseToJsonElement(requests.first { it.path.contains("generateContent") }.body).jsonObject

    @Test fun noNamedPlaceSearchesWhereThePhoneIs() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) one else 200 to """{"places":[]}""" }.use { http ->
            val result = tool(http) { munich }.run(deep("query" to "cafes"))
            val latLng = http.groundingBody()["toolConfig"]!!.jsonObject["retrievalConfig"]!!.jsonObject["latLng"]!!.jsonObject
            latLng.s("latitude") shouldBe "48.137"; latLng.s("longitude") shouldBe "11.575"
            http.requests.first { it.path.endsWith("searchText") }.body shouldContain "\"locationBias\""
            result.s("searchedNear") shouldBe "where the phone is now"
            result.toString().contains("48.137") shouldBe false // coordinates stay out of the model's tool result
        }
    }

    @Test fun aNamedPlaceWinsOverThePhone() = runBlocking<Unit> {
        var asked = false
        TinyHttp { r -> if (r.path.contains("generateContent")) one else 200 to """{"places":[]}""" }.use { http ->
            val result = tool(http) { asked = true; munich }.run(deep("query" to "cafes", "near" to "Kreuzberg, Berlin"))
            asked shouldBe false
            http.groundingBody()["toolConfig"] shouldBe null
            (http.requests.first { it.path.endsWith("searchText") }.body.contains("locationBias")) shouldBe false
            result.s("searchedNear") shouldBe "Kreuzberg, Berlin"
        }
    }

    @Test fun hereInNearMeansThePhone() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) one else 200 to """{"places":[]}""" }.use { http ->
            tool(http) { munich }.run(deep("query" to "cafes", "near" to "me"))
            http.groundingBody()["toolConfig"] shouldNotBe null
        }
        for (alias in listOf("near  me", "Around me", "near my location", "my current location", "right here")) {
            TinyHttp { r -> if (r.path.contains("generateContent")) one else 200 to """{"places":[]}""" }.use { http ->
                tool(http) { munich }.run(deep("query" to "cafes", "near" to alias)).s("searchedNear") shouldBe "where the phone is now"
            }
        }
    }

    @Test fun unknownLocationIsSaid() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) one else 404 to "{}" }.use { http ->
            val result = tool(http) { null }.run(deep("query" to "cafes"))
            http.groundingBody()["toolConfig"] shouldBe null
            result.s("searchedNear")!! shouldContain "unknown"
        }
    }

    /** Owner 10 Dec: the café map had no "you" dot. A search around the phone keeps the fix for its session's map; a named place drops it. */
    @Test fun aSearchAroundThePhoneKeepsTheYouDotANamedOneDropsIt() = runBlocking<Unit> {
        val clock = com.misura.phone.hands.NearYou.clock
        com.misura.phone.hands.NearYou.clock = { 1L }
        try {
            TinyHttp { r -> if (r.path.contains("generateContent")) three else details(48.14, 11.58) }.use { http ->
                val ids = kotlinx.coroutines.withContext(com.misura.core.agent.RunningFor("s-you")) { tool(http) { munich }.run(deep("query" to "cafes")) }
                    .places().map { it.s("placeId")!! }
                com.misura.phone.hands.NearYou.at("s-you", ids) shouldBe munich
                kotlinx.coroutines.withContext(com.misura.core.agent.RunningFor("s-you")) { tool(http) { munich }.run(deep("query" to "cafes", "near" to "Kreuzberg")) }
                com.misura.phone.hands.NearYou.at("s-you", ids) shouldBe null
            }
        } finally { com.misura.phone.hands.NearYou.clock = clock }
    }

    // 14 Dec: the default is ONE Places text search with reviews (0.4 s), not the 16-28 s grounded search.
    private fun hit(id: String, name: String, lat: Double, lng: Double, reviews: List<String> = emptyList()) =
        """{"id":"$id","displayName":{"text":"$name"},"location":{"latitude":$lat,"longitude":$lng},"googleMapsUri":"https://maps/$id","rating":4.5,"userRatingCount":100,"priceLevel":"PRICE_LEVEL_INEXPENSIVE","primaryTypeDisplayName":{"text":"Coffee shop"},""" +
            """"regularOpeningHours":{"weekdayDescriptions":["Monday: 8 AM - 5 PM","Saturday: 9 AM - 3 PM"]},"photos":[{"name":"places/$id/photos/p1","authorAttributions":[{"displayName":"A","uri":"https://maps/a"}]}],""" +
            """"reviews":[${reviews.joinToString(",") { """{"rating":5,"authorAttribution":{"displayName":"Someone"},"text":{"text":"$it","languageCode":"en"}}""" }}]}"""
    private fun fast(vararg hits: String) = 200 to """{"places":[${hits.joinToString(",")}]}"""
    private fun TinyHttp.searchBody() = Json.parseToJsonElement(requests.single { it.path == "/v1/places:searchText" }.body).jsonObject

    @Test fun defaultIsOnePlacesSearchWithReviewsAndNoGemini() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path == "/v1/places:searchText") fast(hit("a", "Alpha", 48.1370, 11.5750, listOf("Great flat white"))) else 404 to "{}" }.use { http ->
            val p = tool(http) { munich }.run(args("query" to "coffee", "day" to "Monday")).places().single()
            http.requests.map { it.path } shouldBe listOf("/v1/places:searchText") // no Gemini, no details, no resolve
            val mask = http.requests.single().headers["x-goog-fieldmask"]!!
            listOf("places.id", "places.displayName", "places.location", "places.googleMapsUri", "places.regularOpeningHours.weekdayDescriptions", "places.rating",
                "places.userRatingCount", "places.priceLevel", "places.primaryTypeDisplayName", "places.photos", "places.reviews").forEach { (it in mask.split(",")) shouldBe true }
            val body = http.searchBody()
            body["pageSize"]!!.jsonPrimitive.content shouldBe "10"
            body["locationRestriction"] shouldNotBe null // near me: a walk-sized box first
            body["locationBias"] shouldBe null
            body["rankPreference"] shouldBe null
            p.s("placeId") shouldBe "a"; p.s("rating") shouldBe "4.5"; p.s("price") shouldBe "1"; p.s("kind") shouldBe "Coffee shop"
            p.s("hours") shouldBe "8 AM - 5 PM"
            p["photos"]!!.jsonArray.size shouldBe 1
            p["reviews"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("Great flat white")
            p.s("distanceMeters") shouldBe "0"
        }
    }

    @Test fun rankDistanceAsksGoogleForDistanceAndOrdersByIt() = runBlocking<Unit> {
        TinyHttp { fast(hit("far", "Far", 48.20, 11.575), hit("near", "Near", 48.1380, 11.575), hit("mid", "Mid", 48.15, 11.575)) }.use { http ->
            val r = tool(http) { munich }.run(args("query" to "coffee", "rank" to "distance")).places()
            http.searchBody()["rankPreference"]!!.jsonPrimitive.content shouldBe "DISTANCE"
            r.map { it.s("placeId") } shouldBe listOf("near", "mid", "far")
            r.map { it.s("distanceMeters")!!.toInt() }.let { d -> d shouldBe d.sorted() }
        }
    }

    // 15 Dec, live Places calls: DISTANCE with only a rectangle ranked from nothing usable ("nearest" pharmacy/coffee/ATM came back 1.3-1.8 km
    // away, unordered, while the true nearest were 0-122 m). DISTANCE needs a centre: a walk-sized bias circle on the phone, never the rectangle.
    @Test fun nearestNearMeRanksByDistanceFromACircleOnThePhoneNotTheBox() = runBlocking<Unit> {
        TinyHttp { fast(hit("near", "Near", 48.1380, 11.575)) }.use { http ->
            tool(http) { munich }.run(args("query" to "pharmacy", "rank" to "distance"))
            val body = http.searchBody()
            body["rankPreference"]!!.jsonPrimitive.content shouldBe "DISTANCE"
            body["locationRestriction"] shouldBe null // rectangle + bias is a 400, and a rectangle alone gives DISTANCE no centre
            val circle = body["locationBias"]!!.jsonObject["circle"]!!.jsonObject
            circle["center"]!!.jsonObject["latitude"]!!.jsonPrimitive.content.toDouble() shouldBe munich.first
            circle["center"]!!.jsonObject["longitude"]!!.jsonPrimitive.content.toDouble() shouldBe munich.second
            circle["radius"]!!.jsonPrimitive.content.toDouble() shouldBe 3000.0
        }
    }

    @Test fun namedPlaceGoesIntoTheQueryAndDropsTheBias() = runBlocking<Unit> {
        TinyHttp { fast(hit("a", "Alpha", 52.5, 13.4)) }.use { http ->
            val r = tool(http) { munich }.run(args("query" to "coffee", "near" to "Kreuzberg")).places().single()
            http.searchBody()["textQuery"]!!.jsonPrimitive.content shouldBe "coffee Kreuzberg"
            http.searchBody()["locationBias"] shouldBe null
            r["distanceMeters"] shouldBe null // no phone fix was used: no distance
        }
    }

    @Test fun reviewsAreTextOnlyAtMostFiveEachTrimmed() = runBlocking<Unit> {
        val long = "x".repeat(500)
        TinyHttp { fast(hit("a", "Alpha", 48.137, 11.575, listOf(long, "two", "three", "four", "five", "six"))) }.use { http ->
            val rv = tool(http) { munich }.run(args("query" to "coffee")).places().single()["reviews"]!!.jsonArray.map { it.jsonPrimitive.content }
            rv.size shouldBe 5
            rv[0].length shouldBe 300
            rv.joinToString().contains("Someone") shouldBe false // no author names
        }
    }

    @Test fun deepKeepsTheGroundedSearch() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.contains("generateContent")) three else details(1.0, 2.0) }.use { http ->
            tool(http).run(args("query" to "x", "deep" to "true")).places().size shouldBe 3
            http.requests.any { it.path.contains("generateContent") } shouldBe true
        }
    }

    // 13 Dec walk: a hotel by name took five grounded searches (11-23 s each). A named place is one Places text search: no Gemini, no details;
    // every branch comes back with its distance, so "which one?" can be asked once.
    private val twoBranches = 200 to """{"places":[
        {"id":"ChIJpark1","displayName":{"text":"Park Hotel"},"formattedAddress":"Main Street 1, Exampletown","location":{"latitude":48.1000,"longitude":11.5000},"googleMapsUri":"https://maps.google.com/?cid=1"},
        {"id":"ChIJpark2","displayName":{"text":"Park Hotel"},"formattedAddress":"Station Square 9, Exampletown","location":{"latitude":48.1300,"longitude":11.5000},"googleMapsUri":"https://maps.google.com/?cid=2"}]}"""

    @Test fun aNamedPlaceIsOneQuickLookupWithEveryBranchAndItsDistance() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.endsWith("places:searchText")) twoBranches else 404 to "{}" }.use { http ->
            val r = tool(http, here = { 48.0990 to 11.5000 }).run(JsonObject(mapOf("query" to JsonPrimitive("Park Hotel"), "exact" to JsonPrimitive(true))))
            http.requests.map { it.path } shouldBe listOf("/v1/places:searchText")
            val body = Json.parseToJsonElement(http.requests.single().body).jsonObject
            body["pageSize"]!!.jsonPrimitive.content shouldBe "5"
            body["locationBias"] shouldNotBe null
            r.places().map { it.s("placeId") } shouldBe listOf("ChIJpark1", "ChIJpark2")
            r.places().map { it.s("distanceMeters") } shouldBe listOf("110", "3450")
            r.places()[1].s("address") shouldBe "Station Square 9, Exampletown"
        }
    }

    // The production route: Agent -> find_places (exact) -> directions with that placeId; the place's own coordinates reach Maps.
    @Test fun aNamedPlaceGoesStraightFromTheLookupToDirections() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path.endsWith("places:searchText")) twoBranches else 404 to "{}" }.use { http ->
            val opened = mutableListOf<String>()
            fun call(n: String, a: Map<String, kotlinx.serialization.json.JsonElement>): com.misura.core.agent.BrainReply {
                val args = JsonObject(a)
                val content = kotlinx.serialization.json.buildJsonObject { put("role", JsonPrimitive("model")); put("parts", kotlinx.serialization.json.buildJsonArray { add(callPart(null, n, args)) }) }
                return com.misura.core.agent.BrainReply.Calls(content, listOf(com.misura.core.agent.ToolCall(null, n, args)))
            }
            val replies = ArrayDeque(listOf(
                call("find_places", mapOf("query" to JsonPrimitive("Park Hotel"), "exact" to JsonPrimitive(true))),
                call("directions", mapOf("placeId" to JsonPrimitive("ChIJpark1"), "mode" to JsonPrimitive("walking"), "preview" to JsonPrimitive(true))),
                com.misura.core.agent.BrainReply.Text(kotlinx.serialization.json.buildJsonObject { put("role", JsonPrimitive("model")); put("parts", kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.buildJsonObject { put("text", JsonPrimitive("Route shown in Maps.")) }) }) }, "Route shown in Maps.")))
            val brain = object : com.misura.core.agent.Brain { override suspend fun next(system: String, turns: List<com.misura.core.agent.Turn>, tools: List<com.misura.core.agent.ToolSpec>) = replies.removeFirst() }
            val store = Mem()
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
            val agent = com.misura.core.agent.Agent(store, brain, listOf(tool(http, here = { 48.0990 to 11.5000 }), com.misura.core.agent.Directions({ opened += it })), System::currentTimeMillis, scope)
            val id = agent.start("take me to the Park Hotel", com.misura.core.agent.TurnOrigin.OWNER)
            kotlinx.coroutines.withTimeout(10_000) { while (store.load(id)?.status == com.misura.core.agent.SessionStatus.THINKING || replies.isNotEmpty()) kotlinx.coroutines.delay(10) }
            kotlinx.coroutines.withTimeout(5_000) { while (store.load(id)?.status == com.misura.core.agent.SessionStatus.THINKING) kotlinx.coroutines.delay(10) }
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            http.requests.none { it.path.contains("generateContent") } shouldBe true
            opened.single() shouldContain "destination_place_id=ChIJpark1"
        }
    }

    private class Mem : com.misura.core.agent.SessionStore {
        val s = mutableMapOf<String, com.misura.core.agent.Session>(); val t = mutableMapOf<String, MutableList<com.misura.core.agent.Turn>>()
        override suspend fun load(id: String) = s[id]
        override suspend fun save(x: com.misura.core.agent.Session) { s[x.id] = x }
        override suspend fun turns(id: String) = t[id].orEmpty().toList()
        override suspend fun append(id: String, x: com.misura.core.agent.Turn) { t.getOrPut(id) { mutableListOf() } += x }
        override suspend fun delete(id: String) { s -= id; t -= id }
        override suspend fun recent(limit: Int) = s.values.take(limit)
    }
}

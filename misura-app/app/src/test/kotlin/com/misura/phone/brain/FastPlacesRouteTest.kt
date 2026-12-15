package com.misura.phone.brain

import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test

/**
 * 14 Dec: "nearest coffee shop" took ~30 s. The production route, end to end: Agent -> registered find_places (one scripted Places search with
 * reviews) -> show_places with pick, line and reasons. Reads the saved state as JSON, so it compiles and fails (rather than not building) on the
 * old source.
 */
class FastPlacesRouteTest {
    private fun place(id: String, name: String, lat: Double, review: String) =
        """{"id":"$id","displayName":{"text":"$name"},"location":{"latitude":$lat,"longitude":11.5},"googleMapsUri":"https://maps/$id","rating":4.4,"userRatingCount":41,
        "primaryTypeDisplayName":{"text":"Coffee shop"},"regularOpeningHours":{"weekdayDescriptions":["Monday: 8 AM - 5 PM"]},
        "reviews":[{"text":{"text":"$review","languageCode":"en"}}]}"""

    private val searchResult = 200 to """{"places":[
        ${place("A", "Alpha", 48.0010, "Best flat white in town")},
        ${place("B", "Bravo", 48.0020, "Great pretzels but few seats")},
        ${place("C", "Charlie", 48.0100, "Quiet backyard")}]}"""

    private fun call(vararg calls: Pair<String, JsonObject>): com.misura.core.agent.BrainReply {
        val content = buildJsonObject { put("role", JsonPrimitive("model")); put("parts", buildJsonArray { calls.forEach { (n, a) -> add(buildJsonObject { put("functionCall", buildJsonObject { put("name", JsonPrimitive(n)); put("args", a) }) }) } }) }
        return com.misura.core.agent.BrainReply.Calls(content, calls.map { (n, a) -> com.misura.core.agent.ToolCall(null, n, a) })
    }
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    private class Mem : com.misura.core.agent.SessionStore {
        val s = mutableMapOf<String, com.misura.core.agent.Session>(); val t = mutableMapOf<String, MutableList<com.misura.core.agent.Turn>>()
        override suspend fun load(id: String) = s[id]
        override suspend fun save(x: com.misura.core.agent.Session) { s[x.id] = x }
        override suspend fun turns(id: String) = t[id].orEmpty().toList()
        override suspend fun append(id: String, x: com.misura.core.agent.Turn) { t.getOrPut(id) { mutableListOf() } += x }
        override suspend fun delete(id: String) { s -= id; t -= id }
        override suspend fun recent(limit: Int) = s.values.take(limit)
    }

    @Test fun nearestCoffeeIsOneFastSearchWithReasonsAndDistance() = runBlocking<Unit> {
        TinyHttp { r -> if (r.path == "/v1/places:searchText") searchResult else 404 to "{}" }.use { http ->
            val replies = ArrayDeque(listOf(
                call("find_places" to obj("""{"query":"coffee shop","rank":"distance"}""")),
                call("show_places" to obj("""{"placeIds":["A","B","C"],"pick":"A","line":"Alpha: best flat white nearby.",
                    "reasons":[{"placeId":"B","reason":"Great pretzels, but few seats"},{"placeId":"Z","reason":"not a found place"},{"placeId":"A","reason":"ignored: the pick uses the line"}],
                    "rating":9.9,"distanceMeters":1}""")),
            ))
            val seen = mutableListOf<List<com.misura.core.agent.Turn>>()
            val brain = object : com.misura.core.agent.Brain {
                override suspend fun next(system: String, turns: List<com.misura.core.agent.Turn>, tools: List<com.misura.core.agent.ToolSpec>): com.misura.core.agent.BrainReply { seen += turns; return replies.removeFirst() }
            }
            val store = Mem()
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
            val find = FindPlaces({ "t" }, { "p" }, vertexBase = http.base, placesBase = http.base + "/v1", here = { 48.0 to 11.5 })
            val agent = com.misura.core.agent.Agent(store, brain, listOf(find), System::currentTimeMillis, scope)
            val id = agent.start("nearest coffee shop", com.misura.core.agent.TurnOrigin.OWNER)
            kotlinx.coroutines.withTimeout(10_000) { while (replies.isNotEmpty() || store.load(id)?.status == com.misura.core.agent.SessionStatus.THINKING) kotlinx.coroutines.delay(10) }
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()

            // One Places call, no Gemini; ranked by distance.
            http.requests.map { it.path } shouldBe listOf("/v1/places:searchText")
            val sent = Json.parseToJsonElement(http.requests.single().body).jsonObject
            sent["rankPreference"]!!.jsonPrimitive.content shouldBe "DISTANCE"
            // 15 Dec live calls: DISTANCE inside a rectangle had no centre ("nearest" came back 1.3-1.8 km away). It ranks from a circle on the phone.
            sent["locationRestriction"] shouldBe null
            sent["locationBias"]!!.jsonObject["circle"]!!.jsonObject.let { c ->
                c["center"]!!.jsonObject["latitude"]!!.jsonPrimitive.content.toDouble() shouldBe 48.0
                c["center"]!!.jsonObject["longitude"]!!.jsonPrimitive.content.toDouble() shouldBe 11.5
                c["radius"]!!.jsonPrimitive.content.toDouble() shouldBe 3000.0
            }
            // The model reads the review texts in the call right after find_places.
            seen[1].toString() shouldContain "Best flat white in town"

            val saved = Json.encodeToJsonElement(com.misura.core.agent.Session.serializer(), store.load(id)!!).jsonObject
            val places = saved["places"]!!.jsonObject
            places["pick"]!!.jsonPrimitive.content shouldBe "A"
            places["line"]!!.jsonPrimitive.content shouldBe "Alpha: best flat white nearby."
            // Reasons: only for other shown places; unknown ids and the pick are dropped.
            places["reasons"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content } shouldBe mapOf("B" to "Great pretzels, but few seats")
            // Facts come from Places only: rating and distance are the search's, not the model's.
            val facts = com.misura.core.agent.placeFacts(store.turns(id)).values.associateBy { it.id }
            facts["A"]!!.rating shouldBe 4.4
            facts["A"]!!.let { Json.encodeToJsonElement(com.misura.core.agent.PlaceFact.serializer(), it).jsonObject["distanceMeters"]!!.jsonPrimitive.content } shouldBe "110"
            // What the cards say: the pick its full line, B its own reason, C none.
            val shown = com.misura.core.agent.reasonedFacts(facts, store.load(id)!!.places)
            shown["A"]!!.why shouldBe "Alpha: best flat white nearby."
            shown["B"]!!.why shouldBe "Great pretzels, but few seats"
            shown["C"]!!.why shouldBe null
        }
    }

    /** Runs the owner's words through the real Agent with find_places over [http]; returns the store, the session id and what the model saw each call. */
    private suspend fun drive(http: TinyHttp, replies: ArrayDeque<com.misura.core.agent.BrainReply>, here: (suspend () -> Pair<Double, Double>?) = { 48.0 to 11.5 }):
        Triple<Mem, String, List<List<com.misura.core.agent.Turn>>> {
        val seen = mutableListOf<List<com.misura.core.agent.Turn>>()
        val brain = object : com.misura.core.agent.Brain {
            override suspend fun next(system: String, turns: List<com.misura.core.agent.Turn>, tools: List<com.misura.core.agent.ToolSpec>): com.misura.core.agent.BrainReply { seen += turns; return replies.removeFirst() }
        }
        val store = Mem()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val find = FindPlaces({ "t" }, { "p" }, vertexBase = http.base, placesBase = http.base + "/v1", here = here)
        val agent = com.misura.core.agent.Agent(store, brain, listOf(find), System::currentTimeMillis, scope)
        val id = agent.start("a good bakery near me", com.misura.core.agent.TurnOrigin.OWNER)
        kotlinx.coroutines.withTimeout(10_000) { while (replies.isNotEmpty() || store.load(id)?.status == com.misura.core.agent.SessionStatus.THINKING) kotlinx.coroutines.delay(10) }
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        return Triple(store, id, seen)
    }
    private fun bodies(http: TinyHttp) = http.requests.map { Json.parseToJsonElement(it.body).jsonObject }

    // 15 Dec review: "near me" with a 20 km bias and relevance filled the 10 slots with popular places across town.
    @Test fun nearMeSearchesAWalkSizedBoxFirstAndWidensOnlyWhenItIsEmpty() = runBlocking<Unit> {
        TinyHttp { r -> val b = Json.parseToJsonElement(r.body).jsonObject
            if ("locationRestriction" in b) 200 to """{}""" else searchResult }.use { http ->
            val replies = ArrayDeque(listOf(call("find_places" to obj("""{"query":"bakery"}""")), call("show_places" to obj("""{"placeIds":["A"],"line":"Alpha."}"""))))
            val (store, id, _) = drive(http, replies)
            val b = bodies(http)
            b.size shouldBe 2
            val rect = b[0]["locationRestriction"]!!.jsonObject["rectangle"]!!.jsonObject
            b[0]["locationBias"] shouldBe null
            val low = rect["low"]!!.jsonObject["latitude"]!!.jsonPrimitive.content.toDouble(); val high = rect["high"]!!.jsonObject["latitude"]!!.jsonPrimitive.content.toDouble()
            ((high - low) * 111_320 / 2) shouldBe (3000.0 plusOrMinus 1.0)
            b[1]["locationRestriction"] shouldBe null
            b[1]["locationBias"]!!.jsonObject["circle"]!!.jsonObject["radius"]!!.jsonPrimitive.content.toDouble() shouldBe 20000.0
            store.load(id)!!.places!!.placeIds shouldBe listOf("A")
        }
    }

    @Test fun aFullBoxIsNotSearchedTwiceAndANamedPlaceKeepsTheWideBias() = runBlocking<Unit> {
        TinyHttp { searchResult }.use { http ->
            drive(http, ArrayDeque(listOf(call("find_places" to obj("""{"query":"bakery"}""")), call("show_places" to obj("""{"placeIds":["A"],"line":"Alpha."}""")))))
            http.requests.size shouldBe 1
        }
        TinyHttp { searchResult }.use { http ->
            drive(http, ArrayDeque(listOf(call("find_places" to obj("""{"query":"bakery","near":"Kreuzberg"}""")), call("show_places" to obj("""{"placeIds":["A"],"line":"Alpha."}""")))))
            bodies(http).single().let { it["locationRestriction"] shouldBe null; it["locationBias"] shouldBe null }
        }
    }

    // 15 Dec review: a shortened pick name used to make the first card PICK while the line recommended another place.
    @Test fun aPickThatMatchesNoPlaceIsCorrectedAndTheCorrectedOneShows() = runBlocking<Unit> {
        TinyHttp { searchResult }.use { http ->
            val replies = ArrayDeque(listOf(
                call("find_places" to obj("""{"query":"bakery"}""")),
                call("show_places" to obj("""{"placeIds":["A","B"],"pick":"Brav","line":"Bravo has the pretzels."}""")),
                call("show_places" to obj("""{"placeIds":["A","B"],"pick":"B","line":"Bravo has the pretzels."}""")),
            ))
            val (store, id, seen) = drive(http, replies)
            seen.last().toString() shouldContain "is not one of the shown places"
            store.load(id)!!.places!!.pick shouldBe "B"
        }
    }
}

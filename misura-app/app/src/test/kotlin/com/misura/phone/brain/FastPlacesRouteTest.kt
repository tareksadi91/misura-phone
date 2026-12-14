package com.misura.phone.brain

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
            Json.parseToJsonElement(http.requests.single().body).jsonObject["rankPreference"]!!.jsonPrimitive.content shouldBe "DISTANCE"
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
}

package com.misura.phone.hands

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Attendees
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** In-memory calendar store: one meeting with a long description and three attendees (one without a name). */
class FakeEventStore : ContentProvider() {
    val description = "Agenda: " + "budget review and hiring plan. ".repeat(20)
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val cols = projection ?: emptyArray()
        val c = MatrixCursor(cols)
        fun row(vararg v: Pair<String, Any?>) { val m = v.toMap(); c.addRow(cols.map { m[it] }) }
        val path = uri.path!!
        when {
            path.startsWith("/instances") -> row(Instances.EVENT_ID to 7L, Instances.TITLE to "Planning", Instances.BEGIN to 1_000L, Instances.END to 2_000L,
                Instances.ALL_DAY to 0, Instances.EVENT_LOCATION to "Room 2", Instances.CALENDAR_DISPLAY_NAME to "Work", Instances.DESCRIPTION to description)
            path.startsWith("/attendees") -> {
                row(Attendees.EVENT_ID to 7L, Attendees.ATTENDEE_NAME to "ColleagueA", Attendees.ATTENDEE_EMAIL to "a@example.com")
                row(Attendees.EVENT_ID to 7L, Attendees.ATTENDEE_NAME to "", Attendees.ATTENDEE_EMAIL to "b@example.com")
                row(Attendees.EVENT_ID to 7L, Attendees.ATTENDEE_NAME to "ColleagueC", Attendees.ATTENDEE_EMAIL to "c@example.com")
            }
            path.startsWith("/events") -> row(Events._ID to 7L, Events.TITLE to "Planning", Events.DTSTART to 1_000L, Events.DTEND to 2_000L,
                Events.ALL_DAY to 0, Events.EVENT_LOCATION to "Room 2", Events.CALENDAR_DISPLAY_NAME to "Work", Events.DESCRIPTION to description)
        }
        return c
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

/**
 * Walk, 11 Dec: asked about a meeting, Misura went into the calendar and mail apps, because the calendar tool returned no
 * description and no attendees. The tool now gives both (description bounded, attendees by name, email when unnamed),
 * and one event in full by its id.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CalendarDetailsRouteTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private lateinit var store: FakeEventStore

    @Before fun setUp() {
        store = Robolectric.setupContentProvider(FakeEventStore::class.java, CalendarContract.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
    }

    @Test fun eventsCarryDescriptionAndAttendeesAndOneEventComesInFull() = runBlocking {
        val results = mutableListOf<JsonObject>()
        fun call(args: JsonObject) = BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") {
            addJsonObject { putJsonObject("functionCall") { put("name", "calendar"); put("args", args) } } } }, listOf(ToolCall(null, "calendar", args)))
        var step = 0
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                turns.last().content["parts"]?.jsonArray?.mapNotNull { it.jsonObject["functionResponse"]?.jsonObject?.get("response")?.jsonObject }?.let { results += it }
                return when (step++) {
                    0 -> call(buildJsonObject { put("action", "events"); put("from", "1970-01-01T00:00"); put("to", "1970-01-02T00:00") })
                    1 -> call(buildJsonObject { put("action", "event"); put("id", 7) })
                    else -> BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "Done.") } } }, "Done.")
                }
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sessions = InMemorySessionStoreForTest()
        val agent = Agent(sessions, brain, listOf(Calendar(app)), System::currentTimeMillis, scope)
        val id = agent.start("what is the planning meeting about and who is coming", TurnOrigin.OWNER)
        withTimeout(10_000) { while (sessions.load(id)?.status != SessionStatus.IDLE) delay(10) }
        scope.cancel()

        val event = results[0]["events"]!!.jsonArray.single().jsonObject
        assertEquals(listOf("ColleagueA", "b@example.com", "ColleagueC"), event["attendees"]!!.jsonArray.map { it.jsonPrimitive.content })
        val short = event["description"]!!.jsonPrimitive.content
        assertEquals(true, short.length <= 301 && store.description.startsWith(short.removeSuffix("…")))
        assertEquals(JsonPrimitive(true), event["descriptionClipped"])
        val full = results[1]["event"]!!.jsonObject
        assertEquals(store.description, full["description"]!!.jsonPrimitive.content)
        assertEquals(3, full["attendees"]!!.jsonArray.size)
        // Codex review: a recurring event's stored start is the series' first, not this occurrence; the times stay with action=events.
        assertEquals(null, full["start"]); assertEquals(null, full["end"])
    }
}

/** A plain in-memory session store (core's test fakes are not visible to app tests). */
class InMemorySessionStoreForTest : SessionStore {
    private val s = java.util.concurrent.ConcurrentHashMap<String, Session>(); private val t = java.util.concurrent.ConcurrentHashMap<String, MutableList<Turn>>()
    override suspend fun load(id: String) = s[id]
    override suspend fun save(s: Session) { this.s[s.id] = s }
    override suspend fun turns(id: String): List<Turn> = t[id].orEmpty().toList()
    override suspend fun append(id: String, t: Turn) { this.t.getOrPut(id) { mutableListOf() } += t }
    override suspend fun delete(id: String) { s.remove(id); t.remove(id) }
    override suspend fun recent(limit: Int) = s.values.sortedByDescending { it.createdAt }.take(limit)
}

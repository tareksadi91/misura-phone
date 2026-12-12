package com.misura.phone.hands

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Instances
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.TimeZone

/**
 * Android stores an all-day event at UTC midnight. A day asked for in the phone's zone starts at local midnight,
 * so the plain instant overlap also caught the all-day event of the day before (east of UTC) or after (west).
 * Fake store: all-day events on 24, 25, 26 Dec 2030 and a timed one on the 25th, filtered by the query's BEGIN/END bounds
 * the way the real provider applies them.
 */
class AllDayEventStore : ContentProvider() {
    private fun day(d: Int) = Instant.parse("2030-12-${d}T00:00:00Z").toEpochMilli()
    private val rows = listOf(
        listOf(24L, "Day 24", day(24), day(25), 1), listOf(25L, "Day 25", day(25), day(26), 1), listOf(26L, "Day 26", day(26), day(27), 1),
        listOf(9L, "Lunch", Instant.parse("2030-12-25T11:00:00Z").toEpochMilli(), Instant.parse("2030-12-25T12:00:00Z").toEpochMilli(), 0))
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val cols = projection ?: emptyArray(); val c = MatrixCursor(cols)
        if (!uri.path!!.startsWith("/instances")) return c
        val to = args!![0].toLong(); val from = args[1].toLong()
        rows.filter { (it[2] as Long) < to && (it[3] as Long) > from }.sortedBy { it[2] as Long }.forEach { r ->
            val m = mapOf(Instances.EVENT_ID to r[0], Instances.TITLE to r[1], Instances.BEGIN to r[2], Instances.END to r[3], Instances.ALL_DAY to r[4],
                Instances.EVENT_LOCATION to "", Instances.CALENDAR_DISPLAY_NAME to "Home", Instances.DESCRIPTION to "")
            c.addRow(cols.map { m[it] })
        }
        return c
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CalendarAllDayRouteTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val zoneBefore = TimeZone.getDefault()
    @After fun restore() = TimeZone.setDefault(zoneBefore)

    private fun titlesFor25Dec(zone: String): List<String> = runBlocking {
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        Robolectric.setupContentProvider(AllDayEventStore::class.java, CalendarContract.AUTHORITY)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        var result: JsonObject? = null; var step = 0
        val args = buildJsonObject { put("action", "events"); put("from", "2030-12-25T00:00"); put("to", "2030-12-26T00:00") }
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                turns.last().content["parts"]?.jsonArray?.firstNotNullOfOrNull { it.jsonObject["functionResponse"]?.jsonObject?.get("response")?.jsonObject }?.let { result = it }
                return if (step++ == 0) BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") {
                    addJsonObject { putJsonObject("functionCall") { put("name", "calendar"); put("args", args) } } } }, listOf(ToolCall(null, "calendar", args)))
                else BrainReply.Text(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { put("text", "Done.") } } }, "Done.")
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sessions = InMemorySessionStoreForTest()
        val id = Agent(sessions, brain, listOf(Calendar(app)), System::currentTimeMillis, scope).start("what's on Christmas day", TurnOrigin.OWNER)
        withTimeout(10_000) { while (sessions.load(id)?.status != SessionStatus.IDLE) delay(10) }
        scope.cancel()
        result!!["events"]!!.jsonArray.map { it.jsonObject["title"]!!.jsonPrimitive.content }
    }

    @Test fun eastOfUtcADayGetsOnlyItsOwnAllDayEvents() = assertEquals(listOf("Day 25", "Lunch"), titlesFor25Dec("Europe/Berlin"))
    @Test fun westOfUtcADayGetsOnlyItsOwnAllDayEvents() = assertEquals(listOf("Day 25", "Lunch"), titlesFor25Dec("America/New_York"))
    @Test fun farWestOfUtcADayGetsOnlyItsOwnAllDayEvents() = assertEquals(listOf("Day 25", "Lunch"), titlesFor25Dec("Pacific/Honolulu"))
}

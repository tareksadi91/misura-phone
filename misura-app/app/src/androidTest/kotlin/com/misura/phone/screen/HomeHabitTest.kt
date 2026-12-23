package com.misura.phone.screen

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.misura.core.agent.Agent
import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import com.misura.core.shortcut.Target
import com.misura.core.widget.DoneRule
import com.misura.core.widget.HabitRecord
import com.misura.core.widget.HabitSpec
import com.misura.core.widget.HabitWindow
import com.misura.core.widget.Size
import com.misura.core.widget.nextWindowStart
import com.misura.phone.HomeScreen
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.nextup.NextUpCalendar
import com.misura.phone.nextup.NextUpHidden
import com.misura.phone.shortcut.ShortcutStore
import com.misura.phone.store.MisuraDb
import com.misura.phone.store.RoomSessionStore
import com.misura.phone.widget.CoverArt
import com.misura.phone.widget.MediaTallies
import com.misura.phone.widget.RoomWidgetStore
import com.misura.phone.widget.Widgets
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId

/**
 * The habit widget on the real Home (18 Dec): a habit in the real encrypted store, listened time in the real tally, a real calendar event
 * for next-up, the real allocator and gestures. The app is Misura itself (installed everywhere); opens are recorded by a fake launcher.
 */
class HomeHabitTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val dbName = "home-habit-test.db"
    private lateinit var db: MisuraDb
    private lateinit var sessions: RoomSessionStore
    private lateinit var widgets: Widgets
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val account = "habit-test@example.invalid"
    private var calendarId = 0L
    private val zone = ZoneId.systemDefault()
    private val pkg get() = ctx.packageName
    private fun spec(size: Size = Size.MEDIUM) = HabitSpec(title = "Daily practice", target = Target.App(pkg), window = HabitWindow("04:00", "04:00"),
        done = DoneRule(finish = true), size = size)

    @Before fun open() {
        for (p in listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) inst.uiAutomation.grantRuntimePermission(ctx.packageName, p)
        ctx.deleteDatabase(dbName); db = MisuraDb.open(ctx, dbName); sessions = RoomSessionStore(db)
        clearPrefs()
        ctx.getSharedPreferences("first-use", 0).edit().putBoolean("apps-opened", true).commit()
        widgets = Widgets(RoomWidgetStore(db), MediaTallies(ctx), CoverArt(ctx))
        removeCalendar(); calendarId = addCalendar()
    }
    @After fun close() {
        removeCalendar(); clearPrefs(); Looks.use(Look.MISURA)
        ctx.getSharedPreferences("first-use", 0).edit().clear().commit()
        db.close()
    }
    private fun clearPrefs() {
        for (p in listOf("shortcuts", "next-up-hidden", "media-tally")) ctx.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
    }
    private fun syncUri(base: Uri): Uri = base.buildUpon().appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, account).appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()
    private fun addCalendar(): Long {
        val v = ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, account); put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL); put(Calendars.OWNER_ACCOUNT, account)
            put(Calendars.NAME, "habit-test"); put(Calendars.CALENDAR_DISPLAY_NAME, "habit-test"); put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.VISIBLE, 1); put(Calendars.SYNC_EVENTS, 1); put(Calendars.CALENDAR_TIME_ZONE, "UTC")
        }
        return ContentUris.parseId(ctx.contentResolver.insert(syncUri(Calendars.CONTENT_URI), v)!!)
    }
    private fun removeCalendar() {
        ctx.contentResolver.delete(syncUri(Calendars.CONTENT_URI), "${Calendars.ACCOUNT_NAME}=? AND ${Calendars.ACCOUNT_TYPE}=?", arrayOf(account, CalendarContract.ACCOUNT_TYPE_LOCAL))
    }
    private fun addEvent(title: String, inMinutes: Long, minutes: Long = 60) {
        val begin = System.currentTimeMillis() + inMinutes * 60_000
        val v = ContentValues().apply {
            put(Events.CALENDAR_ID, calendarId); put(Events.TITLE, title); put(Events.DTSTART, begin); put(Events.DTEND, begin + minutes * 60_000)
            put(Events.EVENT_TIMEZONE, "UTC"); put(Events.EVENT_LOCATION, ""); put(Events.DESCRIPTION, "")
        }
        ctx.contentResolver.insert(syncUri(Events.CONTENT_URI), v)
    }

    private object NoBrain : Brain {
        override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply = error("no model call in these tests")
    }
    private val opened = java.util.concurrent.CopyOnWriteArrayList<Target>()
    private var height by mutableStateOf(2000.dp)
    private fun home() = rule.setContent {
        Box(Modifier.fillMaxWidth().height(height)) {
            HomeScreen(Agent(sessions, NoBrain, emptyList(), System::currentTimeMillis, scope), sessions, null, null, shortcutStore = ShortcutStore(ctx),
                openTarget = { t -> opened += t; true }, nextUpCalendar = NextUpCalendar(ctx), installedApps = { setOf("de.hafas.android.db") }, openEvent = {},
                nextUpHidden = NextUpHidden(ctx), widgets = widgets)
        }
    }
    private fun keep(size: Size = Size.MEDIUM) = runBlocking { widgets.store.put(HabitRecord("habit1", spec(size), createdAt = System.currentTimeMillis())) }
    private fun count(m: SemanticsMatcher) = rule.onAllNodes(m).fetchSemanticsNodes().size
    private fun waitFor(m: SemanticsMatcher, ms: Long = 8_000) = rule.waitUntil(ms) { count(m) > 0 }
    private fun settle() { Thread.sleep(800); rule.waitForIdle() }
    private val tile = hasTestTag("habit-tile")
    private val row = hasTestTag("habit-row")
    private val nextUpTile = hasTestTag("tile-title")

    /** Owner, 23 Dec: a tile that can only open its app says Open, not Play. */
    @Test fun tileShowsTheRuleAndAnAppTargetSaysOpen() {
        keep(); home()
        waitFor(tile)
        rule.onNodeWithText("Daily practice").assertExists()
        rule.onNodeWithText("Today's session").assertExists()
        count(hasText(HABIT_PLAY)) shouldBe 0
        rule.onNodeWithText(HABIT_OPEN).performClick(); settle()
        opened.toList() shouldBe listOf<Target>(Target.App(pkg))
    }

    /** A reviewed app action starts the thing itself: the tile says Play and the tap opens the action's fixed link. */
    @Test fun aReviewedActionTileSaysPlayAndOpensItsLink() {
        val link = Target.Link(com.misura.core.shortcut.LinkTemplate.WAKING_UP_DAILY, "")
        runBlocking { widgets.store.put(HabitRecord("habit1", spec().copy(target = link), createdAt = System.currentTimeMillis())) }
        home()
        waitFor(tile)
        count(hasText(HABIT_OPEN)) shouldBe 0
        rule.onNodeWithText(HABIT_PLAY).performClick(); settle()
        opened.toList() shouldBe listOf<Target>(link)
    }

    @Test fun aFinishedSessionTicksItWithoutATap() {
        keep(); home()
        waitFor(tile)
        val now = System.currentTimeMillis()
        widgets.tallies.update(pkg) { it.playing("session", 12 * 60_000L, now - 12 * 60_000, zone).stopped(now, zone) } // a 12-minute session played through
        widgets.evidenceChanged()
        waitFor(hasTestTag("habit-done"))
        waitFor(hasText("Done at", substring = true))
        count(hasText(HABIT_PLAY)) shouldBe 0
        runBlocking { widgets.store.all() }.single().done.single().minutes shouldBe 12
    }

    @Test fun markDoneFromTheMenu() {
        keep(); home()
        waitFor(tile)
        rule.onNode(tile).performTouchInput { longClick() }
        waitFor(hasText("Mark done"))
        rule.onNodeWithText("Mark done").performClick()
        waitFor(hasTestTag("habit-done"))
    }

    @Test fun changeSizeFromTheMenuMakesItALine() {
        keep(); home()
        waitFor(tile)
        rule.onNode(tile).performTouchInput { longClick() }
        waitFor(hasText("Change size")); rule.onNodeWithText("Change size").performClick()
        waitFor(hasText("Small")); rule.onNodeWithText("Small").performClick()
        waitFor(row)
        count(tile) shouldBe 0
    }

    @Test fun swipeHidesUntilTheNextWindow() {
        keep(); home()
        waitFor(tile)
        val before = System.currentTimeMillis()
        rule.onNode(tile).performTouchInput { swipeLeft() }
        rule.waitUntil(8_000) { count(tile) == 0 }
        val r = runBlocking { widgets.store.all() }.single()
        check(r.hiddenUntil >= spec().nextWindowStart(before, zone)) { "hidden until ${r.hiddenUntil}" }
    }

    @Test fun offInSettingsShowsNothing() {
        keep(); home()
        waitFor(tile)
        runBlocking { widgets.store.update("habit1") { it.copy(enabled = false) } }
        rule.waitUntil(8_000) { count(tile) == 0 && count(row) == 0 }
    }

    @Test fun aSmallHabitIsALineWithARing() {
        keep(Size.SMALL); home()
        waitFor(row)
        count(tile) shouldBe 0
    }

    /**
     * One slot (owner, 18 Dec): with a train in the calendar next-up holds the slot under the clock and the habit is a line directly under
     * it (never a tile, at any height); once next-up goes the habit's tile takes exactly the same place.
     */
    @Test fun nextUpHoldsTheSlotTheHabitIsALineUnderItThenTakesTheSlotBack() {
        keep(); addEvent("Train to Hamburg Hbf", 60); home()
        waitFor(nextUpTile); waitFor(row)
        for (d in (1000 downTo 380 step 40).map { it.dp }) {
            height = d; settle()
            check(count(tile) == 0) { "a habit tile beside next-up at $d" }
        }
        height = 1000.dp; settle(); waitFor(nextUpTile); waitFor(row)
        val slotTop = rule.onNode(hasTestTag("tile-label")).fetchSemanticsNode().boundsInRoot.top
        val tileBottom = rule.onAllNodes(hasTestTag("tile-detail")).fetchSemanticsNodes().maxOf { it.boundsInRoot.bottom }
        val lineTop = rule.onNode(row).fetchSemanticsNode().boundsInRoot.top
        val px = with(rule.density) { 1000.dp.toPx() }
        // Directly under the slot: in the upper half, within a tile gap of next-up (not near the shortcuts at the bottom).
        check(lineTop > tileBottom && lineTop - tileBottom < with(rule.density) { 64.dp.toPx() } && lineTop < px / 2) { "line at $lineTop, tile ends $tileBottom" }
        rule.onNode(nextUpTile).performTouchInput { swipeLeft() }
        waitFor(tile)
        val habitTop = rule.onNode(hasTestTag("habit-label")).fetchSemanticsNode().boundsInRoot.top
        check(kotlin.math.abs(habitTop - slotTop) <= with(rule.density) { 2.dp.toPx() }) { "habit tile label at $habitTop, next-up's was at $slotTop" }
    }

    @Test fun nothingLookCapitalisesTheLabel() {
        Looks.use(Look.NOTHING)
        keep(); home()
        waitFor(tile)
        val label = rule.onNode(hasTestTag("habit-label")).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString { it.text }
        check(label == label.uppercase() && label.isNotBlank()) { "label \"$label\"" }
    }

    /** Review round 1 (Codex P2): a placement change while a habit is renamed (the keyboard moving the room) never recreates its field or drops the draft. */
    @Test fun renamingKeepsTheDraftWhenTheRoomChanges() {
        keep(); home()
        waitFor(tile)
        // Start where this habit fits only as a line, rename it, then give Home room for its tile.
        (900 downTo 200 step 20).map { it.dp }.first { d -> height = d; settle(); count(tile) == 0 && count(row) > 0 }
        rule.onNode(row).performTouchInput { longClick() }
        waitFor(hasText("Rename")); rule.onNodeWithText("Rename").performClick()
        val field = androidx.compose.ui.test.hasContentDescription("Widget name")
        check(runCatching { waitFor(field) }.isSuccess) { "no rename field on the line" }
        rule.onNode(field).performTextReplacement("Morning sit")
        height = 1200.dp; settle()
        check(runCatching { waitFor(field) }.isSuccess) { "the rename field went when the room grew" }
        rule.onNode(field).assert(hasText("Morning sit"))
    }

    /** Re-check (Codex): Done saves even though leaving edit mode moves the habit from its line back to its tile. */
    @Test fun renameDoneSavesWhenTheHabitGoesBackToItsTile() {
        // A slow key (a phone under load) keeps the write running while the line leaves composition.
        val key = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        widgets = Widgets(RoomWidgetStore(db, com.misura.phone.store.StorageCipher({ Thread.sleep(400); key }, { })), MediaTallies(ctx), CoverArt(ctx))
        keep(); home()
        waitFor(tile)
        rule.onNode(tile).performTouchInput { longClick() }
        waitFor(hasText("Rename")); rule.onNodeWithText("Rename").performClick()
        val field = androidx.compose.ui.test.hasContentDescription("Widget name")
        waitFor(field)
        rule.onNode(field).performTextReplacement("Morning sit")
        rule.onNode(field).performImeAction()
        check(runCatching { rule.waitUntil(10_000) { runBlocking { widgets.store.all() }.single().spec.title == "Morning sit" } }.isSuccess) { "the new title was not saved" }
        check(runCatching { waitFor(tile, 10_000) }.isSuccess) { "no tile after Done" }
        check(runCatching { waitFor(hasText("Morning sit"), 10_000) }.isSuccess) { "the tile does not show the new title" }
    }

    /** Round 3 (owner, mockup): a cut-out cover (a shape on a transparent picture) is trimmed and fills the whole tile, under the fade. */
    @Test fun aCutOutCoverFillsTheTile() {
        val art = android.graphics.Bitmap.createBitmap(400, 400, android.graphics.Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.TRANSPARENT)
            android.graphics.Canvas(this).drawCircle(200f, 200f, 100f, android.graphics.Paint().apply { color = android.graphics.Color.rgb(230, 40, 40); isAntiAlias = true })
        }
        widgets.art.keep(pkg, art)
        keep(); home()
        waitFor(tile); settle()
        val img = rule.onNode(tile).captureToImage().asAndroidBitmap()
        // A tenth in from the left, half way down, and near the right edge high up (outside the circle's bounding-box corner): the shape's
        // opaque middle fills the tile to every edge (an untrimmed cover left black on the left; a bounding-box trim left the corners).
        for ((fx, fy) in listOf(.1f to .5f, .97f to .12f, .97f to .88f)) {
            val px = img.getPixel((img.width * fx).toInt(), (img.height * fy).toInt())
            check(android.graphics.Color.red(px) > android.graphics.Color.green(px) + 30) { "the cover does not fill the tile at $fx,$fy: ${Integer.toHexString(px)}" }
        }
    }

    /** Phone 18 Dec: the done tile's cover stopped short of the right edge (a dark block around the mark). The cover fills to every edge, done or not. */
    @Test fun aCoverFillsTheTileToTheRightEdge() {
        // The phone's cover: a picture with a transparent block at its lower right edge (the tile's surface showed through there).
        val art = android.graphics.Bitmap.createBitmap(640, 640, android.graphics.Bitmap.Config.ARGB_8888).apply {
            val rnd = java.util.Random(7)
            val px = IntArray(width * height) { i -> if (i % width >= width * 9 / 10 && i / width >= height * 46 / 100) android.graphics.Color.TRANSPARENT
                else android.graphics.Color.rgb(200 + rnd.nextInt(40), 30 + rnd.nextInt(30), 30 + rnd.nextInt(30)) }
            setPixels(px, 0, width, 0, 0, width, height)
        }
        widgets.art.keep(pkg, art)
        for (done in listOf(false, true)) {
            if (!done) { keep(); home() } else {
                rule.onNode(tile).performTouchInput { longClick() }
                waitFor(hasText("Mark done")); rule.onNodeWithText("Mark done").performClick(); waitFor(hasTestTag("habit-done"))
            }
            waitFor(tile); settle()
            val img = rule.onNode(tile).captureToImage().asAndroidBitmap()
            val surface = img.getPixel(1, 1) // a corner: outside the rounded shape or on it, never the cover's middle
            for (fy in listOf(.3f, .5f, .7f, .9f)) {
                val px = img.getPixel(img.width - 1 - img.width / 40, (img.height * fy).toInt())
                val (r, g, b) = Triple(android.graphics.Color.red(px), android.graphics.Color.green(px), android.graphics.Color.blue(px))
                // Grey once done (saturation 0) but never the dark tile surface: the cover is there.
                check(maxOf(r, g, b) > 60) { "done=$done: no cover at the right edge, ${fy}: ${Integer.toHexString(px)} (corner ${Integer.toHexString(surface)})" }
            }
        }
    }
}

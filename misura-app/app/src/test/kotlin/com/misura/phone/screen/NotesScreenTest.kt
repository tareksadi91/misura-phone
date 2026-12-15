package com.misura.phone.screen

import android.app.Application
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.Nav
import com.misura.core.agent.Screen
import com.misura.phone.NavSaver
import com.misura.phone.brain.NOTE_FORKED
import com.misura.phone.brain.NOTE_MAX
import com.misura.phone.brain.Note
import com.misura.phone.brain.Notebook
import com.misura.phone.brain.RefStatus
import com.misura.phone.brain.matching
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.cards.MisuraSurface
import com.misura.phone.cards.NothingCardsTest
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NotesScreenTest {
    @get:Rule val rule = createComposeRule()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = StorageCipher({ key }, { })
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("notes-screen-${System.nanoTime()}", Context.MODE_PRIVATE)
    private var now = 10_000_000L
    private val notebook: Notebook by lazy { Notebook(flaky, { now }, cipher) }

    private fun n(id: String, created: Long, text: String, origin: String = "typed", project: String? = null) = Note(id, created, created, text, origin, project)

    @Test fun searchFiltersByTextAndProject() {
        val all = listOf(n("a", 1, "Ask about the onboarding", project = "Fixture Co"), n("b", 2, "Buy oat milk"), n("c", 3, "Draft the intro", project = "Other"))
        assertEquals(listOf("a"), all.matching("onboarding").map { it.id })
        assertEquals(listOf("a"), all.matching("fixture").map { it.id })      // project, case-insensitive
        assertEquals(listOf("c", "b", "a"), all.matching("  ").map { it.id }) // blank = everything
        assertTrue(all.matching("nothing here").isEmpty())
    }

    @Test fun newestFirst() {
        val all = listOf(n("old", 1, "x"), n("new", 9, "x"), n("mid", 5, "x"))
        assertEquals(listOf("new", "mid", "old"), all.matching("").map { it.id })
        assertEquals(listOf("new", "mid", "old"), all.matching("x").map { it.id })
    }

    @Test fun markdownExportHasFrontmatterPerNote() {
        val md = notesMarkdown(listOf(
            n("id-1", 1_700_000_000_000, "First words.", origin = "voice", project = "Fixture Co"),
            Note("id-2", 1_700_000_100_000, 1_700_000_200_000, "Second words.", "typed", null)))
        assertEquals("""
            ---
            id: id-1
            created: 2023-11-14T22:13:20Z
            edited: 2023-11-14T22:13:20Z
            origin: voice
            project: "Fixture Co"
            ---
            First words.

            ---
            id: id-2
            created: 2023-11-14T22:15:00Z
            edited: 2023-11-14T22:16:40Z
            origin: typed
            ---
            Second words.
            """.trimIndent() + "\n", md)
        assertEquals("", notesMarkdown(emptyList()))
    }

    @Test fun referencesLineOnlyWhenTheLastRefreshFailed() {
        val hoursAgo = 2 * 3_600_000L
        assertNull(referencesLine(RefStatus(3, now - hoursAgo, null), now))     // worked: nothing to say
        assertNull(referencesLine(RefStatus(0, null, null), now))               // never refreshed: nothing to say
        assertEquals("References didn't update · 2 h ago", referencesLine(RefStatus(3, now - hoursAgo, "download failed"), now))
        assertEquals("References didn't update", referencesLine(RefStatus(0, null, "not set up: needs repo, branch and token"), now))
    }

    @Test fun groupsAndTimesFollowTheClockAndTheZone() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        fun at(s: String) = java.time.LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
        val clock = at("2026-12-14T12:00:00")                                  // a Monday
        fun g(s: String) = noteGroup(at(s), clock, zone)
        assertEquals(NoteGroup.TODAY, g("2026-12-14T00:00:00"))                // today's first minute
        assertEquals(NoteGroup.WEEK, g("2026-12-13T23:59:00"))                 // yesterday's last minute
        assertEquals(NoteGroup.WEEK, g("2026-12-08T00:00:00"))                 // six days back: the weekday is still unambiguous
        assertEquals(NoteGroup.EARLIER, g("2026-12-07T23:59:00"))              // seven days back: a date
        // The zone decides the day: 23:30 UTC on the 13th is already the 14th in Berlin.
        val utcLate = java.time.LocalDateTime.parse("2026-12-13T23:30:00").toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        assertEquals(NoteGroup.TODAY, noteGroup(utcLate, clock, zone)); assertEquals(NoteGroup.WEEK, noteGroup(utcLate, clock, java.time.ZoneOffset.UTC))
        fun d(s: String, origin: String = "typed") = noteDetail(Note("i", at(s), at(s), "x", origin, null), clock, zone, java.util.Locale.ENGLISH)
        assertEquals("typed · 09:05", d("2026-12-14T09:05:00"))
        assertEquals("on a walk · Fri", d("2026-12-11T09:05:00", "voice"))
        assertEquals("typed · 2 Dec", d("2026-12-02T09:05:00"))
    }

    @Test fun sublineNamesProjectAndHowItCameIn() {
        assertEquals("Fixture Co · on a walk", noteSubline(n("a", 1, "x", origin = "voice", project = "Fixture Co")))
        assertEquals("typed", noteSubline(n("a", 1, "x")))
        assertEquals("on a walk", noteSubline(n("a", 1, "x", origin = "voice")))
    }

    // ---- the screens, through the same saver Home uses -------------------------------------------------------------------

    private fun seed(vararg notes: Triple<String, String, String?>) = runBlocking {
        notes.forEach { (text, origin, project) -> now += 60_000; notebook.add(text, origin, project) }
    }

    private fun host(restoration: StateRestorationTester, status: RefStatus? = null, exported: MutableList<String> = mutableListOf()) {
        restoration.setContent {
            MisuraSurface {
                var nav by rememberSaveable(stateSaver = NavSaver) { mutableStateOf(Nav()) }
                // A stand-in for Home: its Notes link, the way into the pane.
                if (nav.top == Screen.Root) Column { Text("Home"); Text("Notes ›", Modifier.clickable { nav = nav.open(Screen.Notes) }) }
                else NotesPane(nav, { nav = it }, { nav = Nav() }, notebook, "", now, { status }, { exported += it })
                LeaveEditorOnNavAway(notebook.editing, nav.top is Screen.Note || nav.top == Screen.NewNote)
            }
        }
    }

    @Test fun homeToNotesToEditAndBackRestores() {
        seed(Triple("First idea", "voice", "Fixture Co"), Triple("Second idea", "typed", null))
        val restoration = StateRestorationTester(rule)
        host(restoration)
        rule.onNodeWithText("Notes ›").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Second idea").assertExists() }.isSuccess }
        rule.onNode(androidx.compose.ui.test.hasText("Fixture Co · on a walk · ", substring = true)).assertExists()
        rule.onNodeWithText("First idea").performClick()
        // The open note, its text editable.
        rule.onNode(hasSetTextAction()).assertExists()
        // Rotation / process restore in the middle of it: the same note is still open.
        restoration.emulateSavedInstanceStateRestore()
        rule.waitUntil(5_000) { runCatching { rule.onNode(hasSetTextAction()).assertExists() }.isSuccess }
        rule.onNode(hasSetTextAction()).performTextReplacement("First idea, edited")
        rule.onNodeWithText("Done").performClick()
        // Back on the list, with the new words; back again is Home.
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("First idea, edited").assertExists() }.isSuccess }
        assertEquals("First idea, edited", runBlocking { notebook.all()!!.first { it.text.startsWith("First") }.text })
        rule.onNodeWithText("‹ Home").performClick()
        rule.onNodeWithText("Notes ›").assertExists()
    }

    @Test fun overLimitIsRefusedNotCut() {
        seed(Triple("Short", "typed", null))
        val restoration = StateRestorationTester(rule)
        host(restoration)
        rule.onNodeWithText("Notes ›").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Short").assertExists() }.isSuccess }
        rule.onNodeWithText("Short").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement("x".repeat(NOTE_MAX + 1))
        rule.onNodeWithText("Done").assertIsNotEnabled()
        rule.onNodeWithText("${NOTE_MAX + 1} characters, over the $NOTE_MAX limit. Shorten it.").assertExists()
        assertEquals("Short", runBlocking { notebook.all()!!.single().text }) // nothing was cut or saved
        rule.onNode(hasSetTextAction()).performTextReplacement("y".repeat(NOTE_MAX))
        rule.onNodeWithText("Done").assertIsEnabled()
    }

    @Test fun deleteRemovesAndFailedSaveSaysSo() {
        seed(Triple("Keep me", "typed", null), Triple("Drop me", "typed", null))
        val restoration = StateRestorationTester(rule)
        host(restoration)
        rule.onNodeWithText("Notes ›").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Drop me").assertExists() }.isSuccess }
        rule.onNodeWithText("Drop me").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Drop me").assertDoesNotExist() }.isSuccess }
        assertEquals(listOf("Keep me"), runBlocking { notebook.all()!!.map { it.text } })
        // A save that is not confirmed is never shown as saved: the editor stays, the words stay, the store has the old words.
        rule.onNodeWithText("Keep me").performClick()
        flaky.failNext = true
        rule.onNode(hasSetTextAction()).performTextReplacement("Keep me, changed")
        rule.onNodeWithText("Done").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Not saved. Try again.").assertExists() }.isSuccess }
        rule.onNode(hasSetTextAction()).assertTextEquals("Keep me, changed")
        assertEquals(listOf("Keep me"), runBlocking { notebook.all()!!.map { it.text } })
        rule.onNodeWithText("Done").performClick()                       // the retry saves
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Keep me, changed").assertExists() }.isSuccess }
        assertEquals(listOf("Keep me, changed"), runBlocking { notebook.all()!!.map { it.text } })
    }

    /** Commit updates what Android holds in memory but reports failure, once. */
    private class FlakyPrefs(val base: android.content.SharedPreferences) : android.content.SharedPreferences by base {
        var failNext = false
        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor by base.edit() {
            val e = base.edit()
            override fun putString(k: String, v: String?) = apply { e.putString(k, v) }
            override fun commit(): Boolean { val ok = e.commit(); return if (failNext) { failNext = false; false } else ok }
        }
    }
    private val flaky = FlakyPrefs(prefs)

    @Test fun aFailedDeleteOrEditNeverShowsAsDone() = runBlocking {
        val book = Notebook(flaky, { now }, cipher)
        val a = book.add("First", "typed", null)!!; now += 60_000; val b = book.add("Second", "typed", null)!!
        flaky.failNext = true
        assertFalse(book.delete(a.id))
        assertEquals(listOf("First", "Second"), book.all()!!.map { it.text })      // the row stays
        assertTrue(book.delete(a.id))                                              // the retry acts on the real state
        assertEquals(listOf("Second"), book.all()!!.map { it.text })
        flaky.failNext = true
        assertFalse(book.edit(b.id, "Second, changed"))
        assertEquals("Second", book.all()!!.single().text)                         // old words, find() too
        assertEquals("Second", book.find("second").single().text)
        assertTrue(book.edit(b.id, "Second, changed"))
        assertEquals("Second, changed", book.all()!!.single().text)
    }

    /** A commit that keeps the value in memory but reports failure, every time. */
    private class AlwaysFailing(val base: android.content.SharedPreferences) : android.content.SharedPreferences by base {
        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor by base.edit() {
            val e = base.edit()
            override fun putString(k: String, v: String?) = apply { e.putString(k, v) }
            override fun commit(): Boolean { e.commit(); return false }
        }
    }

    /** A first reader that has seen "nothing cached" and is held there while a failed add runs completely: the unconfirmed note is never cached as confirmed. */
    @Test fun aFirstReadRacingAFailedAddNeverCachesTheUnconfirmedNote() {
        val checked = java.util.concurrent.CountDownLatch(1); val go = java.util.concurrent.CountDownLatch(1)
        val first = java.util.concurrent.atomic.AtomicBoolean(true)
        val book = Notebook(AlwaysFailing(prefs), { now }, cipher, afterCacheMiss = { if (first.getAndSet(false)) { checked.countDown(); go.await() } })
        val reader = Thread { book.all() }.also { it.start() }
        checked.await()
        Thread { Thread.sleep(400); go.countDown() }.start()            // the reader is released only after the add has run (or has had its chance to)
        assertNull(runBlocking { book.add("Racing idea", "typed", null) })
        reader.join()
        assertTrue(book.all()!!.isEmpty())
        assertNull(runBlocking { book.add("Racing idea", "typed", null) }) // the retry commits for real (fails again here), never "noted" from a cached copy
    }

    @Test fun aLongNoteStillShowsTheErrorAndDone() {
        val long = (1..40).joinToString("\n") { "line number $it" } // 40 lines, over 400 characters
        val s = notebook.editing.begin(Note("a", 1, 1, long, "typed"))
        rule.setContent { MisuraSurface { NoteEditor(s, notebook.editing, onBack = {}) } }
        rule.onNodeWithText("Done").assertIsDisplayed()
        rule.onNodeWithText("Delete").assertIsDisplayed()
        rule.onNode(hasText("over the $NOTE_MAX limit", substring = true)).assertIsDisplayed()
    }

    private fun drawsListAndEditor(look: Look, today: String) {
        Looks.fontDir = NothingCardsTest.fonts
        try {
            Looks.use(look)
            seed(Triple("A note in ${look.name}", "typed", null))
            val restoration = StateRestorationTester(rule)
            host(restoration)
            rule.onNodeWithText("Notes ›").performClick()
            rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("A note in ${look.name}").assertExists() }.isSuccess }
            rule.onNodeWithText(today).assertExists()
            rule.onNodeWithText("A note in ${look.name}").performClick()
            rule.onNodeWithText("Done").assertExists(); rule.onNodeWithText("Delete").assertExists()
        } finally { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }
    }
    @Test fun misuraLookDrawsTheGroupedListAndTheEditor() = drawsListAndEditor(Look.MISURA, "Today")
    @Test fun nothingLookDrawsTheGroupedListAndTheEditor() = drawsListAndEditor(Look.NOTHING, "TODAY")
    private val systemFonts = Looks.fontDir

    @Test fun exportIsRefusedPastTheSizeLimitAndLaunchFailuresAreSaid() {
        val sent = mutableListOf<String>()
        assertNull(shareOutcome("x".repeat(EXPORT_MAX)) { sent += it })
        assertEquals(1, sent.size)
        assertEquals("Too many notes to share at once.", shareOutcome("x".repeat(EXPORT_MAX + 1)) { sent += it })
        assertEquals(1, sent.size)
        assertEquals("Couldn't open sharing.", shareOutcome("x") { throw android.content.ActivityNotFoundException() })
    }

    @Test fun unreadableNotebookShowsOneLine() {
        prefs.edit().putString("notebook", "garbage").commit()
        val restoration = StateRestorationTester(rule)
        host(restoration, status = RefStatus(2, now, null))
        rule.onNodeWithText("Notes ›").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Notes temporarily unreadable.").assertExists() }.isSuccess }
        rule.onNodeWithText("Export all notes").assertDoesNotExist()
    }

    @Test fun emptyListInvitesAndExportAndReferencesCloseTheList() {
        val exported = mutableListOf<String>()
        val restoration = StateRestorationTester(rule)
        host(restoration, status = RefStatus(3, now - 2 * 3_600_000L, "download failed"), exported = exported)
        rule.onNodeWithText("Notes ›").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Say or type: make a note of …").assertExists() }.isSuccess }
        rule.onNodeWithText("References didn't update · 2 h ago").assertExists()
        seed(Triple("One note", "voice", null))
        rule.onNodeWithText("‹ Home").performClick()
        rule.onNodeWithText("Notes ›").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("One note").assertExists() }.isSuccess }
        rule.onNodeWithText("Export all notes").performClick()
        rule.waitUntil(5_000) { exported.isNotEmpty() }
        assertEquals(1, exported.size)
        assertTrue(exported.single().contains("origin: voice") && exported.single().endsWith("One note\n"))
    }

    private class TestOwner : androidx.lifecycle.LifecycleOwner {
        private val registry = androidx.lifecycle.LifecycleRegistry.createUnsafe(this)
        override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
        fun to(e: androidx.lifecycle.Lifecycle.Event) = registry.handleLifecycleEvent(e)
    }

    /** Final review P2: the activity survives a lock; a note saved or deleted by voice meanwhile shows on resume (list, references and export), without leaving Notes. */
    @Test fun resumingRereadsTheNotebookReferencesAndExport() {
        seed(Triple("Old note", "typed", null))
        val owner = TestOwner().also { it.to(androidx.lifecycle.Lifecycle.Event.ON_CREATE); it.to(androidx.lifecycle.Lifecycle.Event.ON_START); it.to(androidx.lifecycle.Lifecycle.Event.ON_RESUME) }
        var refs = RefStatus(1, now - 3 * 3_600_000L, "download failed")
        val exported = mutableListOf<String>()
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) {
                MisuraSurface {
                    var nav by rememberSaveable(stateSaver = NavSaver) { mutableStateOf(Nav().open(Screen.Notes)) }
                    NotesPane(nav, { nav = it }, { nav = Nav() }, notebook, "", now, { refs }, { exported += it })
                }
            }
        }
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Old note").assertExists() }.isSuccess }
        rule.onNodeWithText("References didn't update · 3 h ago").assertExists()
        // Locked: the activity is paused, and meanwhile the notebook changes outside this screen.
        rule.runOnUiThread { owner.to(androidx.lifecycle.Lifecycle.Event.ON_PAUSE); owner.to(androidx.lifecycle.Lifecycle.Event.ON_STOP) }
        runBlocking { now += 60_000; notebook.add("Added by voice", "voice", null); notebook.delete(notebook.all()!!.first { it.text == "Old note" }.id) }
        refs = RefStatus(5, now, "download failed")
        rule.runOnUiThread { owner.to(androidx.lifecycle.Lifecycle.Event.ON_START); owner.to(androidx.lifecycle.Lifecycle.Event.ON_RESUME) }
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Added by voice").assertExists() }.isSuccess }
        rule.onNodeWithText("Old note").assertDoesNotExist()
        rule.onNodeWithText("References didn't update · just now").assertExists()
        rule.onNodeWithText("Export all notes").performClick()
        rule.waitUntil(5_000) { exported.isNotEmpty() }
        assertTrue(exported.single().contains("Added by voice") && !exported.single().contains("Old note"))
    }

    private fun leavableHost(restoration: StateRestorationTester, leaveLabel: String = "Leave") {
        restoration.setContent {
            MisuraSurface {
                var nav by rememberSaveable(stateSaver = NavSaver) { mutableStateOf(Nav()) }
                if (nav.top == Screen.Root) Column { Text("Home"); Text("Notes ›", Modifier.clickable { nav = nav.open(Screen.Notes) }) }
                else Column { Text(leaveLabel, Modifier.clickable { nav = Nav() }); NotesPane(nav, { nav = it }, { nav = Nav() }, notebook, "", now, { null }, {}) }
                LeaveEditorOnNavAway(notebook.editing, nav.top is Screen.Note || nav.top == Screen.NewNote)   // what Home does
            }
        }
    }
    private fun waitText(t: String) = rule.waitUntil(5_000) { runCatching { rule.onNodeWithText(t).assertExists() }.isSuccess }

    /** Over-limit words left by a Home-style navigation wait in one slot; Notes reopens on the editor with them, also when their note was deleted meanwhile (then as a new note WITH the words). */
    @Test fun unsavableWordsComeBackAfterLeavingNotesEvenIfTheirNoteIsGone() {
        seed(Triple("Draft target", "typed", null))
        val long = "x".repeat(NOTE_MAX + 1)
        val restoration = StateRestorationTester(rule)
        leavableHost(restoration)
        rule.onNodeWithText("Notes ›").performClick(); waitText("Draft target")
        rule.onNodeWithText("Draft target").performClick()
        rule.onNode(hasSetTextAction()).performTextReplacement(long)
        rule.onNodeWithText("Leave").performClick()                    // what the Home gesture or a notification does to the stack
        rule.waitForIdle(); Thread.sleep(300)
        assertEquals("Draft target", runBlocking { notebook.all()!!.single().text })   // nothing was written, nothing overwritten
        runBlocking { notebook.delete(notebook.all()!!.single().id) }                  // its note goes by voice meanwhile
        rule.onNodeWithText("Notes ›").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNode(hasSetTextAction()).assertTextEquals(long) }.isSuccess }   // straight into the editor, words kept
        restoration.emulateSavedInstanceStateRestore()
        rule.waitUntil(5_000) { runCatching { rule.onNode(hasSetTextAction()).assertTextEquals(long) }.isSuccess }
    }

    /** A voice edit lands while the editor is open and the owner leaves by Home: the save forks, and the list says so when Notes opens again. */
    @Test fun aBackgroundForkSaysSoOnTheList() {
        seed(Triple("Original", "typed", null))
        val restoration = StateRestorationTester(rule)
        leavableHost(restoration)
        rule.onNodeWithText("Notes ›").performClick(); waitText("Original")
        rule.onNodeWithText("Original").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Done").assertExists() }.isSuccess }
        runBlocking { notebook.edit(notebook.all()!!.single().id, "Voice edit") }
        rule.onNode(hasSetTextAction()).performTextReplacement("Typed edit")
        rule.onNodeWithText("Leave").performClick()
        rule.waitUntil(5_000) { runBlocking { notebook.all()!!.size } == 2 }
        rule.onNodeWithText("Notes ›").performClick()
        waitText(NOTE_FORKED)
        assertEquals(setOf("Voice edit", "Typed edit"), runBlocking { notebook.all()!!.map { it.text }.toSet() })
    }

    /** Codex 2nd P1: a resume re-reads the store while an editor is open; Back with nothing typed must not write the old words over a voice edit. */
    @Test fun resumeThenBackWithNothingTypedKeepsTheVoiceEdit() {
        seed(Triple("Original", "typed", null))
        val owner = TestOwner().also { it.to(androidx.lifecycle.Lifecycle.Event.ON_CREATE); it.to(androidx.lifecycle.Lifecycle.Event.ON_START); it.to(androidx.lifecycle.Lifecycle.Event.ON_RESUME) }
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            androidx.compose.runtime.CompositionLocalProvider(androidx.lifecycle.compose.LocalLifecycleOwner provides owner) {
                MisuraSurface {
                    var nav by rememberSaveable(stateSaver = NavSaver) { mutableStateOf(Nav().open(Screen.Notes)) }
                    NotesPane(nav, { nav = it }, { nav = Nav() }, notebook, "", now, { null }, {})
                }
            }
        }
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Original").assertExists() }.isSuccess }
        rule.onNodeWithText("Original").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Done").assertExists() }.isSuccess }
        rule.runOnUiThread { owner.to(androidx.lifecycle.Lifecycle.Event.ON_PAUSE); owner.to(androidx.lifecycle.Lifecycle.Event.ON_STOP) }
        runBlocking { now += 60_000; notebook.edit(notebook.all()!!.single().id, "Voice edit") }
        rule.runOnUiThread { owner.to(androidx.lifecycle.Lifecycle.Event.ON_START); owner.to(androidx.lifecycle.Lifecycle.Event.ON_RESUME) }
        rule.waitForIdle(); Thread.sleep(500); rule.waitForIdle()
        rule.onNodeWithText("‹ Notes").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Voice edit").assertExists() }.isSuccess }
        assertEquals("Voice edit", runBlocking { notebook.all()!!.single().text })
    }

    /** Export takes the notebook as it is at the tap, not what the screen last read. */
    @Test fun exportReadsAFreshSnapshotAtTapTime() {
        seed(Triple("Shown note", "typed", null))
        val exported = mutableListOf<String>()
        val restoration = StateRestorationTester(rule)
        host(restoration, exported = exported)
        rule.onNodeWithText("Notes ›").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithText("Shown note").assertExists() }.isSuccess }
        runBlocking { now += 60_000; notebook.add("Added behind the screen", "voice", null) }
        rule.onNodeWithText("Export all notes").performClick()
        rule.waitUntil(5_000) { exported.isNotEmpty() }
        assertTrue(exported.single().contains("Added behind the screen"))
    }
}

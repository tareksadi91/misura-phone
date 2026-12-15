package com.misura.phone

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.Agent
import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.Session
import com.misura.core.agent.SessionStore
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import com.misura.phone.brain.NOTE_MAX
import com.misura.phone.brain.Notebook
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.cards.NothingCardsTest
import org.junit.After
import com.misura.phone.brain.RefStatus
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/** The real Home: the Notes link beside Earlier, the screens behind it, and the saver round trip in the middle of an edit. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeNotesTest {
    @get:Rule val rule = createComposeRule()

    private class Store : SessionStore {
        val sessions = mutableMapOf<String, Session>()
        override suspend fun load(id: String) = sessions[id]
        override suspend fun save(s: Session) { sessions[s.id] = s }
        override suspend fun turns(id: String) = emptyList<Turn>()
        override suspend fun append(id: String, t: Turn) {}
        override suspend fun delete(id: String) { sessions.remove(id) }
        override suspend fun recent(limit: Int) = sessions.values.toList()
    }
    private val brain = object : Brain { override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply = error("no model call in this test") }
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("home-notes-${System.nanoTime()}", Context.MODE_PRIVATE)
    private val notebook = Notebook(prefs, System::currentTimeMillis, StorageCipher({ key }, { }))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun waitFor(text: String) = rule.waitUntil(30_000) { runCatching { rule.onNodeWithText(text).assertExists() }.isSuccess }

    private var refs: RefStatus? = RefStatus(2, System.currentTimeMillis() - 3_600_000L * 3, null)
    private val request = androidx.compose.runtime.mutableStateOf<OpenRequest?>(null)
    private var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
    private fun open(restoration: StateRestorationTester = StateRestorationTester(rule)): StateRestorationTester {
        val store = Store()
        val agent = Agent(store, brain, emptyList(), System::currentTimeMillis, scope)
        restoration.setContent {
            dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            HomeScreen(agent, store, null, request.value, notebook = notebook, referenceStatus = { refs })
        }
        rule.onNodeWithText("Notes ›").performClick()
        return restoration
    }
    private fun pencil() { rule.onNodeWithContentDescription("New note").performClick(); waitFor("Write a note…") }
    private fun type(words: String) = rule.onNode(hasSetTextAction()).performTextReplacement(words)
    private fun back() = rule.runOnUiThread { dispatcher!!.onBackPressed() }
    private fun hhmm(at: Long) = java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()))
    private fun gone(text: String) = rule.waitUntil(30_000) { runCatching { rule.onNodeWithText(text).assertDoesNotExist() }.isSuccess }
    private fun lookNothing() {
        Looks.fontDir = NothingCardsTest.fonts; Looks.use(Look.NOTHING)
    }
    private val systemFonts = Looks.fontDir
    @After fun resetLook() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    /** Commit updates Android's memory but reports failure, once. */
    private class FlakyPrefs(val base: android.content.SharedPreferences) : android.content.SharedPreferences by base {
        var failNext = false
        override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor by base.edit() {
            val e = base.edit()
            override fun putString(k: String, v: String?) = apply { e.putString(k, v) }
            override fun commit(): Boolean { val ok = e.commit(); return if (failNext) { failNext = false; false } else ok }
        }
    }

    @Test fun homeToNotesToEditAndBackRestores() {
        runBlocking { notebook.add("Walk idea", "voice", "Fixture Co") }
        val restoration = open()
        waitFor("Walk idea")
        // The last refresh worked: no references line at all.
        rule.onNodeWithText("References", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Walk idea").performClick()
        waitFor("Done")
        restoration.emulateSavedInstanceStateRestore()   // Home's saved nav state brings the open note back
        waitFor("Done")
        type("Walk idea, edited")
        rule.onNodeWithText("Done").performClick()
        waitFor("‹ Home")                                  // the list is back (the editor's own field also holds the words)
        waitFor("Walk idea, edited")
        assertEquals("Walk idea, edited", runBlocking { notebook.all()!!.single().text })
        rule.onNodeWithText("‹ Home").performClick()
        rule.onNodeWithText("Notes ›").assertExists()
    }

    private fun pencilTypeDoneShowsUnderToday(today: String) {
        open(); waitFor("Search notes")
        pencil()
        rule.onNodeWithText("typed · now").assertExists()
        type("Buy oat milk")
        rule.onNodeWithText("Done").performClick()
        waitFor(today); waitFor("Buy oat milk")
        val saved = runBlocking { notebook.all()!!.single() }
        assertEquals("typed", saved.origin); assertNull(saved.project)
        rule.onNodeWithText("typed · ${hhmm(saved.created)}").assertExists()
    }
    @Test fun pencilEditorTypeDoneShowsUnderToday() = pencilTypeDoneShowsUnderToday("Today")
    @Test fun sameInTheNothingLook() { lookNothing(); pencilTypeDoneShowsUnderToday("TODAY") }

    @Test fun systemBackSavesLikeDone() {
        open(); waitFor("Search notes"); pencil()
        type("Saved by back")
        back()
        waitFor("Saved by back"); waitFor("Today")
        assertEquals(listOf("Saved by back"), runBlocking { notebook.all()!!.map { it.text } })
    }

    @Test fun backLineSavesLikeDone() {
        open(); waitFor("Search notes"); pencil()
        type("Saved by the nav line")
        rule.onNodeWithText("‹ Notes").performClick()
        waitFor("Saved by the nav line")
        assertEquals(1, runBlocking { notebook.all()!!.size })
    }

    @Test fun aBlankNewNoteSavesNothing() {
        open(); waitFor("Search notes"); pencil()
        rule.onNodeWithText("Done").performClick()
        waitFor("Say or type: make a note of …")
        pencil(); type("   "); back()
        waitFor("Say or type: make a note of …")
        assertTrue(runBlocking { notebook.all()!!.isEmpty() })
    }

    @Test fun aFailedSaveKeepsTheWordsAndSaysSo() {
        val flaky = FlakyPrefs(prefs); val book = Notebook(flaky, System::currentTimeMillis, StorageCipher({ key }, { }))
        val store = Store(); val agent = Agent(store, brain, emptyList(), System::currentTimeMillis, scope)
        rule.setContent { HomeScreen(agent, store, null, null, notebook = book, referenceStatus = { null }) }
        rule.onNodeWithText("Notes ›").performClick(); waitFor("Search notes"); pencil()
        type("Do not lose me")
        flaky.failNext = true
        rule.onNodeWithText("Done").performClick()
        waitFor("Not saved. Try again.")
        rule.onNode(hasSetTextAction()).assertTextEquals("Do not lose me")   // still on the editor, words kept
        assertTrue(runBlocking { book.all()!!.isEmpty() })
        rule.onNodeWithText("Done").performClick()                           // the retry saves
        waitFor("Today")
        assertEquals(listOf("Do not lose me"), runBlocking { book.all()!!.map { it.text } })
    }

    @Test fun overTheLimitDoneIsOffAndNothingIsCut() {
        open(); waitFor("Search notes"); pencil()
        type("x".repeat(NOTE_MAX + 1))
        rule.onNodeWithText("Done").assertIsNotEnabled()
        rule.onNodeWithText("${NOTE_MAX + 1} characters, over the $NOTE_MAX limit. Shorten it.").assertExists()
        back()                                                               // Back cannot save it either, and does not drop it
        rule.onNode(hasSetTextAction()).assertTextEquals("x".repeat(NOTE_MAX + 1))
        assertTrue(runBlocking { notebook.all()!!.isEmpty() })
        type("y".repeat(NOTE_MAX)); rule.onNodeWithText("Done").assertIsEnabled()
        rule.onNodeWithText("$NOTE_MAX / $NOTE_MAX").assertExists()
    }

    @Test fun anEmptiedNoteIsNeverDeletedUnsaid() {
        runBlocking { notebook.add("Keep this", "typed", null) }
        open(); waitFor("Keep this"); rule.onNodeWithText("Keep this").performClick(); waitFor("Done")
        type("")
        rule.onNodeWithText("Done").performClick()
        waitFor("Empty note: delete it with Delete, or type something.")
        assertEquals(listOf("Keep this"), runBlocking { notebook.all()!!.map { it.text } })
        rule.onNodeWithText("Delete").performClick()
        waitFor("Say or type: make a note of …")
        assertTrue(runBlocking { notebook.all()!!.isEmpty() })
    }

    @Test fun aNewNotesDraftSurvivesRestore() {
        val restoration = open(); waitFor("Search notes"); pencil()
        type("Half a thought")
        restoration.emulateSavedInstanceStateRestore()
        waitFor("Half a thought")
        rule.onNodeWithText("Done").assertExists()
    }

    @Test fun referencesShowOnlyWhenTheLastRefreshFailed() {
        refs = RefStatus(2, System.currentTimeMillis() - 3_600_000L * 3, "download failed")
        open()
        waitFor("References didn't update · 3 h ago")
    }

    @Test fun theListIsGroupedByTime() {
        val now = System.currentTimeMillis(); val day = 24 * 3_600_000L
        val clock = java.util.concurrent.atomic.AtomicLong(now)
        val book = Notebook(prefs, { clock.get() }, StorageCipher({ key }, { }))
        runBlocking {
            clock.set(now - 20 * day); book.add("Old one", "voice", null)
            clock.set(now - 3 * day); book.add("Midweek one", "typed", null)
            clock.set(now); book.add("Fresh one", "typed", null)
        }
        val store = Store(); val agent = Agent(store, brain, emptyList(), System::currentTimeMillis, scope)
        rule.setContent { HomeScreen(agent, store, null, null, notebook = book, referenceStatus = { null }) }
        rule.onNodeWithText("Notes ›").performClick()
        waitFor("Fresh one")
        listOf("Today", "This week", "Earlier").forEach { rule.onNodeWithText(it).assertExists() }
        val zone = java.time.ZoneId.systemDefault(); fun f(p: String, at: Long) = java.time.format.DateTimeFormatter.ofPattern(p, java.util.Locale.getDefault()).format(java.time.Instant.ofEpochMilli(at).atZone(zone))
        rule.onNodeWithText("typed · ${f("HH:mm", now)}").assertExists()
        rule.onNodeWithText("typed · ${f("EEE", now - 3 * day)}").assertExists()
        rule.onNodeWithText("on a walk · ${f("d MMM", now - 20 * day)}").assertExists()
        rule.onNodeWithText("Export all notes").assertDoesNotExist() // Share all notes lives in Settings now (15 Dec)
    }

    @Test fun aTapInTheEmptyHeaderDeletesNothingButDeleteDoes() {
        runBlocking { notebook.add("Do not lose me", "typed", null) }
        open(); waitFor("Do not lose me"); rule.onNodeWithText("Do not lose me").performClick(); waitFor("Done")
        val l = rule.onNodeWithText("‹ Notes").fetchSemanticsNode().boundsInRoot; val r = rule.onNodeWithText("Delete").fetchSemanticsNode().boundsInRoot
        rule.onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset((l.right + r.left) / 2, r.center.y)) }
        rule.waitForIdle(); Thread.sleep(500); rule.waitForIdle()
        rule.onNodeWithText("Done").assertExists()
        assertEquals(1, runBlocking { notebook.all()!!.size })
        rule.onNodeWithText("Delete").performClick()
        waitFor("Say or type: make a note of …")
        assertTrue(runBlocking { notebook.all()!!.isEmpty() })
    }

    private val homeTap = androidx.compose.runtime.mutableLongStateOf(0L)
    private fun openWithHomeTap() {
        val store = Store(); val agent = Agent(store, brain, emptyList(), System::currentTimeMillis, scope)
        rule.setContent { HomeScreen(agent, store, null, null, homeTap = homeTap.longValue, notebook = notebook, referenceStatus = { refs }) }
        rule.onNodeWithText("Notes ›").performClick()
    }
    private fun texts() = runBlocking { notebook.all()!!.map { it.text } }

    @Test fun theHomeGestureMidDraftSavesTheNote() {
        openWithHomeTap(); waitFor("Search notes"); pencil()
        type("Written, then Home")
        homeTap.longValue = 1                                                   // the launcher Home gesture
        rule.waitUntil(30_000) { texts() == listOf("Written, then Home") }
        assertEquals("typed", runBlocking { notebook.all()!!.single().origin })
    }

    @Test fun theHomeGestureMidEditSavesTheEdit() {
        runBlocking { notebook.add("Before", "typed", null) }
        openWithHomeTap(); waitFor("Before"); rule.onNodeWithText("Before").performClick(); waitFor("Done")
        type("After")
        homeTap.longValue = 1
        rule.waitUntil(30_000) { texts() == listOf("After") }
    }

    @Test fun aVoiceEditWhileTheEditorIsOpenKeepsBothVersions() {
        runBlocking { notebook.add("Original", "typed", null) }
        open(); waitFor("Original"); rule.onNodeWithText("Original").performClick(); waitFor("Done")
        runBlocking { notebook.edit(notebook.all()!!.single().id, "Voice edit") }   // by voice, while the editor is open
        type("Typed edit")
        rule.onNodeWithText("Done").performClick()
        waitFor("The note changed meanwhile; your version is saved as its own note.")
        assertEquals(setOf("Voice edit", "Typed edit"), texts().toSet())          // nothing overwritten
        assertEquals(2, texts().size)
    }

    @Test fun aNoteDeletedElsewhereIsSavedAsANewOneOnDone() {
        runBlocking { notebook.add("Original", "typed", null) }
        open(); waitFor("Original"); rule.onNodeWithText("Original").performClick(); waitFor("Done")
        type("Kept words")
        runBlocking { notebook.delete(notebook.all()!!.single().id) }
        rule.onNodeWithText("Done").performClick()
        rule.waitUntil(30_000) { texts() == listOf("Kept words") }
    }

    /** Codex: rotating tore the editor down and that saved, so Done afterwards made a second note. Rotation must not save. */
    @Test fun rotatingMidEditThenDoneUpdatesTheOneNote() {
        runBlocking { notebook.add("Before", "typed", null) }
        val restoration = open(); waitFor("Before"); rule.onNodeWithText("Before").performClick(); waitFor("Done")
        type("Typed one")
        restoration.emulateSavedInstanceStateRestore()
        waitFor("Done"); rule.onNode(hasSetTextAction()).assertTextEquals("Typed one")
        type("Typed two")
        rule.onNodeWithText("Done").performClick()
        rule.waitUntil(30_000) { texts() == listOf("Typed two") }
        Thread.sleep(500)
        assertEquals(listOf("Typed two"), texts())          // exactly one note, updated
    }

    /** A write that holds the notebook while Done is tapped and Home follows at once: the queued save still happens, once. */
    @Test fun doneThenHomeWhileAWriteIsQueuedSavesOnce() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val slow = object : android.content.SharedPreferences by prefs {
            @Volatile var hold = false
            override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor by prefs.edit() {
                val e = prefs.edit()
                override fun putString(k: String, v: String?) = apply { e.putString(k, v) }
                override fun commit(): Boolean { if (hold) gate.await(); return e.commit() }
            }
        }
        val book = Notebook(slow, System::currentTimeMillis, StorageCipher({ key }, { }))
        val store = Store(); val agent = Agent(store, brain, emptyList(), System::currentTimeMillis, scope)
        rule.setContent { HomeScreen(agent, store, null, null, homeTap = homeTap.longValue, notebook = book, referenceStatus = { null }) }
        rule.onNodeWithText("Notes ›").performClick(); waitFor("Search notes"); pencil()
        type("Queued words")
        slow.hold = true
        Thread { runBlocking { book.add("Holding the lock", "voice", null) } }.start()   // a write that is mid-commit
        Thread.sleep(500)
        rule.onNodeWithText("Done").performClick()
        rule.waitForIdle()
        homeTap.longValue = 1                                                       // Home, with the save still waiting its turn
        rule.waitForIdle(); Thread.sleep(300)
        gate.countDown()
        rule.waitUntil(30_000) { runBlocking { book.all()!!.map { it.text }.toSet() } == setOf("Holding the lock", "Queued words") }
        Thread.sleep(500)
        assertEquals(2, runBlocking { book.all()!!.size })
    }

    @Test fun noNotebookNoLink() {
        val store = Store()
        rule.setContent { HomeScreen(Agent(store, brain, emptyList(), System::currentTimeMillis, scope), store, null, null) }
        rule.onNodeWithText("Notes ›").assertDoesNotExist()
    }
}

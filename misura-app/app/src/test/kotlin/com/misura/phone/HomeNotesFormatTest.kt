package com.misura.phone

import android.app.Application
import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.Agent
import com.misura.core.agent.Brain
import com.misura.core.agent.BrainReply
import com.misura.core.agent.Session
import com.misura.core.agent.SessionStore
import com.misura.core.agent.ToolSpec
import com.misura.core.agent.Turn
import com.misura.phone.brain.NOTE_MAX
import com.misura.phone.brain.NOTE_MD
import com.misura.phone.brain.Notebook
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.cards.NothingCardsTest
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/** Formatting in the Notes editor, through the real Home: no Markdown symbol on screen, Markdown in the store (PR B). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@OptIn(ExperimentalTestApi::class)
class HomeNotesFormatTest {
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
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("home-notes-fmt-${System.nanoTime()}", Context.MODE_PRIVATE)
    private val notebook = Notebook(prefs, System::currentTimeMillis, StorageCipher({ key }, { }))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val systemFonts = Looks.fontDir
    @After fun resetLook() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    private fun waitFor(text: String) = rule.waitUntil(30_000) { runCatching { rule.onNodeWithText(text).assertExists() }.isSuccess }
    private fun open() {
        val store = Store()
        val agent = Agent(store, brain, emptyList(), System::currentTimeMillis, scope)
        rule.setContent { HomeScreen(agent, store, null, null, notebook = notebook, referenceStatus = { null }) }
        rule.onNodeWithText("Notes ›").performClick()
    }
    private fun pencil() { open(); waitFor("Search notes"); rule.onNodeWithContentDescription("New note").performClick(); waitFor("Write a note…") }
    private val field get() = rule.onNode(hasSetTextAction())
    private fun tap(button: String) = rule.onNodeWithContentDescription(button).performClick()
    private fun done() = rule.onNodeWithText("Done").performClick()
    private fun stored() = runBlocking { notebook.all()!! }
    private fun storedAfterDone(): String { done(); rule.waitUntil(30_000) { stored().isNotEmpty() && notebook.editing.session == null }; return stored().single().text }
    private fun state(button: String) = rule.onNodeWithContentDescription(button).fetchSemanticsNode().config.getOrElse(SemanticsProperties.StateDescription) { "" }
    /** What the editor's session holds now (the words Done would save), as Markdown. */
    private fun draft() = notebook.editing.session!!.text

    @Test fun selectAWordBoldDoneStoresMarkdownAndTheListShowsPlainWords() {
        pencil()
        field.performTextReplacement("buy oat milk")
        field.performTextInputSelection(TextRange(8, 12))
        assertEquals("off", state("Bold"))
        tap("Bold")
        assertEquals("on", state("Bold"))                       // TalkBack: "Bold, on"
        field.assertTextEquals("buy oat milk")                   // no symbol on screen
        assertEquals("buy oat **milk**", storedAfterDone())
        assertEquals(NOTE_MD, stored().single().fmt)
        waitFor("buy oat milk")                                  // the list: plain words
        rule.onNodeWithText("**", substring = true).assertDoesNotExist()
        // Search matches the words, not the Markdown.
        rule.onNode(hasSetTextAction()).performTextInput("oat milk")
        waitFor("buy oat milk")
        rule.onNodeWithText("No notes match.").assertDoesNotExist()
    }

    /** Rotation rebuilds the editor from the session's Markdown: the styles come back with the words. */
    @Test fun rotationKeepsTheStyles() {
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(rule)
        val store = Store(); val agent = Agent(store, brain, emptyList(), System::currentTimeMillis, scope)
        restoration.setContent { HomeScreen(agent, store, null, null, notebook = notebook, referenceStatus = { null }) }
        rule.onNodeWithText("Notes ›").performClick(); waitFor("Search notes")
        rule.onNodeWithContentDescription("New note").performClick(); waitFor("Write a note…")
        field.performTextReplacement("keep this")
        field.performTextInputSelection(TextRange(5, 9)); tap("Bold")
        restoration.emulateSavedInstanceStateRestore()
        waitFor("Done")
        field.assertTextEquals("keep this")
        field.performTextInputSelection(TextRange(5, 9))
        assertEquals("on", state("Bold"))
        assertEquals("keep **this**", storedAfterDone())
    }

    @Test fun boldAtTheCursorAppliesToWhatIsTypedNext() {
        pencil()
        field.performTextReplacement("buy ")
        tap("Bold")
        assertEquals("on", state("Bold"))
        field.performTextInput("milk")
        tap("Bold")
        field.performTextInput(" now")
        assertEquals("buy **milk** now", storedAfterDone())
    }

    @Test fun italicToggles() {
        pencil()
        field.performTextReplacement("an idea")
        field.performTextInputSelection(TextRange(3, 7))
        tap("Italic")
        assertEquals("an *idea*", draft())
        tap("Italic")                                            // again: off
        assertEquals("an idea", draft())
    }

    @Test fun bulletAndCheckboxTurnLinesOnAndOff() {
        pencil()
        field.performTextReplacement("eggs\nmilk")
        field.performTextInputSelection(TextRange(0, 9))         // both lines
        tap("Bullet list")
        field.assertTextEquals("• eggs\n• milk")
        assertEquals("- eggs\n- milk", draft())
        tap("Bullet list")
        field.assertTextEquals("eggs\nmilk")
        tap("Checkbox list")
        field.assertTextEquals("☐ eggs\n☐ milk")
        assertEquals("- [ ] eggs\n- [ ] milk", draft())
    }

    @Test fun enterContinuesAListAndEnterOnAnEmptyItemEndsIt() {
        pencil()
        field.performTextReplacement("eggs")
        tap("Checkbox list")
        field.performTextInputSelection(TextRange(6))
        field.performTextInput("\n")
        field.assertTextEquals("☐ eggs\n☐ ")
        field.performTextInput("milk"); field.performTextInput("\n")
        field.assertTextEquals("☐ eggs\n☐ milk\n☐ ")
        field.performTextInput("\n")                             // an empty item: the list ends
        field.assertTextEquals("☐ eggs\n☐ milk\n")
        field.performTextInput("after")
        assertEquals("- [ ] eggs\n- [ ] milk\nafter", storedAfterDone())
    }

    @Test fun aTapOnTheBoxTicksItAndTalkBackHasTheToggle() {
        pencil()
        field.performTextReplacement("☐ call back\n☐ pay rent")
        // A tap on the first line's box (the field's top-left corner).
        field.performTouchInput { click(Offset(6f, 12f)) }
        field.assertTextEquals("☑ call back\n☐ pay rent")
        // TalkBack: one action per checkbox line, named by its state and words.
        val actions = field.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertTrue(actions.map { it.label }.toString(), actions.any { it.label == "Uncheck: call back" } && actions.any { it.label == "Check: pay rent" })
        rule.runOnUiThread { actions.first { it.label == "Check: pay rent" }.action() }
        field.assertTextEquals("☑ call back\n☑ pay rent")
        assertEquals("- [x] call back\n- [x] pay rent", storedAfterDone())
    }

    @Test fun undoRestoresTheWordsAndTheStyles() {
        pencil()
        field.performTextReplacement("buy milk")
        field.performTextInputSelection(TextRange(4, 8))
        tap("Bold")
        assertEquals("buy **milk**", draft())
        field.performTextInputSelection(TextRange(8))
        Thread.sleep(1_100)                                       // a new typing run
        field.performTextInput(" now")
        assertEquals("buy **milk now**", draft())
        fun undo() = field.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        undo(); assertEquals("buy **milk**", draft())
        undo(); assertEquals("buy milk", draft())                 // the bold is undone too
        field.performKeyInput { withKeyDown(Key.CtrlLeft) { withKeyDown(Key.ShiftLeft) { pressKey(Key.Z) } } }
        assertEquals("buy **milk**", draft())                     // and redone
    }

    /** What autocorrect does: a styled word replaced by another keeps its style (the replacement covers the whole styled word). */
    @Test fun aReplacedBoldWordStaysBold() {
        pencil()
        field.performTextReplacement("buy milk now")
        field.performTextInputSelection(TextRange(4, 8)); tap("Bold")
        field.performTextInputSelection(TextRange(4, 8))
        field.performTextInput("bread")                           // the word replaced in one change, as a suggestion or autocorrect does
        assertEquals("buy **bread** now", draft())
        field.performTextInputSelection(TextRange(0, 3))
        field.performTextInput("get")                             // an unstyled word stays unstyled
        assertEquals("get **bread** now", draft())
    }

    /** Codex P2: an autocorrect (a replacement) right after typing is its own undo step; undo brings back the typed word, not an empty line. */
    @Test fun undoAfterAutocorrectRestoresTheTypedWord() {
        pencil()
        field.performTextInput("Call teh")
        field.performTextInputSelection(TextRange(5, 8))
        field.performTextInput("the ")                            // autocorrect, within the same second
        assertEquals("Call the", draft())
        field.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
        field.assertTextEquals("Call teh")
    }

    private fun typeKeys(words: String) = words.forEach { field.performTextInput(it.toString()) }   // one key at a time, inside one second
    private fun ctrlZ() = field.performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }

    /** Codex re-check P2: a suggestion accepted mid-run ("Ann" → "Anna") is its own step: undo brings back "Call Ann", never an empty line. */
    @Test fun undoAfterASuggestionRestoresWhatWasTyped() {
        pencil()
        typeKeys("Call Ann")
        field.performTextInputSelection(TextRange(5, 8))
        field.performTextInput("Anna")
        ctrlZ()
        field.assertTextEquals("Call Ann")
    }

    /** Codex re-check P2: typing after the cursor moved starts a new step: undo of an Enter at the line start keeps the word typed before. */
    @Test fun undoAfterMovingTheCursorKeepsTheEarlierWord() {
        pencil()
        typeKeys("Call Anna")
        field.performTextInputSelection(TextRange(0))
        field.performTextInput("\n")
        ctrlZ()
        field.assertTextEquals("Call Anna")
    }

    /** Undo takes back the last word, not the whole line typed in one go. */
    @Test fun undoOnALongLineRemovesOnlyTheLastWord() {
        pencil()
        typeKeys("one two three")
        ctrlZ()
        field.assertTextEquals("one two ")
        ctrlZ()
        field.assertTextEquals("one ")
    }

    /** Codex P2: ☐ over a ticked line and a plain one keeps the tick and boxes only the plain line; again (all boxes) takes them off. */
    @Test fun checkboxOverMixedLinesKeepsTheTicks() {
        pencil()
        field.performTextReplacement("☑ booked train\nbook hotel")
        field.performTextInputSelection(TextRange(0, 25))
        tap("Checkbox list")
        field.assertTextEquals("☑ booked train\n☐ book hotel")
        tap("Checkbox list")
        field.assertTextEquals("booked train\nbook hotel")
    }

    /** Codex P2: a tap on the first word next to a box places the cursor; it never ticks. */
    @Test fun aTapOnTheFirstWordDoesNotTick() {
        pencil()
        field.performTextReplacement("☐ pay rent")
        val layout = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        field.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
        val p = layout.single().getBoundingBox(2)                 // the "p" of "pay"
        field.performTouchInput { click(Offset(p.left + 1f, p.center.y)) }
        field.assertTextEquals("☐ pay rent")
    }

    /** Codex P3: Enter between a box and its words splits the item; it is not an empty item (the box and the words stay). */
    @Test fun enterBeforeTheWordsOfAnItemKeepsTheItem() {
        pencil()
        field.performTextReplacement("☑ booked train")
        field.performTextInputSelection(TextRange(2))
        field.performTextInput("\n")
        field.assertTextEquals("☑ \n☑ booked train")
    }

    @Test fun aPastedListKeepsItsGlyphs() {
        pencil()
        field.performTextInput("• eggs\n☐ milk\n☑ bread")        // one insertion, as a paste is
        field.assertTextEquals("• eggs\n☐ milk\n☑ bread")
        assertEquals("- eggs\n- [ ] milk\n- [x] bread", storedAfterDone())
    }

    @Test fun theLimitCountsWordsNotGlyphs() {
        pencil()
        field.performTextReplacement("☐ " + "x".repeat(NOTE_MAX))
        rule.onNodeWithText("Done").assertIsEnabled()
        rule.onNodeWithText("$NOTE_MAX / $NOTE_MAX").assertExists()
        field.performTextReplacement("☐ " + "x".repeat(NOTE_MAX + 1))
        rule.onNodeWithText("Done").assertIsNotEnabled()
    }

    @Test fun aLegacyNoteWithLiteralsStaysLiteral() {
        runBlocking { notebook.add("2 * 3, and - not a list\n- milk", "voice", null) }
        open(); waitFor("2 * 3, and - not a list\n- milk")
        rule.onNodeWithText("2 * 3, and - not a list\n- milk").performClick(); waitFor("Done")
        field.assertTextEquals("2 * 3, and - not a list\n- milk")
        done(); waitFor("Search notes")
        assertNull(stored().single().fmt)                         // opened and left unchanged: not rewritten
        rule.onNodeWithText("2 * 3, and - not a list\n- milk").performClick(); waitFor("Done")
        field.performTextInputSelection(TextRange(30)); field.performTextInput(" ok")
        assertEquals("2 \\* 3, and - not a list\n\\- milk ok", storedAfterDone())
        waitFor("2 * 3, and - not a list\n- milk ok")             // shown as it was typed
    }

    private fun drawsTheButtons(look: Look) {
        Looks.fontDir = NothingCardsTest.fonts; Looks.use(look)
        pencil()
        listOf("Bold", "Italic", "Bullet list", "Checkbox list").forEach { rule.onNodeWithContentDescription(it).assertExists() }
        rule.onNodeWithText("Done").assertExists()
    }
    @Test fun misuraLookDrawsTheFormatButtons() = drawsTheButtons(Look.MISURA)
    @Test fun nothingLookDrawsTheFormatButtons() = drawsTheButtons(Look.NOTHING)

    /** What the share sheet was opened with: the chooser's inner ACTION_SEND text. */
    private fun sharedText(): String? {
        val chooser = org.robolectric.Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity ?: return null
        @Suppress("DEPRECATION") val send = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertEquals(android.content.Intent.ACTION_SEND, send.action)
        return send.getStringExtra(android.content.Intent.EXTRA_TEXT)
    }
    private fun longPress(text: String) = rule.onNodeWithText(text).performTouchInput { longClick() }

    /** Long-press a note (14 Dec mockup): Share sends that note's words as the list shows them, never the Markdown; Delete removes it like the swipe. */
    @Test fun longPressShareSendsThePlainWordsOfAFormattedNote() {
        pencil(); field.performTextReplacement("buy oat milk"); field.performTextInputSelection(TextRange(8, 12)); tap("Bold")
        assertEquals("buy oat **milk**", storedAfterDone())
        waitFor("buy oat milk")
        longPress("buy oat milk")
        waitFor("Share"); rule.onNodeWithText("Delete").assertExists()
        rule.onNodeWithText("Share").performClick()
        val text = sharedText()
        assertEquals("buy oat milk", text)
        assertFalse(text!!.contains("**"))
    }

    @Test fun longPressDeleteRemovesTheNote() {
        runBlocking { notebook.add("Do not keep me", "typed", null) }
        open(); waitFor("Do not keep me")
        longPress("Do not keep me")
        waitFor("Share"); rule.onNodeWithText("Delete").performClick()
        rule.waitUntil(30_000) { stored().isEmpty() }
        rule.waitUntil(30_000) { runCatching { rule.onNodeWithText("Do not keep me").assertDoesNotExist() }.isSuccess }
    }
}

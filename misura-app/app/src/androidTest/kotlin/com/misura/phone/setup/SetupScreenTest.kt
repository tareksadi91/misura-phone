package com.misura.phone.setup

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import com.misura.phone.brain.PrefsToken
import com.misura.phone.debug.EXA_KEY
import com.misura.phone.debug.SA_KEY
import com.misura.phone.store.privateString
import com.misura.phone.store.putPrivateString
import com.misura.phone.store.StorageCipher
import com.misura.phone.brain.CredentialInput
import com.misura.phone.brain.ModelProvider
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import android.content.Intent
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import com.misura.phone.notify.NotificationAccess
import com.misura.phone.notify.MisuraListener

class SetupScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var settings: CredentialSettings

    @Before fun setup() {
        prefs = rule.activity.getSharedPreferences("setup-ui-${System.nanoTime()}", Context.MODE_PRIVATE)
        prefs.putPrivateString(PrefsToken.KEY, "synthetic-token")
        prefs.edit().putString("project", "example-project").commit()
        settings = CredentialSettings(prefs)
    }

    /** Routines are listed in settings and the owner can remove one there, without the agent. */
    @Test fun routinesAreListedAndRemovableInSettings() {
        val prefs = rule.activity.getSharedPreferences("routines", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = com.misura.phone.routine.RoutineStore(rule.activity)
        store.put(com.misura.phone.routine.Saved(com.misura.core.routine.Routine("r-set", "Train check",
            com.misura.core.routine.Trigger.Time(8, 0, com.misura.phone.routine.parseDays("weekdays")!!), "Is my train late?")))
        try {
            rule.setContent { SetupScreen(rule.activity, settings) {} }
            rule.waitUntil(5_000) { rule.onAllNodes(androidx.compose.ui.test.hasText("Train check")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Weekdays at 08:00").performScrollTo().assertExists()
            rule.onAllNodes(androidx.compose.ui.test.hasText("Is my train late?", substring = true)).fetchSemanticsNodes().isEmpty().let { org.junit.Assert.assertTrue(it) } // title and when only (15 Dec)
            rule.onNodeWithText("Train check").performScrollTo().performClick()
            rule.onNodeWithText("Remove").performScrollTo().performClick()
            rule.waitUntil(5_000) { store.all().isEmpty() }
        } finally { prefs.edit().clear().commit() }
    }

    @Test fun secretEntryIsPasswordProtectedAndSavedOnlyOnTap() {
        rule.setContent { SetupScreen(rule.activity, settings) {} }
        awaitForm()
        rule.onNodeWithText("Web search · Native").performScrollTo().performClick()
        rule.onNodeWithText("Exa").performClick()
        val field = rule.onNodeWithContentDescription("Exa key")
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            .performTextInput("synthetic-exa")
        assertFalse(prefs.contains(EXA_KEY))
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        rule.onNodeWithText("Save keys").performScrollTo().performClick()
        rule.waitUntil(5000) { prefs.privateString(EXA_KEY) == "synthetic-exa" }
        field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
    }

    @Test fun encryptedCredentialsStayOffMainThreadThroughPollingSelectionAndSave() {
        val threads = CopyOnWriteArrayList<Thread>()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = StorageCipher({ threads.add(Thread.currentThread()); key }, {})
        prefs.edit().clear().commit()
        settings = CredentialSettings(prefs, cipher)
        settings.saveConfiguration(CredentialInput(ModelProvider.OPENAI, "fixture-model", "synthetic-primary", "", "", "synthetic-exa"))
        // Keep legacy Exa inference and encrypted-blank account semantics in the fixture.
        prefs.edit().remove("search_provider").putString(SA_KEY, cipher.encrypt("")).commit()
        val savedPrimary = prefs.getString("api_key_OPENAI", null)
        val savedExa = prefs.getString(EXA_KEY, null)
        assertTrue(savedPrimary!!.startsWith(StorageCipher.PREFIX))
        assertTrue(savedExa!!.startsWith(StorageCipher.PREFIX))
        threads.clear()

        rule.setContent { SetupScreen(rule.activity, settings) {} }
        awaitMain()
        rule.onNodeWithText("Done").performScrollTo().assertIsEnabled()
        awaitForm()
        assertTrue("The encrypted fixture must actually be read", threads.isNotEmpty())
        assertFalse("Initial composition read a key on main", threads.contains(Looper.getMainLooper().thread))
        rule.onAllNodesWithText("Saved; leave blank to keep").assertCountEquals(2)
        val loadedReads = threads.size
        val started = SystemClock.uptimeMillis()
        rule.waitUntil(3000) { SystemClock.uptimeMillis() - started >= 1200 }
        fun choose(current: String, choice: String) {
            rule.onNodeWithText(current).performScrollTo().performClick()
            rule.onNodeWithText(choice).performClick()
        }
        choose("Model provider · OpenAI", "Gemini")
        choose("Model provider · Gemini", "OpenAI")
        choose("Web search · Exa", "Tavily")
        rule.onNodeWithContentDescription("Tavily key").performScrollTo().performTextInput("synthetic-tavily")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        assertEquals("Polling and editing must use loaded flags", loadedReads, threads.size)
        rule.onNodeWithText("Save keys").performScrollTo().performClick()
        rule.waitUntil(5000) { rule.onAllNodes(hasText("Saved. Not tested yet.")).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText("Saved; leave blank to keep").assertCountEquals(2)
        rule.onNodeWithContentDescription("Tavily key")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        assertEquals(savedPrimary, prefs.getString("api_key_OPENAI", null))
        assertEquals(savedExa, prefs.getString(EXA_KEY, null))
        assertEquals("synthetic-tavily", settings.route().searchKey)
        assertFalse("Saving/status refresh read a key on main", threads.contains(Looper.getMainLooper().thread))
    }

    private fun awaitMain() {
        rule.waitUntil(5000) { rule.onAllNodes(hasText("Setup", ignoreCase = true)).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Settings opens on its main page; the keys live on "Model and keys" (10 Dec clean-up). */
    private fun awaitForm() {
        awaitMain()
        rule.onAllNodesWithText("Model and keys").onFirst().performScrollTo().performClick()
        rule.waitUntil(5000) { rule.onAllNodes(hasText("Save keys")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun openPage(row: String) {
        awaitMain()
        rule.onNodeWithText(row).performScrollTo().performClick()
    }

    @Test fun restoringScreenDoesNotRestoreUnsavedSecrets() {
        val provider = com.misura.phone.brain.ModelProvider.OPENAI
        settings.saveConfiguration(com.misura.phone.brain.CredentialInput(provider, provider.defaultModel,
            "saved-primary", "", "", "saved-exa"))
        val restoration = StateRestorationTester(rule)
        var registry: SaveableStateRegistry? = null
        restoration.setContent {
            registry = LocalSaveableStateRegistry.current
            SetupScreen(rule.activity, settings) {}
        }
        awaitForm()
        val primary = rule.onNodeWithContentDescription("OpenAI API key")
        val search = rule.onNodeWithContentDescription("Exa key")
        primary.performScrollTo().performTextInput("unsaved-synthetic-primary")
        search.performScrollTo().performTextInput("unsaved-synthetic-exa")
        rule.runOnIdle {
            val state = checkNotNull(registry).performSave().toString()
            assertFalse(state.contains("unsaved-synthetic"))
        }
        restoration.emulateSavedInstanceStateRestore()
        // The open page is restored (the keys page), never the unsaved secrets.
        rule.waitUntil(5000) { rule.onAllNodes(hasText("Save keys")).fetchSemanticsNodes().isNotEmpty() }
        primary.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        search.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        assertEquals("saved-exa", prefs.privateString(EXA_KEY))
        assertEquals("saved-primary", settings.route().apiKey)
    }

    @Test fun freshSetupSwitchesAccountsWithoutCarryingKeysAndAcceptsOptionalSearch() {
        prefs.edit().clear().commit()
        rule.setContent { SetupScreen(rule.activity, settings) {} }
        awaitForm()
        fun choose(current: String, choice: String) {
            rule.onNodeWithText(current).performScrollTo().performClick()
            rule.onNodeWithText(choice).performClick()
        }
        choose("Model provider · Vertex", "Gemini")
        rule.onNodeWithContentDescription("Gemini API key").performScrollTo().performTextInput("discard-me")
        choose("Model provider · Gemini", "OpenAI")
        val primary = rule.onNodeWithContentDescription("OpenAI API key")
        primary.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
            .performScrollTo().performTextInput("synthetic-primary")
        choose("Web search · Native", "Tavily")
        rule.onNodeWithContentDescription("Tavily key").performScrollTo().performTextInput("discard-search")
        choose("Web search · Tavily", "Context.dev")
        val search = rule.onNodeWithContentDescription("Context.dev key")
        search.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
            .performScrollTo().performTextInput("synthetic-search")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        rule.onNodeWithText("Save keys").performScrollTo().performClick()
        rule.waitUntil(5000) { settings.configured() }
        rule.onNodeWithText("Saved. Not tested yet.").assertExists()
        primary.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        search.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")))
        assertFalse(settings.route().googleAvailable)
        assertEquals("synthetic-search", settings.route().searchKey)
    }

    @Test fun freshGeminiSetupUsesOnlyItsKey() = assertFreshProvider(com.misura.phone.brain.ModelProvider.GEMINI)

    @Test fun freshAnthropicSetupUsesOnlyItsKey() = assertFreshProvider(com.misura.phone.brain.ModelProvider.ANTHROPIC)

    private fun assertFreshProvider(provider: com.misura.phone.brain.ModelProvider) {
        prefs.edit().clear().commit()
        rule.setContent { SetupScreen(rule.activity, settings) {} }
        awaitForm()
        rule.onNodeWithText("Model provider · Vertex").performScrollTo().performClick()
        rule.onNodeWithText(provider.label).performClick()
        rule.onNodeWithContentDescription("${provider.label} API key").performScrollTo().performTextInput("synthetic-key")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        rule.onNodeWithText("Save keys").performScrollTo().performClick()
        rule.waitUntil(5000) { settings.configured() }
        val saved = settings.route()
        assertEquals(provider, saved.provider)
        assertEquals("synthetic-key", saved.apiKey)
        assertFalse(saved.googleAvailable)
        assertEquals(com.misura.phone.brain.SearchProvider.NATIVE, saved.searchProvider)
    }

    @Test fun unsupportedSavedSelectionsRequireExplicitReplacement() {
        prefs.edit().putString("model_provider", "future-model").putString("search_provider", "future-search").commit()
        val before = prefs.all.toMap()
        rule.setContent { SetupScreen(rule.activity, settings) {} }
        awaitForm()
        val save = rule.onNodeWithText("Save keys")
        save.assertIsNotEnabled()
        rule.onNodeWithText("Model provider · Unsupported selection").performScrollTo().performClick()
        rule.onNodeWithText("Vertex").performClick()
        save.assertIsNotEnabled()
        assertEquals(before, prefs.all)
        assertFalse(settings.configured())
        rule.onNodeWithText("Web search · Unsupported selection").performScrollTo().performClick()
        rule.onNodeWithText("Native").performClick()
        assertEquals(before, prefs.all)
        save.performScrollTo().performClick()
        rule.waitUntil(5000) { settings.configured() }
        assertEquals("VERTEX", prefs.getString("model_provider", null))
        assertEquals("NATIVE", prefs.getString("search_provider", null))
    }

    @Test fun invalidServiceAccountDoesNotReplaceWorkingCredentials() {
        rule.setContent { SetupScreen(rule.activity, settings) {} }
        awaitForm()
        rule.onNodeWithContentDescription("Service-account JSON").performScrollTo().performTextInput("not-json")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        rule.onNodeWithText("Save keys").performScrollTo().performClick()
        rule.waitUntil(5000) { rule.onAllNodes(androidx.compose.ui.test.hasText("Paste complete service-account JSON.")).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("synthetic-token", prefs.privateString(PrefsToken.KEY))
        assertFalse(prefs.contains(com.misura.phone.debug.SA_KEY))
    }

    @Test fun setupWindowBlocksScreenshots() {
        ActivityScenario.launch<SetupActivity>(Intent(rule.activity, SetupActivity::class.java)).use { scenario ->
            scenario.onActivity { activity ->
                assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            }
        }
    }

    @Test fun blockedAppStaysEditableAfterItsNotificationDisappears() {
        val pkg = "com.misura.testapp"
        val access = NotificationAccess(rule.activity)
        val allowed = access.allows(pkg)
        try {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("am force-stop $pkg").use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
            rule.waitUntil(5000) { MisuraListener.instance?.activeNotifications?.none { it.packageName == pkg } != false }
            access.setBlocked(pkg, true)
            rule.setContent { SetupScreen(rule.activity, settings) {} }
            openPage("Apps and notifications")
            rule.onNodeWithText("TestChat").performScrollTo().performClick()
            rule.runOnIdle { assertTrue(access.allows(pkg)) }
        } finally { access.setBlocked(pkg, !allowed) }
    }

    /** Owner, 10 Dec: after a wipe Bluetooth access was silently missing and headphone conversations ended without a word.
     *  What Misura needs and lacks is the first thing settings shows, with its fix in the row. */
    @Test fun missingAccessComesFirstWithItsFix() {
        val bt = android.Manifest.permission.BLUETOOTH_CONNECT
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm revoke ${rule.activity.packageName} $bt").use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes() }
        rule.setContent { SetupScreen(rule.activity, settings) {} }
        awaitMain()
        rule.onNodeWithText("Headphones").assertExists()
        rule.onNodeWithText("Needs Bluetooth").assertExists()
        val headphonesTop = rule.onNodeWithText("Headphones").fetchSemanticsNode().boundsInRoot.top
        val youTop = rule.onNodeWithText("You").fetchSemanticsNode().boundsInRoot.top
        assertTrue("missing access sits above the owner's own things", headphonesTop < youTop)
    }

    /** Owner, 10 Dec: Save buttons light up only after an edit. */
    @Test fun saveButtonsWaitForAnEdit() {
        rule.setContent { SetupScreen(rule.activity, settings) {} }
        awaitForm()
        val save = rule.onNodeWithText("Save keys")
        save.performScrollTo().assertIsNotEnabled()
        rule.onNodeWithContentDescription("Vertex project").performScrollTo().performTextInput("x")
        save.performScrollTo().assertIsEnabled()
    }

    /** Owner, 10 Dec: "about you" and what Misura learned are visible in settings; about is editable, a learned line can be forgotten there. */
    @Test fun youPageShowsAboutAndLearnedAndForgets() {
        val brain = rule.activity.getSharedPreferences("brain", Context.MODE_PRIVATE)
        val oldAbout = brain.getString(com.misura.phone.debug.ABOUT_KEY, null); val oldNotes = brain.getString(com.misura.phone.brain.NOTES_KEY, null)
        try {
            brain.putPrivateString(com.misura.phone.debug.ABOUT_KEY, "Synthetic briefing line")
            brain.putPrivateString(com.misura.phone.brain.NOTES_KEY, "2026-12-01: likes quiet places\n2026-12-02: walks to work")
            rule.setContent { SetupScreen(rule.activity, settings) {} }
            openPage("About you and what Misura learned")
            rule.waitUntil(5000) { rule.onAllNodes(hasText("walks to work")).fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Synthetic briefing line").assertExists()
            rule.onNodeWithText("likes quiet places").assertExists()
            // Forget the first line: the one after it must stay on screen (Codex P2, rows without identity).
            val forget = rule.onNodeWithText("likes quiet places").fetchSemanticsNode().let { n ->
                generateSequence<SemanticsNode>(n) { it.parent }.firstNotNullOf { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)?.firstOrNull { a -> a.label == "Forget" } }
            }
            rule.runOnIdle { forget.action() }
            rule.waitUntil(5000) { com.misura.phone.brain.notes(brain) == listOf("2026-12-02: walks to work") }
            Thread.sleep(600); rule.waitForIdle()
            rule.onNodeWithText("walks to work").assertIsDisplayed()
            rule.onNodeWithText("Save").performScrollTo().assertIsNotEnabled()
            rule.onNodeWithContentDescription("About you").performTextInput("More. ")
            rule.onNodeWithText("Save").performScrollTo().performClick()
            rule.waitUntil(5000) { brain.privateString(com.misura.phone.debug.ABOUT_KEY)?.contains("More.") == true }
        } finally {
            brain.edit().apply { if (oldAbout == null) remove(com.misura.phone.debug.ABOUT_KEY) else putString(com.misura.phone.debug.ABOUT_KEY, oldAbout) }
                .apply { if (oldNotes == null) remove(com.misura.phone.brain.NOTES_KEY) else putString(com.misura.phone.brain.NOTES_KEY, oldNotes) }.commit()
        }
    }
}

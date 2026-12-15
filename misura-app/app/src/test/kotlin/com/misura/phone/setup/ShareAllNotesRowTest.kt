package com.misura.phone.setup

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.misura.phone.brain.Notebook
import com.misura.phone.store.StorageCipher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/** Settings, You group: "Share all notes" shares every note as Markdown (what Notes' old Export line did), through the same shareOutcome (size limit tested there). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShareAllNotesRowTest {
    @get:Rule val compose = createComposeRule()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("share-all-${System.nanoTime()}", Context.MODE_PRIVATE)
    private val notebook = Notebook(prefs, System::currentTimeMillis, StorageCipher({ key }, { }))

    @Test fun sharesAllNotesAsMarkdown() {
        runBlocking { notebook.add("First note", "typed", null); notebook.add("Second note", "voice", null) }
        val shared = mutableListOf<String>()
        compose.setContent { ShareAllNotesRow(notebook, {}) { shared += it } }
        compose.onNodeWithText("Share all notes").performClick()
        compose.waitUntil(5_000) { shared.isNotEmpty() }
        val md = shared.single()
        assertTrue(md.startsWith("---\n") && md.contains("origin: voice") && md.contains("First note") && md.contains("Second note"))
    }
}

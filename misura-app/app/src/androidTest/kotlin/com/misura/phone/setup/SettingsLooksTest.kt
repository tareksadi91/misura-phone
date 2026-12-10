package com.misura.phone.setup

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.misura.phone.brain.PrefsToken
import com.misura.phone.cards.Look
import com.misura.phone.cards.Looks
import com.misura.phone.store.putPrivateString
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * The settings pages render in both looks (design-system §13 rule: every component test renders both). The Nothing look runs
 * only where Nothing OS's fonts can be read (a Nothing phone, or fonts placed in the app's files/nothing-fonts for a local
 * check); each page is also saved as a PNG in the app's files for an eye check, since the real settings window blocks screenshots.
 */
class SettingsLooksTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val systemFonts = Looks.fontDir
    @After fun reset() { Looks.fontDir = systemFonts; Looks.use(Look.MISURA) }

    @Test fun mainAndYouPagesRenderInEveryAvailableLook() {
        val ctx = rule.activity
        File(ctx.filesDir, "nothing-fonts").takeIf { it.isDirectory }?.let { Looks.fontDir = it }
        val prefs = ctx.getSharedPreferences("settings-looks-${System.nanoTime()}", Context.MODE_PRIVATE)
        prefs.putPrivateString(PrefsToken.KEY, "synthetic-token")
        prefs.edit().putString("project", "example-project").commit()
        val settings = CredentialSettings(prefs)
        var look by mutableStateOf(Look.MISURA)
        rule.setContent { key(look) { SetupScreen(ctx, settings) {} } }
        for (l in Looks.available()) {
            rule.runOnIdle { Looks.use(l); look = l }
            rule.waitUntil(5000) { rule.onAllNodes(hasText("Setup", ignoreCase = true)).fetchSemanticsNodes().isNotEmpty() }
            save(ctx, "settings-main-${l.name.lowercase()}")
            rule.onNodeWithText("About you and what Misura learned").performScrollTo().performClick()
            rule.waitUntil(5000) { rule.onAllNodes(hasText("What Misura learned", ignoreCase = true)).fetchSemanticsNodes().isNotEmpty() }
            save(ctx, "settings-you-${l.name.lowercase()}")
            rule.onNodeWithText("‹ Settings").performClick()
        }
    }

    private fun save(ctx: Context, name: String) {
        rule.waitForIdle()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File(ctx.filesDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

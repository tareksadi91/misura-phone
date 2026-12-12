package com.misura.phone.hidden

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.misura.core.shortcut.Shortcut
import com.misura.core.shortcut.Target
import com.misura.phone.MisuraGraph
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections

/** The side key's double press runs the picked Home shortcut through the same open a Home tap uses; one press, a slow second, or Off never does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SideKeyDoubleTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val opened = Collections.synchronizedList(mutableListOf<String>())
    private var prior: ((Context, String) -> Boolean)? = null

    @Before fun setUp() {
        MisuraGraph.init(ctx)
        prior = MisuraGraph.appOpener; MisuraGraph.appOpener = { _, pkg -> opened += pkg; true }
        MisuraGraph.shortcuts.keep(Shortcut("sc1", "Start notes", null, null, Target.App("com.example.notes"), 1L), null)
    }
    @After fun tearDown() { prior?.let { MisuraGraph.appOpener = it }; SideKey.setDouble(ctx, null) }

    private fun tap(at: Long) { SideKey.press(ctx, true, at); SideKey.press(ctx, false, at + 60) }
    private fun settle(): List<String> {
        repeat(50) { shadowOf(Looper.getMainLooper()).idle(); if (opened.isNotEmpty()) return opened.toList(); Thread.sleep(20) }
        return opened.toList()
    }

    @Test fun aDoublePressRunsThePickedShortcutOnce() {
        SideKey.setDouble(ctx, "sc1")
        tap(10_000); tap(10_200)
        assertEquals(listOf("com.example.notes"), settle())
        tap(10_400) // a third quick press after a double is a fresh first press
        assertEquals(listOf("com.example.notes"), settle())
    }

    @Test fun onePressOrASlowSecondNeverRunsIt() {
        SideKey.setDouble(ctx, "sc1")
        tap(20_000); tap(21_000)
        assertEquals(emptyList<String>(), settle())
    }

    @Test fun offOrARemovedShortcutRunsNothing() {
        tap(30_000); tap(30_200) // Off
        SideKey.setDouble(ctx, "gone"); tap(31_000); tap(31_200)
        assertEquals(emptyList<String>(), settle())
    }
}

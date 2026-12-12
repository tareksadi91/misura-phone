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
        // The key reads this context's store; the runner reads the graph's. On the phone both are the one app store; here an earlier
        // test may have built the graph on another context, so the shortcut goes into both.
        val sc = Shortcut("sc1", "Start notes", null, null, Target.App("com.example.notes"), 1L)
        com.misura.phone.shortcut.ShortcutStore(ctx).keep(sc, null); MisuraGraph.shortcuts.keep(sc, null)
    }
    // A press marks the phone as having a side key (Home then drops its Hold to talk button): later tests must not inherit that.
    @After fun tearDown() { prior?.let { MisuraGraph.appOpener = it }; SideKey.setDouble(ctx, null); SideKey.seen = false; SideKey.held = false }

    private fun tap(at: Long) { SideKey.press(ctx, true, at); SideKey.press(ctx, false, at + 60) }
    private fun settle(): List<String> {
        repeat(50) { shadowOf(Looper.getMainLooper()).idle(); if (opened.isNotEmpty()) return opened.toList(); Thread.sleep(20) }
        return opened.toList()
    }

    @Test fun aDoublePressRunsThePickedShortcutOnce() {
        SideKey.setDouble(ctx, "sc1")
        tap(10_000_000); tap(10_000_200)
        assertEquals(listOf("com.example.notes"), settle())
        tap(10_000_400) // a third quick press after a double is a fresh first press
        assertEquals(listOf("com.example.notes"), settle())
    }

    @Test fun onePressOrASlowSecondNeverRunsIt() {
        SideKey.setDouble(ctx, "sc1")
        tap(20_000_000); tap(21_000_000)
        assertEquals(emptyList<String>(), settle())
    }

    /** Talking (a hold), then pressing again right away, talks again: only a short first press starts a double. */
    @Test fun aHoldThenAQuickPressNeverRunsIt() {
        SideKey.setDouble(ctx, "sc1")
        SideKey.press(ctx, true, 40_000_000); SideKey.press(ctx, false, 42_000_000) // two seconds of talking
        tap(42_000_150)
        assertEquals(emptyList<String>(), settle())
    }

    @Test fun offOrARemovedShortcutRunsNothing() {
        tap(30_000_000); tap(30_000_200) // Off
        SideKey.setDouble(ctx, "gone"); tap(31_000_000); SideKey.press(ctx, true, 31_000_200)
        assertEquals(true, SideKey.held) // the second press talks as usual
        SideKey.press(ctx, false, 31_000_260)
        assertEquals(emptyList<String>(), settle())
    }
}

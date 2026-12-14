package com.misura.phone.hidden

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.misura.phone.hidden.A11yHeal.Action
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val US = "com.misura.phone/.hidden.MisuraAccessibility"
private const val OTHER = "com.other/com.other.Svc"

class A11yHealLogicTest {
    @Test fun decide() {
        assertEquals(Action.NONE, A11yHeal.decide(listed = true, connected = true, ownerOff = false, shizuku = true))
        assertEquals(Action.HEAL, A11yHeal.decide(false, false, false, true))
        assertEquals(Action.SKIPPED_OWNER_OFF, A11yHeal.decide(false, false, true, true))
        assertEquals(Action.SKIPPED_OWNER_OFF, A11yHeal.decide(false, false, true, false))
        assertEquals(Action.SKIPPED_NO_SHIZUKU, A11yHeal.decide(false, false, false, false))
        assertEquals(Action.REBIND, A11yHeal.decide(true, false, false, true))
        assertEquals(Action.REBIND, A11yHeal.decide(true, false, true, true)) // owner turned it back on: listed again
        assertEquals(Action.SKIPPED_NOT_ARMED, A11yHeal.decide(false, false, false, true, armed = false))
        // Codex re-check 14 Dec: listed but never connected right after an update = rebind, armed or not.
        assertEquals(Action.REBIND, A11yHeal.decide(true, false, false, true, armed = false))
        assertEquals(Action.SKIPPED_NO_SHIZUKU, A11yHeal.decide(true, false, false, false))
    }

    @Test fun addKeepsOthersAndNeverDuplicates() {
        assertEquals(US, A11yHeal.add(null, US))
        assertEquals(US, A11yHeal.add("", US))
        assertEquals("$OTHER:$US", A11yHeal.add(OTHER, US))
        assertEquals("$OTHER:$US", A11yHeal.add("$OTHER:$US", US))
        assertEquals("$OTHER:$US", A11yHeal.add("$US:$OTHER", US))
        // the long spelling of the same component is the same entry
        assertEquals("$OTHER:$US", A11yHeal.add("$OTHER:com.misura.phone/com.misura.phone.hidden.MisuraAccessibility", US))
    }

    @Test fun removeKeepsOthers() {
        assertEquals(OTHER, A11yHeal.remove("$OTHER:$US", US))
        assertEquals("", A11yHeal.remove(US, US))
        assertEquals("", A11yHeal.remove(null, US))
        assertEquals(OTHER, A11yHeal.remove(OTHER, US))
    }

    @Test fun isListed() {
        assertFalse(A11yHeal.isListed(null, US)); assertFalse(A11yHeal.isListed("", US)); assertFalse(A11yHeal.isListed(OTHER, US))
        assertTrue(A11yHeal.isListed("$OTHER:$US", US))
        assertTrue(A11yHeal.isListed("com.misura.phone/com.misura.phone.hidden.MisuraAccessibility", US))
    }

    private class Rig(var list: String?, var shizuku: Boolean = true, var connected: Boolean = false, var off: Boolean = false, var armed: Boolean = true,
                      val whileBinding: (Rig) -> Unit = {}) {
        val lines = mutableListOf<String>(); val cmds = mutableListOf<List<String>>()
        val heal = A11yHeal(US, { list }, { connected }, { shizuku }, { whileBinding(this) }, { a ->
            cmds += a.toList()
            if (a[1] == "put" && a[3] == "enabled_accessibility_services") list = a[4]
            if (a[1] == "delete") list = null
        }, { off }, { off = it }, { armed }, { armed = true }, { lines += it }, grace = 20, shizukuWait = 20)
    }

    @Test fun healsWhenUnlisted() = runBlocking {
        val r = Rig(OTHER); r.heal.run()
        assertEquals("$OTHER:$US", r.list); assertEquals(listOf("healed"), r.lines)
        assertTrue(r.cmds.contains(listOf("settings", "put", "secure", "accessibility_enabled", "1")))
    }
    @Test fun ownerOffIsRespectedAndNoShizukuDoesNothing() = runBlocking {
        val a = Rig(null, off = true); a.heal.run(); assertEquals(null, a.list); assertEquals(listOf("skipped-owner-off"), a.lines)
        val b = Rig(null, shizuku = false); b.heal.run(); assertEquals(null, b.list); assertTrue(b.cmds.isEmpty()); assertEquals(listOf("skipped-no-shizuku"), b.lines)
    }
    @Test fun neverArmedMeansNoHeal() = runBlocking {
        val r = Rig(OTHER, armed = false); r.heal.run(); assertEquals(OTHER, r.list); assertTrue(r.cmds.isEmpty()); assertEquals(listOf("skipped-not-armed"), r.lines)
        r.heal.serviceConnected(); assertTrue(r.armed)
    }
    @Test fun reboundWhenListedButNeverConnects() = runBlocking {
        val r = Rig("$OTHER:$US"); r.heal.run()
        assertEquals("$OTHER:$US", r.list); assertEquals(listOf("rebound"), r.lines)
        assertTrue(r.cmds.any { it[1] == "put" && it[4] == OTHER }) // it was off for a moment, others kept
    }
    @Test fun aServiceSwitchedOnWhileTheShellBindsIsKept() = runBlocking {
        val r = Rig(OTHER, whileBinding = { it.list = "$OTHER:com.talk/.Back" }); r.heal.run()
        assertEquals("$OTHER:com.talk/.Back:$US", r.list)
        val b = Rig("$OTHER:$US", whileBinding = { it.list = "$OTHER:$US:com.talk/.Back" }); b.heal.run()
        assertEquals("$OTHER:$US:com.talk/.Back".split(':').sorted(), b.list!!.split(':').sorted()); assertTrue(b.list!!.contains("com.talk/.Back"))
    }
    @Test fun ownerSwitchingOffWhileNeverBoundIsSeenByTheObserver() = runBlocking {
        // listed at start, never connected (no unbind callback ever comes); the owner switches it off in Settings
        val r = Rig("$OTHER:$US", shizuku = false); val h = r.heal
        h.run() // start: listed, never connects, no Shizuku yet
        r.list = OTHER; h.listChanged()
        assertTrue(r.off)
        r.shizuku = true; r.heal.run(); assertEquals(OTHER, r.list) // a later start does not heal against it
    }
    @Test fun connectedMeansNothingAndAThrowingShellNeverEscapes() = runBlocking {
        val a = Rig(US, connected = true); a.heal.run(); assertTrue(a.cmds.isEmpty() && a.lines.isEmpty())
        val h = A11yHeal(US, { null }, { false }, { true }, {}, { error("boom") }, { false }, {}, { true }, {}, { }, 10, 10); h.run()
    }
    @Test fun ourOwnRemovalIsNotTheOwnersOffAndConnectClearsIt() = runBlocking {
        val r = Rig("$OTHER:$US"); r.heal.run() // rebinds: removes and re-adds
        assertFalse(r.off)
        r.heal.listChanged(); assertFalse(r.off) // still listed
        r.list = OTHER; r.heal.listChanged(); assertTrue(r.off)
        r.heal.serviceConnected(); assertFalse(r.off)
    }
}

/** The real start path: MisuraApp.onCreate -> A11yHeal.start, with real Settings.Secure and preferences and a recording shell standing for Shizuku. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = com.misura.phone.MisuraApp::class)
class A11yHealStartupTest {
    @Test fun appStartHealsAServiceAndroidDropped() {
        val app = ApplicationProvider.getApplicationContext<com.misura.phone.MisuraApp>()
        val cr = app.contentResolver
        Settings.Secure.putString(cr, "enabled_accessibility_services", OTHER) // what a force-stop leaves: other apps only
        app.getSharedPreferences("a11y_heal", Context.MODE_PRIVATE).edit().putBoolean("armed", true).commit()
        A11yHeal.shizukuSeam = { true }; A11yHeal.bindSeam = {}
        A11yHeal.shellSeam = { a -> if (a[1] == "put" && a[3] == "enabled_accessibility_services") Settings.Secure.putString(cr, a[3], a[4]) }
        try {
            app.onCreate() // a new process start
            val deadline = System.currentTimeMillis() + 10_000
            while (Settings.Secure.getString(cr, "enabled_accessibility_services") == OTHER && System.currentTimeMillis() < deadline) Thread.sleep(50)
            val now = Settings.Secure.getString(cr, "enabled_accessibility_services")
            assertTrue(now, now.startsWith("$OTHER:"))
            assertTrue(Settings.Secure.getString(cr, "enabled_accessibility_services").endsWith("MisuraAccessibility"))
        } finally { A11yHeal.shizukuSeam = null; A11yHeal.shellSeam = null; A11yHeal.bindSeam = null }
    }
}

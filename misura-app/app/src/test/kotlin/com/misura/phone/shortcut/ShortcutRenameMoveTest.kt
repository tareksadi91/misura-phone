package com.misura.phone.shortcut

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.misura.core.shortcut.Shortcut
import com.misura.core.shortcut.Target
import com.misura.phone.store.StorageUnavailableException
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Renaming and reordering kept shortcuts: the stored list is the order Home shows, and a rename touches nothing but the title. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShortcutRenameMoveTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = ctx.getSharedPreferences("shortcuts", Context.MODE_PRIVATE)
    private lateinit var store: ShortcutStore
    private lateinit var keeper: ShortcutKeeper

    @Before fun seed() {
        prefs.edit().clear().commit()
        store = ShortcutStore(ctx); keeper = ShortcutKeeper(store, pins = null)
        listOf("a", "b", "c", "d").forEach { store.keep(Shortcut(it, "Title $it", "prompt $it", "com.app.$it", createdAt = 1L), null) }
    }
    private fun ids() = store.all().map { it.id }

    @Test fun renameChangesOnlyTheTitle() {
        val before = store.all()
        assertTrue(store.rename("b", "Better"))
        val after = store.all()
        assertEquals(before.map { it.id }, after.map { it.id })
        assertEquals("Better", after[1].title)
        assertEquals(before[1].copy(title = "Better"), after[1])
        assertEquals(before.filterNot { it.id == "b" }, after.filterNot { it.id == "b" })
    }

    @Test fun renameKeepsTheDirectTarget() {
        prefs.edit().clear().commit()
        val t = Target.AppShortcut("com.example", "x")
        store.keep(Shortcut("t", "Old", null, null, t, createdAt = 1L), null)
        assertTrue(keeper.rename("t", "New"))
        assertEquals(Shortcut("t", "New", null, null, t, createdAt = 1L), store.all().single())
    }

    @Test fun moveToEitherEnd() {
        assertTrue(store.move("d", 0)); assertEquals(listOf("d", "a", "b", "c"), ids())
        assertTrue(store.move("d", 3)); assertEquals(listOf("a", "b", "c", "d"), ids())
        assertTrue(store.move("b", 2)); assertEquals(listOf("a", "c", "b", "d"), ids())
        assertTrue(store.move("b", 1)); assertEquals(listOf("a", "b", "c", "d"), ids())
    }

    @Test fun moveOutOfRangeLandsAtTheEnd() {
        assertTrue(store.move("a", 99)); assertEquals(listOf("b", "c", "d", "a"), ids())
        assertTrue(store.move("a", -5)); assertEquals(listOf("a", "b", "c", "d"), ids())
    }

    @Test fun unknownIdWritesNothing() {
        val text = prefs.getString("all", null)
        assertFalse(store.rename("zzz", "x")); assertFalse(store.move("zzz", 0))
        assertFalse(keeper.rename("zzz", "x")); assertFalse(keeper.move("zzz", 0))
        assertEquals(text, prefs.getString("all", null))
    }

    @Test fun unreadableListThrowsAndStaysUntouched() {
        prefs.edit().putString("all", "{not json").commit()
        assertThrows(StorageUnavailableException::class.java) { store.rename("a", "x") }
        assertThrows(StorageUnavailableException::class.java) { store.move("a", 1) }
        assertThrows(StorageUnavailableException::class.java) { keeper.rename("a", "x") }
        assertThrows(StorageUnavailableException::class.java) { keeper.move("a", 1) }
        assertEquals("{not json", prefs.getString("all", null))
    }

    @Test fun keeperReachesTheStore() {
        assertTrue(keeper.rename("c", "Cee")); assertTrue(keeper.move("c", 0))
        assertEquals(listOf("c", "a", "b", "d"), ids()); assertEquals("Cee", store.all()[0].title)
    }
}

package com.misura.phone.hidden

import android.content.Context
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Turns Misura's accessibility service back on by itself (14 Dec). Android drops it from the enabled list whenever the app is force-stopped,
 * and after an update it can be listed yet never connect. With Shizuku the app writes the setting itself, unless the owner switched it off
 * on purpose: a disconnect seen in a live process with the setting no longer listing us. A force-stop kills the process, so it never looks like that.
 */
class A11yHeal(
    private val component: String,
    private val read: () -> String?,
    private val connected: () -> Boolean,
    private val shizuku: () -> Boolean,
    private val shell: suspend (Array<String>) -> Unit,
    private val ownerOff: () -> Boolean,
    private val setOwnerOff: (Boolean) -> Unit,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    private val grace: Long = 4_000,
    private val shizukuWait: Long = 6_000,
    private val unbindWait: Long = 1_500,
) {
    enum class Action { NONE, HEAL, REBIND, SKIPPED_OWNER_OFF, SKIPPED_NO_SHIZUKU }

    /** Set while this class edits the list itself, so its own toggle is never read as the owner switching off. */
    @Volatile private var editing = false

    /** Once per process start; never throws. */
    suspend fun run() {
        try {
            if (connected()) return
            // Listed but not yet connected: give the system its few seconds to bind before touching anything.
            if (isListed(read(), component)) withTimeoutOrNull(grace) { while (!connected()) delay(250) }
            val listed = isListed(read(), component)
            // The binder reaches a fresh process a moment after it starts.
            if (!shizuku()) withTimeoutOrNull(shizukuWait) { while (!shizuku()) delay(250) }
            when (decide(listed, connected(), ownerOff(), shizuku())) {
                Action.NONE -> Unit
                Action.HEAL -> { edit(add(read(), component)); log("healed") }
                Action.REBIND -> {
                    editing = true
                    try { edit(remove(read(), component)); delay(500); edit(add(read(), component)) } finally { editing = false }
                    log("rebound")
                }
                Action.SKIPPED_OWNER_OFF -> log("skipped-owner-off")
                Action.SKIPPED_NO_SHIZUKU -> log("skipped-no-shizuku")
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Throwable) { runCatching { log("failed ${e.javaClass.simpleName}") } }
    }

    private suspend fun edit(list: String) {
        if (list.isEmpty()) shell(arrayOf("settings", "delete", "secure", ENABLED))
        else shell(arrayOf("settings", "put", "secure", ENABLED, list))
        shell(arrayOf("settings", "put", "secure", MASTER, "1"))
    }

    /** The service connected: whoever switched it on, the owner's off is over. */
    fun serviceConnected() { if (ownerOff()) setOwnerOff(false) }

    /** The service unbound or was destroyed inside a live process. If the setting no longer lists us, someone switched it off on purpose. */
    suspend fun serviceGone() {
        // The setting and the unbind land a moment apart.
        delay(unbindWait)
        if (editing || connected()) return
        if (!isListed(read(), component)) setOwnerOff(true)
    }

    companion object {
        const val TAG = "MisuraA11y"
        private const val ENABLED = "enabled_accessibility_services"
        private const val MASTER = "accessibility_enabled"
        @Volatile var current: A11yHeal? = null

        /** What to do. Pure. */
        fun decide(listed: Boolean, connected: Boolean, ownerOff: Boolean, shizuku: Boolean): Action = when {
            connected -> Action.NONE
            listed -> if (shizuku) Action.REBIND else Action.SKIPPED_NO_SHIZUKU
            ownerOff -> Action.SKIPPED_OWNER_OFF
            shizuku -> Action.HEAL
            else -> Action.SKIPPED_NO_SHIZUKU
        }

        /** "pkg/.Cls" and "pkg/pkg.Cls" name the same component. */
        private fun full(entry: String): String {
            val pkg = entry.substringBefore('/'); val cls = entry.substringAfter('/', "")
            return if (cls.startsWith(".")) pkg + "/" + pkg + cls else entry
        }
        private fun entries(list: String?) = list.orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() }

        fun isListed(list: String?, component: String) = entries(list).any { full(it) == full(component) }
        /** [list] with [component] added once; every other entry kept in order. */
        fun add(list: String?, component: String): String = (entries(list).filter { full(it) != full(component) } + component).joinToString(":")
        fun remove(list: String?, component: String): String = entries(list).filter { full(it) != full(component) }.joinToString(":")

        /** Tests only: stand in for Shizuku and its shell. */
        @Volatile internal var shizukuSeam: (() -> Boolean)? = null
        @Volatile internal var shellSeam: (suspend (Array<String>) -> Unit)? = null

        /** Starts the one run for this process ([com.misura.phone.MisuraApp.onCreate]). The shell runs a command as the shell user. */
        fun start(ctx: Context, scope: CoroutineScope, shizuku: () -> Boolean = shizukuSeam ?: ShizukuBridge::ready,
                  shell: suspend (Array<String>) -> Unit = shellSeam ?: { argv -> ShizukuBridge.bind(ctx.applicationContext).exec(argv); Unit }): A11yHeal {
            val app = ctx.applicationContext
            val prefs = app.getSharedPreferences("a11y_heal", Context.MODE_PRIVATE)
            val heal = A11yHeal(
                component = app.packageName + "/" + MisuraAccessibility::class.java.name,
                read = { Settings.Secure.getString(app.contentResolver, ENABLED) },
                connected = { MisuraAccessibility.instance != null },
                shizuku = shizuku, shell = shell,
                ownerOff = { prefs.getBoolean("ownerOff", false) },
                setOwnerOff = { prefs.edit().putBoolean("ownerOff", it).apply() },
            )
            current = heal
            scope.launch { heal.run() }
            return heal
        }
    }
}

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
 * on purpose: a content observer on the setting sees our entry vanish in a live process. A force-stop kills the process, so it never looks like that.
 * Healing is armed only after the service has connected once, so an install that starts with App control off is left alone.
 */
class A11yHeal(
    private val component: String,
    private val read: () -> String?,
    private val connected: () -> Boolean,
    private val shizuku: () -> Boolean,
    private val bind: suspend () -> Unit,
    private val shell: suspend (Array<String>) -> Unit,
    private val ownerOff: () -> Boolean,
    private val setOwnerOff: (Boolean) -> Unit,
    private val armed: () -> Boolean,
    private val setArmed: () -> Unit,
    private val log: (String) -> Unit = { Log.i(TAG, it) },
    private val grace: Long = 4_000,
    private val shizukuWait: Long = 6_000,
) {
    enum class Action { NONE, HEAL, REBIND, SKIPPED_OWNER_OFF, SKIPPED_NO_SHIZUKU, SKIPPED_NOT_ARMED }

    /** Set while this class edits the list itself, so its own toggle is never read as the owner switching off. */
    @Volatile private var editing = false
    @Volatile private var lastListed = false

    /** Once per process start; never throws. */
    suspend fun run() {
        try {
            lastListed = isListed(read(), component)
            if (connected()) return
            // Listed but not yet connected: give the system its few seconds to bind before touching anything.
            if (lastListed) withTimeoutOrNull(grace) { while (!connected()) delay(250) }
            // The binder reaches a fresh process a moment after it starts.
            if (!shizuku()) withTimeoutOrNull(shizukuWait) { while (!shizuku()) delay(250) }
            if (!shizuku()) { decideAndLog(); return }
            // Take the shell first, then decide on a fresh read: whatever was switched on or off meanwhile is seen.
            if (decide(isListed(read(), component), connected(), ownerOff(), true, armed()).let { it == Action.HEAL || it == Action.REBIND }) bind()
            val action = decide(isListed(read(), component), connected(), ownerOff(), shizuku(), armed())
            when (action) {
                Action.HEAL -> { editing = true; try { write(add(read(), component)) } finally { editing = false }; log("healed") }
                Action.REBIND -> {
                    editing = true
                    try { write(remove(read(), component)); delay(500); write(add(read(), component)) } finally { editing = false }
                    log("rebound")
                }
                else -> logSkip(action)
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Throwable) { runCatching { log("failed ${e.javaClass.simpleName}") } }
    }

    private fun decideAndLog() = logSkip(decide(isListed(read(), component), connected(), ownerOff(), shizuku(), armed()))
    private fun logSkip(a: Action) { when (a) {
        Action.SKIPPED_OWNER_OFF -> log("skipped-owner-off"); Action.SKIPPED_NO_SHIZUKU -> log("skipped-no-shizuku")
        Action.SKIPPED_NOT_ARMED -> log("skipped-not-armed"); else -> Unit } }

    /** [list] is computed from a read made just now; it is written at once. */
    private suspend fun write(list: String) {
        if (list.isEmpty()) shell(arrayOf("settings", "delete", "secure", ENABLED))
        else shell(arrayOf("settings", "put", "secure", ENABLED, list))
        shell(arrayOf("settings", "put", "secure", MASTER, "1"))
    }

    /** The service connected: from now on healing may act, and the owner's off (if any) is over. */
    fun serviceConnected() { setArmed(); if (ownerOff()) setOwnerOff(false) }

    /** The enabled list changed (observer, process lifetime). Our entry going from listed to gone, not by our own edit, is the owner's off. */
    fun listChanged() {
        val now = isListed(read(), component)
        val was = lastListed
        lastListed = now
        if (was && !now && !editing) setOwnerOff(true)
    }

    companion object {
        const val TAG = "MisuraA11y"
        private const val ENABLED = "enabled_accessibility_services"
        private const val MASTER = "accessibility_enabled"
        @Volatile var current: A11yHeal? = null

        /** What to do. Pure. */
        fun decide(listed: Boolean, connected: Boolean, ownerOff: Boolean, shizuku: Boolean, armed: Boolean = true): Action = when {
            connected -> Action.NONE
            // Listed = the owner wants it on: a rebind needs no arming (the first launch after an update is exactly that case, Codex re-check).
            listed -> if (shizuku) Action.REBIND else Action.SKIPPED_NO_SHIZUKU
            !armed -> Action.SKIPPED_NOT_ARMED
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
        @Volatile internal var bindSeam: (suspend () -> Unit)? = null

        /** Starts the one run for this process ([com.misura.phone.MisuraApp.onCreate]). The shell runs a command as the shell user. */
        fun start(ctx: Context, scope: CoroutineScope, shizuku: () -> Boolean = shizukuSeam ?: ShizukuBridge::ready,
                  bind: suspend () -> Unit = bindSeam ?: { ShizukuBridge.bind(ctx.applicationContext); Unit },
                  shell: suspend (Array<String>) -> Unit = shellSeam ?: { argv -> ShizukuBridge.bind(ctx.applicationContext).exec(argv); Unit }): A11yHeal {
            val app = ctx.applicationContext
            val prefs = app.getSharedPreferences("a11y_heal", Context.MODE_PRIVATE)
            val heal = A11yHeal(
                component = app.packageName + "/" + MisuraAccessibility::class.java.name,
                read = { Settings.Secure.getString(app.contentResolver, ENABLED) },
                connected = { MisuraAccessibility.instance != null },
                shizuku = shizuku, bind = bind, shell = shell,
                ownerOff = { prefs.getBoolean("ownerOff", false) },
                setOwnerOff = { prefs.edit().putBoolean("ownerOff", it).apply() },
                armed = { prefs.getBoolean("armed", false) },
                setArmed = { if (!prefs.getBoolean("armed", false)) prefs.edit().putBoolean("armed", true).apply() },
            )
            current = heal
            // Process lifetime: sees the owner (or system UI) switch us off while we run, bound or not.
            runCatching { app.contentResolver.registerContentObserver(Settings.Secure.getUriFor(ENABLED), false,
                object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) { override fun onChange(selfChange: Boolean) = heal.listChanged() }) }
            scope.launch { heal.run() }
            return heal
        }
    }
}

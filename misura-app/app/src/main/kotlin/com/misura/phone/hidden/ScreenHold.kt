package com.misura.phone.hidden

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import kotlin.concurrent.thread

/**
 * A hidden display sleeps with the phone's own screen (power button included), so an app on it stops behind a dark screen. While a hand
 * works, the screen stays lit, dim and still locked; a press of the power button mid-run is undone at once, so a request asked before
 * locking the phone carries on in the pocket (owner, 13 Dec). Parked, waiting for a yes, or done: the light goes. Never unlocks anything.
 */
internal object ScreenHold {
    /** Set by tests to switch the hold off. */
    @Volatile var wanted: () -> Boolean = { true }
    /** A hand run's budget and grace; a screen parked longer must not keep the phone lit. One ceiling per hold: a re-wake never extends it. */
    private const val MAX_MS = 180_000L
    private var lock: PowerManager.WakeLock? = null
    private var until = 0L
    private var wake: (() -> Unit)? = null
    private var watcher: BroadcastReceiver? = null
    /** The hidden screens doing work now; the hold lasts while any is (a draft waiting for Send is not working). */
    private val working = mutableSetOf<String>()

    /** [wake] presses the wake key through the shell: an app may not turn the screen on by itself. */
    @Suppress("DEPRECATION") // the only lock that keeps a screen on without a window of ours in front
    @Synchronized fun opened(ctx: Context, sessionId: String, wake: () -> Unit) {
        if (!wanted()) return
        working += sessionId
        val app = ctx.applicationContext
        val power = app.getSystemService(PowerManager::class.java)
        if (!power.isInteractive) wake()
        this.wake = wake
        if (lock?.isHeld != true) until = System.currentTimeMillis() + MAX_MS
        val l = lock ?: power.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "misura:hand").apply { setReferenceCounted(false) }.also { lock = it }
        l.acquire(until - System.currentTimeMillis())
        if (watcher == null) watcher = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = rewake()
        }.also { app.registerReceiver(it, IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED); appCtx = app }
    }

    private var appCtx: Context? = null

    /** The power button let the screen go while work goes on: light it again for what is left of the ceiling (off the main thread: shell IPC). */
    @Synchronized private fun rewake() {
        val left = until - System.currentTimeMillis()
        val w = wake
        if (lock?.isHeld != true || left <= 0 || w == null) return
        thread(name = "misura-rewake") { runCatching(w) }
        lock?.acquire(left)
    }

    internal val held @Synchronized get() = lock?.isHeld == true

    /** Work goes on but the screen stayed dark (the wake key did nothing): the run says so instead of waiting on a stopped app. */
    internal val dark @Synchronized get() = held && appCtx?.getSystemService(PowerManager::class.java)?.isInteractive == false

    /** That screen's work stopped (parked, waiting for a yes, closed): the light goes once no other screen is working. */
    @Synchronized fun done(sessionId: String) { if (working.remove(sessionId) && working.isEmpty()) closed() }

    @Synchronized fun closed() {
        working.clear()
        lock?.let { if (it.isHeld) it.release() }
        wake = null
        watcher?.let { w -> runCatching { appCtx?.unregisterReceiver(w) } }
        watcher = null
    }
}

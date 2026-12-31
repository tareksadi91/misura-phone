package com.misura.phone.voice.live

import android.content.Context
import android.service.notification.NotificationListenerService
import android.util.Log
import com.misura.core.inbox.Msg
import com.misura.core.inbox.Teaser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Says who a new message is from and what about ([write]: one model call that may also judge it not worth it) on the owner's headphones, music ducked, and holds it [WINDOW_MS] after the line ends: a click on the
 * headset's key in that time reads the message out the same way ([readPending]). No click, nothing more (owner, 30 Dec). The message is
 * read by speech synthesis alone, never put to a model that can act (Codex P1: someone else's words must not steer tools or approve a
 * held draft); replying is the next click, an ordinary conversation.
 * Conversation and navigation come first: nothing is announced while either is on, and a turn cuts a line that plays (NavVoice).
 * Words never reach the log.
 */
class Announcer(
    private val on: () -> Boolean,
    /** A conversation or a guided route is on. */
    private val busy: () -> Boolean,
    /** Android made this notification buzz or ring, by its key. */
    private val mayInterrupt: (String) -> Boolean,
    private val appName: (String) -> String,
    /** The line for a message, or skip (core [com.misura.core.inbox.teaser]). */
    private val write: suspend (Msg, String) -> Teaser,
    private val scope: CoroutineScope,
    /** Says the line on headphones only, then tells whether it was heard to its end. */
    private val say: (String, (Boolean) -> Unit) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {
    private class Pending(val m: Msg, val until: Long)
    private var pending: Pending? = null
    private var lastAny = Long.MIN_VALUE / 2

    @Synchronized fun heard(key: String, m: Msg) {
        val why = when {
            !on() -> return
            busy() -> "busy"
            !mayInterrupt(key) -> "silent"
            clock() - lastAny < QUIET_MS -> "too soon"
            else -> null
        }
        if (why != null) { log("announce skipped: $why"); return }
        lastAny = clock() // taken now: a second message while the line is written waits its turn
        val app = appName(m.app)
        scope.launch {
            val t = write(m, app)
            if (t !is Teaser.Say) { log("announce skipped: not worth it"); return@launch }
            if (busy()) { log("announce skipped: busy"); return@launch } // a conversation or a route began while it was written
            log("announce ${t.line.length} chars")
            say(t.line.let { if (it.last() in ".!?…") it else "$it." } + " $ASK") { said -> synchronized(this@Announcer) { if (said) pending = Pending(m, clock() + WINDOW_MS) }; log("announce said=$said") }
        }
    }

    /** A click: reads the message announced last if its window is still open (taken once) and says so; false = an ordinary click. */
    fun readPending(): Boolean {
        val p = synchronized(this) { pending?.takeIf { clock() <= it.until }.also { pending = null } } ?: return false
        log("announce read ${p.m.text.length} chars")
        say(readback(p.m)) { said -> log("announce read said=$said") }
        return true
    }

    companion object {
        const val WINDOW_MS = 6_000L
        const val QUIET_MS = 20_000L
        /** Longer is cut with a pointer to the phone: speech synthesis has 8 s, and a long read in the ears is not what a glance is. */
        private const val MAX_TEXT = 400
        @Volatile var instance: Announcer? = null

        const val ASK = "Press to hear it."

        fun readback(m: Msg) = "${m.sender} wrote: " + (if (m.text.length <= MAX_TEXT) m.text else m.text.take(MAX_TEXT).substringBeforeLast(' ') + "… The rest is on your phone.")

        /** Wires the announcer to the app (debug builds; installed with the navigation guide). */
        fun install(app: Context) {
            val a = Announcer(
                on = { Announce.on(app) },
                busy = { VoiceWork.running || com.misura.phone.nav.PocketGuide.instance?.navigating == true },
                mayInterrupt = { key -> mayInterrupt(key) },
                appName = { pkg -> runCatching { app.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } }.getOrDefault("a chat app") },
                write = { m, name -> com.misura.core.inbox.teaser(com.misura.phone.MisuraGraph.sideBrain, m, name) { Log.i("MisuraVoice", it) } },
                scope = com.misura.phone.MisuraGraph.scope,
                say = { line, done ->
                    // Foreground while it speaks: Android gives audio only to apps on screen or with a foreground service.
                    // ponytail: counted with routine runs; its own count if a third user turns up.
                    com.misura.phone.work.WorkingService.routineStarted(app)
                    val pocket = com.misura.phone.nav.PocketGuide.instance
                    if (pocket == null) { com.misura.phone.work.WorkingService.routineDone(app); done(false) }
                    else pocket.sayOnHeadphones(line) { said -> com.misura.phone.work.WorkingService.routineDone(app); done(said) }
                },
                log = { Log.i("MisuraVoice", it) },
            )
            instance = a
            Announce.hook = { sbn, m -> a.heard(sbn.key, m) }
        }

        /**
         * Android made it buzz or ring (Codex re-check: a muted chat posts silently on a channel that may make sound, so importance and Do Not
         * Disturb alone let it through). What the owner feels in the pocket is what gets announced; a phone on full silent announces nothing.
         */
        private fun mayInterrupt(key: String): Boolean {
            val r = NotificationListenerService.Ranking()
            val l = com.misura.phone.notify.MisuraListener.instance ?: return false
            if (runCatching { l.currentRanking?.getRanking(key, r) }.getOrNull() != true) return false
            // Ever, not at this post: a chat app updates its notification in place and buzzes only once (Telegram's second message, 31 Dec).
            return r.lastAudiblyAlertedMillis > 0
        }
    }
}

package com.misura.phone.shortcut

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.misura.phone.HomeActivity
import com.misura.phone.MisuraGraph
import kotlinx.coroutines.launch

/**
 * A double press on the side key runs one kept Home shortcut, as a tap on its Home line does: its target, else its saved words as a
 * new task. On a locked phone the owner unlocks first ([UnlockThenRun]): apps can't use the mic or show behind the lock (12 Dec,
 * Granola's "Start notes" only paused there), and nothing runs before the owner is in.
 */
object SideKeyShortcut {
    fun run(ctx: Context, id: String) {
        val app = ctx.applicationContext
        if (app.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
            app.startActivity(Intent(app, UnlockThenRun::class.java).putExtra(ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else start(app, id)
    }

    internal fun start(app: Context, id: String) {
        val g = MisuraGraph.also { it.init(app) }
        g.scope.launch {
            // A shortcut removed since it was picked: nothing runs (settings then shows Off).
            val sc = g.shortcuts.all().firstOrNull { it.id == id } ?: return@launch
            val opened = sc.target?.let { t -> runCatching { g.openTarget(app, t) }.getOrDefault(false) } ?: false
            // The target won't open: its saved words start a task, shown on Home. With none, nothing more: the first press already brought Misura up.
            if (!opened) sc.prompt?.let { words ->
                val session = g.agent.start(words, com.misura.core.agent.TurnOrigin.SHORTCUT)
                app.startActivity(Intent(app, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("session", session))
            }
            try { g.shortcuts.used(sc.id, System.currentTimeMillis()) } catch (_: com.misura.phone.store.StorageUnavailableException) {} // it ran
        }
    }

    internal const val ID = "shortcut"
}

/** Over the lock screen, invisible: asks Android to unlock (fingerprint, face or PIN), then runs the shortcut. Cancelled = nothing runs. */
class UnlockThenRun : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true); setTurnScreenOn(true)
        val id = intent.getStringExtra(SideKeyShortcut.ID) ?: return finish()
        getSystemService(KeyguardManager::class.java).requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() { SideKeyShortcut.start(applicationContext, id); finish() }
            override fun onDismissCancelled() { finish() }
            override fun onDismissError() { finish() }
        })
    }
}

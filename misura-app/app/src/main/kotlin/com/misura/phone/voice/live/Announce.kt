package com.misura.phone.voice.live

import android.content.Context
import android.service.notification.StatusBarNotification
import com.misura.core.inbox.Msg
import com.misura.core.inbox.Route

/**
 * Announcing new messages on headphones (owner, 30 Dec): the switch, and the hook a debug build's announcer sets. Release has no announcer,
 * so the switch does nothing there and Settings does not show it.
 */
object Announce {
    private const val PREFS = "announce"
    private const val ON = "on"
    fun on(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ON, false)
    fun set(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ON, on).apply()

    /** Set by a debug build's announcer; gets each message [worthHearing] lets through. */
    @Volatile var hook: ((StatusBarNotification, Msg) -> Unit)? = null

    /**
     * A message seen for the first time, from someone else, in a one-to-one chat, that no running task was waiting for (that one goes to its
     * task). Codes and system apps (PassThrough) are left out.
     * ponytail: no judgment yet (step 3 adds one small model call: worth interrupting now, and the topic).
     */
    fun worthHearing(r: Route, m: Msg) = (r == Route.NeedsYou || r == Route.Drop) && !m.senderIsSelf && !m.isGroup
}

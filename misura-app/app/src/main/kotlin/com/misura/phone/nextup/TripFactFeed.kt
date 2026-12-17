package com.misura.phone.nextup

import android.app.Notification
import android.service.notification.StatusBarNotification
import com.misura.core.nextup.TripFactReader
import com.misura.phone.notify.Captured
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Hands each captured notification (already past the listener's access checks) to the trip-facts reader, off the main thread.
 * Chats are people's words, never a trip app's facts: skipped. Group summaries repeat their children: skipped.
 */
class TripFactFeed(private val reader: TripFactReader, private val scope: CoroutineScope) {
    fun posted(sbn: StatusBarNotification, c: Captured) {
        if (c.messagingStyle) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val x = n.extras
        val title = x.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val body = (x.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: x.getCharSequence(Notification.EXTRA_TEXT))?.toString()
        val text = listOfNotNull(title, body).joinToString("\n")
        if (text.isBlank()) return
        val key = sbn.key; val pkg = sbn.packageName; val at = sbn.postTime
        scope.launch { reader.posted(key, pkg, at, text) }
    }
}

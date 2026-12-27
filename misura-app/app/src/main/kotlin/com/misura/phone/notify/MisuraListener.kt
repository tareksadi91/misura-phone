package com.misura.phone.notify

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.misura.phone.access.AppAccess

/** Reads notifications unless their exact package is blocked here or protected from the agent ([AppAccess]). */
class MisuraListener : NotificationListenerService() {
    /** Keys of notifications seen posted since the listener started, so the diagnostics log tells a new one from an update in place. */
    private val seen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val access by lazy { NotificationAccess(this) }
    override fun onListenerConnected() {
        AppAccess.init(this)
        instance = this
        runCatching { ProbeLog.clean(this) }
        // While the system holds this binding, a foreground service start is allowed; after boot it is the reliable moment.
        if (com.misura.phone.sleep.SleepMode.get(this) != com.misura.phone.sleep.Variant.OFF) com.misura.phone.work.WorkingService.ensure(this)
        // What is already in the shade when the listener (re)connects, after an update or a restart mid-trip, goes through the same checks
        // to [onShown] (trip facts), never to the inbox router: those were routed when they were posted.
        // Already in the shade = seen: their next post is an update in place (diagnostics log).
        runCatching { activeNotifications.forEach { seen.add(it.key) } }
        onShown?.let { shown -> runCatching { activeNotifications.toList() }.getOrDefault(emptyList()).forEach { sbn -> capture(sbn)?.let { shown(sbn, it) } } }
        // Media sessions are read through this same access (habit widgets, 18 Dec): their initial state is read now.
        onConnection?.invoke(true)
    }
    override fun onListenerDisconnected() { if (instance === this) { instance = null; onConnection?.invoke(false) } }
    override fun onDestroy() { if (instance === this) { instance = null; onConnection?.invoke(false) }; super.onDestroy() }

    override fun onNotificationPosted(sbn: StatusBarNotification) = posted(sbn, null)
    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) = posted(sbn, rankingMap)
    private fun posted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        val c = capture(sbn) ?: return
        runCatching {
            val importance = Ranking().takeIf { rankingMap?.getRanking(sbn.key, it) == true }?.importance // the ranking sent with this post, not a later one
            ProbeLog.append(this, sbn.packageName, c, ProbeLog.marks(sbn, importance, update = !seen.add(sbn.key)))
        }
        onCaptured?.invoke(sbn, c)
        onShown?.invoke(sbn, c)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        if (sbn.packageName == packageName || !access.allows(sbn.packageName) || !AppAccess.allows(sbn.packageName)) return
        seen.remove(sbn.key)
        runCatching { ProbeLog.removed(this, sbn.packageName, Integer.toHexString(sbn.key.hashCode()), reason) }
    }

    /** The notification as read, or null when its package is Misura, blocked here or protected from the agent. */
    private fun capture(sbn: StatusBarNotification): Captured? {
        if (sbn.packageName == packageName || !access.allows(sbn.packageName) || !AppAccess.allows(sbn.packageName)) return null
        return runCatching { extract(sbn) }.getOrNull()
    }

    fun chatsAll(): List<Chat> = liveChats().flatMap { (pkg, captures) ->
        chatsIn(captures, nameKeyPrefix = if (pkg == "com.misura.testapp") null else "$pkg:")
    }
    fun chatPackages(): List<String> = liveChats().keys.toList()
    private fun liveChats(): Map<String, List<Captured>> = runCatching { activeNotifications.toList() }.getOrDefault(emptyList())
        .filter { it.packageName != packageName && access.allows(it.packageName) && AppAccess.allows(it.packageName) }
        .mapNotNull { sbn -> runCatching { extract(sbn) }.getOrNull()?.takeIf { it.isChatNotification() }?.let { sbn.packageName to it } }
        .groupBy({ it.first }, { it.second })

    // shortcut: only testapp may use title-keyed chats; support other apps when their ids can be matched safely.
    fun chats(pkg: String): List<Chat> = chatsIn(liveFrom(pkg).mapNotNull { runCatching { extract(it) }.getOrNull() }, nameKeyPrefix = if (pkg == "com.misura.testapp") null else "$pkg:")
    fun liveFrom(pkg: String): List<StatusBarNotification> =
        if (pkg == packageName || !access.allows(pkg) || !AppAccess.allows(pkg)) emptyList()
        else runCatching { activeNotifications.filter { it.packageName == pkg } }.getOrDefault(emptyList())

    companion object {
        @Volatile var instance: MisuraListener? = null
        /** Set by the app graph (Task 7/10) to feed the router. */
        @Volatile var onCaptured: ((StatusBarNotification, Captured) -> Unit)? = null
        /** Every notification that is in the shade: each new post, and on connect the ones already there (trip facts). */
        @Volatile var onShown: ((StatusBarNotification, Captured) -> Unit)? = null
        /** The listener's binding came (true) or went (false): media sessions can be read only while it holds. */
        @Volatile var onConnection: ((Boolean) -> Unit)? = null
    }
}

package com.misura.phone.widget

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import com.misura.core.widget.APP_EVENTS
import com.misura.core.widget.AppEvent
import com.misura.core.widget.seenIn
import com.misura.phone.hidden.ScreenReader
import com.misura.phone.hidden.UiNode
import com.misura.phone.store.StorageCipher
import com.misura.phone.store.privateString
import com.misura.phone.store.putSecret
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.ZoneId

/** When each reviewed app event ([APP_EVENTS]) last happened, sealed on disk: only the latest time per event, no history. */
class SeenEvents(ctx: Context, private val cipher: StorageCipher = StorageCipher.shared) {
    private val prefs = ctx.applicationContext.getSharedPreferences("app-events", Context.MODE_PRIVATE)
    private val codec = MapSerializer(String.serializer(), Long.serializer())
    private val tick = MutableStateFlow(0)
    /** Ticks when a new occurrence was kept (Home recomputes what shows). */
    val changes: StateFlow<Int> = tick

    private fun all(): Map<String, Long> = prefs.privateString(KEY, cipher)?.let { runCatching { Json.decodeFromString(codec, it) }.getOrNull() }.orEmpty()
    private fun AppEvent.key() = "$pkg/$id"

    fun last(e: AppEvent): Long? = synchronized(prefs) { all()[e.key()] }

    /** Keeps [at] when it is later than the kept time; true when that was a new occurrence and it was saved. */
    fun seen(e: AppEvent, at: Long): Boolean = synchronized(prefs) {
        val m = all()
        if ((m[e.key()] ?: Long.MIN_VALUE) >= at) return false
        prefs.putSecret(KEY, Json.encodeToString(codec, m + (e.key() to at)), cipher).also { if (it) tick.value++ }
    }

    private companion object { const val KEY = "seen" }
}

/**
 * Reads a reviewed app's own screen on the main display for its events, only while that app is in front (owner, 23 Dec: the gym check-in).
 * The service normally hears only window changes; while a watched app is in front it also hears that app's content changes (Compose apps
 * change screens inside one window), and stops again when the app goes. ponytail: reads the window's texts on the event thread, at most
 * once a second (a small tree; the check-in pass's timer changes it every second).
 */
object AppEventWatch {
    @Volatile var events: SeenEvents? = null
    private var watching: String? = null
    private var lastRead = 0L

    /** The service (re)connected with its declared event types. */
    fun reset() { watching = null }

    /** Windows changed on the main screen: start or stop hearing content changes for a watched app in front. */
    fun windows(service: AccessibilityService, mainApps: List<String>, now: Long = android.os.SystemClock.uptimeMillis()) {
        val pkg = watched(mainApps)
        if (pkg == watching) return
        watching = pkg
        service.serviceInfo = service.serviceInfo?.apply {
            eventTypes = if (pkg != null) eventTypes or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED else eventTypes and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED.inv()
        }
        if (pkg != null) read(pkg, now)
    }

    /** The app in front whose screen is read: one with reviewed events that App control allows (a blocked app is never read, Codex P2). */
    fun watched(mainApps: List<String>, allowed: (String) -> Boolean = com.misura.phone.access.AppAccess::allows): String? =
        mainApps.firstOrNull { p -> APP_EVENTS.any { it.pkg == p } && allowed(p) }

    /** A content change in [pkg]'s window. */
    fun content(pkg: String?, now: Long = android.os.SystemClock.uptimeMillis()) { if (pkg != null && pkg == watching) read(pkg, now) }

    private fun read(pkg: String, now: Long) {
        if (now - lastRead < 1_000L) return
        lastRead = now
        val texts = ScreenReader.readMain(pkg)?.let(::texts) ?: return
        seenOn(pkg, texts, System.currentTimeMillis(), ZoneId.systemDefault())
    }

    /** Records every event of [pkg] that [texts] show; true when one was new. */
    fun seenOn(pkg: String, texts: List<String>, now: Long, zone: ZoneId): Boolean =
        APP_EVENTS.filter { it.pkg == pkg }.map { e -> e.seenIn(texts, now, zone)?.let { events?.seen(e, it) } == true }.any { it }

    /** A window's words in tree order: each node's text, else its description. */
    fun texts(n: UiNode): List<String> = listOfNotNull((n.text ?: n.desc)?.takeIf { it.isNotBlank() }) + n.children.flatMap(::texts)
}

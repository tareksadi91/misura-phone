package com.misura.phone.notify

import android.content.Context
import com.misura.phone.BuildConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/** Debug diagnostics only: no message text, sender, conversation id or raw extras. */
object ProbeLog {
    internal const val MAX_BYTES = 256 * 1024
    internal const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    private fun file(ctx: Context) = File(ctx.filesDir, "probe/notification-metadata.jsonl")

    @Synchronized fun clean(ctx: Context) {
        // The previous format contains plaintext conversations; never show or retain it.
        val legacy = File(ctx.filesDir, "probe/notifications.jsonl")
        runCatching { if (legacy.exists()) legacy.delete() } // best effort; diagnostics must never crash the app
        clean(file(ctx), BuildConfig.DIAGNOSTICS, System.currentTimeMillis())
    }

    @Synchronized fun append(ctx: Context, pkg: String, c: Captured, marks: Map<String, String> = emptyMap()) {
        clean(ctx)
        append(file(ctx), pkg, c, BuildConfig.DIAGNOSTICS, System.currentTimeMillis(), marks)
    }

    /** Notification [key] (opaque hash) went away: [reason] is Android's REASON_* number (8 = the app cancelled it, 2 = swiped). */
    @Synchronized fun removed(ctx: Context, pkg: String, key: String, reason: Int) {
        clean(ctx)
        write(file(ctx), BuildConfig.DIAGNOSTICS, System.currentTimeMillis()) { put("pkg", pkg.take(255)); put("key", key); put("removed", reason) }
    }

    internal fun append(file: File, pkg: String, c: Captured, debug: Boolean, now: Long, marks: Map<String, String> = emptyMap()) =
        write(file, debug, now) {
            put("pkg", pkg.take(255))
            put("replyAction", c.replyActionIndex ?: -1); put("authRequired", c.replyAuthRequired)
            put("messageCount", c.msgs.size)
            marks.forEach { (k, v) -> put(k, v.take(64)) }
        }

    private fun write(file: File, debug: Boolean, now: Long, fields: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
        clean(file, debug, now)
        if (!debug) return
        val line = buildJsonObject { put("at", now); fields() }.toString() + "\n"
        file.parentFile?.mkdirs()
        if (file.length() + line.toByteArray(Charsets.UTF_8).size > MAX_BYTES) file.writeText("")
        file.appendText(line)
    }

    /**
     * How a notification is built, never what it says: which one ([id]), its channel and category, Android's flags (ongoing, foreground
     * service, promoted Live Update…), the template, whether the app draws its own view, and whether title, text, progress or a running
     * clock are set. Read to learn what an app's live notification (a rental, a delivery) looks like (live tile plan, 27 Dec).
     */
    fun marks(sbn: android.service.notification.StatusBarNotification, importance: Int?, update: Boolean): Map<String, String> {
        val n = sbn.notification; val x = n.extras
        @Suppress("DEPRECATION") val custom = n.contentView != null || n.bigContentView != null || n.headsUpContentView != null
        return buildMap {
            put("key", Integer.toHexString(sbn.key.hashCode())); put("update", update.toString()); put("importance", importance?.toString().orEmpty())
            put("tap", n.contentIntent?.let { if (android.os.Build.VERSION.SDK_INT >= 31 && it.isActivity) "activity" else "other" } ?: "none")
            // Channel ids are the app's own strings (a chat app can put a conversation id in them): an opaque hash, matched to `dumpsys
            // notification` on the phone by hand. Category and template only when they are Android's own names.
            put("channel", n.channelId?.let { Integer.toHexString(it.hashCode()) }.orEmpty()); put("category", n.category?.takeIf { it in CATEGORIES }.orEmpty())
            put("flags", Integer.toHexString(n.flags)); put("template", x.getString(android.app.Notification.EXTRA_TEMPLATE)?.removePrefix("android.app.Notification$")?.takeIf { it in TEMPLATES }.orEmpty())
            put("custom", custom.toString()); put("promoteAsked", x.getBoolean("android.requestPromotedOngoing").toString())
            put("hasTitle", (x.getCharSequence(android.app.Notification.EXTRA_TITLE) != null).toString())
            put("hasText", (x.getCharSequence(android.app.Notification.EXTRA_TEXT) != null || x.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT) != null).toString())
            put("progress", (x.getInt(android.app.Notification.EXTRA_PROGRESS_MAX) > 0 || x.getBoolean(android.app.Notification.EXTRA_PROGRESS_INDETERMINATE)).toString())
            // What could fill the tile's cover: a big picture, the large icon (a car, a restaurant), the app's colour (live tile, 27 Dec).
            put("picture", (x.containsKey(android.app.Notification.EXTRA_PICTURE) || x.containsKey(android.app.Notification.EXTRA_PICTURE_ICON)).toString())
            put("largeIcon", (n.getLargeIcon() != null).toString()); put("color", if (n.color != 0) Integer.toHexString(n.color) else "")
            put("clock", x.getBoolean(android.app.Notification.EXTRA_SHOW_CHRONOMETER).toString())
            // The notification's time lies ahead (an ETA) or the clock counts down. ponytail: whether Android actually shows it (show-when,
            // MetricStyle's own timers) is not derived; the template says MetricStyle.
            put("future", (n.`when` > System.currentTimeMillis() || x.getBoolean(android.app.Notification.EXTRA_CHRONOMETER_COUNT_DOWN)).toString())
        }
    }

    private val TEMPLATES = setOf("BigTextStyle", "BigPictureStyle", "InboxStyle", "MessagingStyle", "MediaStyle", "DecoratedCustomViewStyle",
        "DecoratedMediaCustomViewStyle", "CallStyle", "ProgressStyle", "MetricStyle")
    private val CATEGORIES = with(android.app.Notification::class.java) {
        fields.filter { it.name.startsWith("CATEGORY_") && it.type == String::class.java }.mapNotNull { runCatching { it.get(null) as String }.getOrNull() }.toSet()
    }

    internal fun clean(file: File, debug: Boolean, now: Long) {
        if (!file.exists()) return
        // Check size before reading even one line of a possibly old/corrupt file.
        val expired = !debug || file.length() > MAX_BYTES || runCatching {
            val first = file.bufferedReader().use { it.readLine() } ?: return@runCatching true
            val at = Json.parseToJsonElement(first).jsonObject.getValue("at").jsonPrimitive.content.toLong()
            at > now || now - at >= MAX_AGE_MS
        }.getOrDefault(true)
        check(!expired || file.delete()) { "probe cleanup failed" }
    }

    @Synchronized fun tail(ctx: Context, n: Int = 50): List<String> {
        clean(ctx)
        if (!BuildConfig.DIAGNOSTICS) return emptyList()
        return file(ctx).takeIf { it.exists() }?.readLines()?.takeLast(n.coerceIn(0, 50))?.reversed().orEmpty()
    }
}

package com.misura.phone.widget

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import com.misura.core.widget.AppWidgetReader
import com.misura.core.widget.WidgetSeen
import com.misura.core.widget.appWidgetReader
import com.misura.core.widget.isDone
import com.misura.core.widget.line
import com.misura.phone.store.StorageCipher
import com.misura.phone.store.privateString
import com.misura.phone.store.putSecret
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Apps' own widgets hosted out of sight (owner, 23 Dec: Freeletics' workout of the day on the gym tile). For each kept habit whose app has
 * a reviewed reader ([com.misura.core.widget.APP_WIDGET_READERS]) Misura binds that widget once (Android asks the owner the first time;
 * without that permission nothing is read and the tile stays plain), and while Home is in front listens to it. Every update is read:
 * its texts give the tile's line and the done state ([WidgetSeen], sealed), its pictures, drawn without its texts, the tile's cover
 * ([CoverArt], as a media cover). Nothing is polled: the app decides when its widget changes.
 */
class HostedWidgets(ctx: Context, private val art: CoverArt, private val cipher: StorageCipher = StorageCipher.shared,
    private val clock: () -> Long = System::currentTimeMillis, private val onChange: () -> Unit) {
    private val app = ctx.applicationContext
    private val prefs = app.getSharedPreferences("hosted-widgets", Context.MODE_PRIVATE)
    private val codec = MapSerializer(String.serializer(), WidgetSeen.serializer())
    private val lines = HashMap<String, String?>()
    private val views = HashMap<String, AppWidgetHostView>()
    private var listening = false
    @Volatile private var watched = emptySet<String>()

    private val host = object : AppWidgetHost(app, HOST_ID) {
        override fun onCreateView(context: Context, id: Int, info: AppWidgetProviderInfo?): AppWidgetHostView = object : AppWidgetHostView(context) {
            override fun updateAppWidget(remote: RemoteViews?) {
                super.updateAppWidget(remote)
                info?.provider?.packageName?.let { updated(it, remote, this) }
            }
        }
    }

    /** The widget's line for the tile, as last read (null = nothing read yet). */
    fun line(pkg: String): String? = synchronized(lines) { lines[pkg] }

    fun seen(pkg: String): WidgetSeen = synchronized(prefs) { stored()[pkg] ?: WidgetSeen() }

    /**
     * Home came to the front ([apps] = the kept habits' apps) or left (empty / [on] false): bind what is new, re-create the views (a fresh
     * read of what each widget shows now) and listen; stop listening when Home goes.
     */
    fun visible(on: Boolean, apps: Set<String>) = runCatching {
        val readers = apps.mapNotNull(::appWidgetReader)
        watched = if (on) readers.map { it.pkg }.toSet() else emptySet()
        if (!on || readers.isEmpty()) { if (listening) host.stopListening(); listening = false; return@runCatching }
        val mgr = AppWidgetManager.getInstance(app)
        host.startListening(); listening = true
        readers.forEach { r -> bound(mgr, r)?.let { id -> views[r.pkg] = host.createView(app, id, mgr.getAppWidgetInfo(id)) } }
    }

    /** The bound widget id for [r], binding it now if Android allows it; null when not allowed (the owner hasn't agreed). */
    private fun bound(mgr: AppWidgetManager, r: AppWidgetReader): Int? {
        val cn = ComponentName(r.pkg, r.provider)
        val key = "id:" + r.pkg
        prefs.getInt(key, -1).takeIf { it != -1 && mgr.getAppWidgetInfo(it)?.provider == cn }?.let { return it }
        val id = host.allocateAppWidgetId()
        if (!mgr.bindAppWidgetIdIfAllowed(id, cn)) { host.deleteAppWidgetId(id); return null }
        // The size it is drawn at: a 4 x 2 home-screen widget, as its large layout expects.
        mgr.updateAppWidgetOptions(id, Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, W_DP); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, W_DP)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, H_DP); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, H_DP) })
        prefs.edit().putInt(key, id).apply()
        return id
    }

    /**
     * The hosted widget of [pkg] changed to [remote], now shown in [v]. No views ([remote] null) is Android's own placeholder, not the app
     * (phone, 23 Dec: "Couldn't add widget." on a fresh bind, read as "not done" a second before the app's "Well done"), so it is not read;
     * nor is an app Home no longer watches (its habit switched off, or the app blocked; Codex P2).
     */
    internal fun updated(pkg: String, remote: RemoteViews?, v: View) { if (remote != null && pkg in watched) read(pkg, v) }

    private fun read(pkg: String, v: View) {
        val r = appWidgetReader(pkg) ?: return
        val texts = texts(v)
        if (texts.isEmpty()) return
        synchronized(lines) { lines[pkg] = r.line(texts) }
        synchronized(prefs) {
            val all = stored(); val now = all[pkg] ?: WidgetSeen()
            val next = now.saw(r.isDone(texts), clock())
            if (next != now) prefs.putSecret(KEY, Json.encodeToString(codec, all + (pkg to next)), cipher)
        }
        picture(v)?.let { bmp -> Thread { art.keep(pkg, bmp); onChange() }.start() } ?: onChange()
    }

    private fun stored(): Map<String, WidgetSeen> = prefs.privateString(KEY, cipher)?.let { runCatching { Json.decodeFromString(codec, it) }.getOrNull() }.orEmpty()

    /**
     * The tile's cover: the widget drawn at its size with its pictures and colours but without its words, small marks (its logo) and
     * empty blocks (bars it draws from data) — phone, 23 Dec: those sat behind the tile's own words and button. The tile says the
     * same things itself. ponytail: "small" = under 24 dp on a side (Freeletics: logo 14 dp, its picture 41 dp); a per-reader list if that fails a widget.
     */
    private fun picture(v: View): Bitmap? = runCatching {
        val d = app.resources.displayMetrics.density
        val w = (W_DP * d).toInt(); val h = (H_DP * d).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val mark = 24 * d
        val shown = all(v).filter { x -> x.visibility == View.VISIBLE && when (x) {
            is TextView -> true
            is ImageView -> minOf(x.width, x.height) < mark
            is ViewGroup -> x.childCount == 0
            else -> false
        } }
        shown.forEach { it.visibility = View.INVISIBLE }
        try { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) } } finally { shown.forEach { it.visibility = View.VISIBLE } }
    }.getOrNull()

    companion object {
        private const val HOST_ID = 0x4d57 // "MW": Misura's widget host
        private const val KEY = "seen"
        private const val W_DP = 360
        private const val H_DP = 180

        private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

        /** The widget's visible words in tree order. */
        fun texts(v: View): List<String> = all(v).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE }.mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
    }
}

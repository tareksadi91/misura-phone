package com.misura.phone.widget

import com.misura.core.widget.HabitRecord
import com.misura.core.widget.HabitToday
import com.misura.core.widget.app
import com.misura.core.widget.refusal
import com.misura.core.widget.today
import com.misura.core.widget.withEvidence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.ZoneId
import kotlinx.coroutines.launch

/** A habit as Home shows it now: the kept record, how it stands today, and what today's playback says. */
data class HabitNow(val record: HabitRecord, val today: HabitToday, val evidence: com.misura.core.widget.Evidence,
    /** The latest time of the habit's after-event (the gym check-in), or null. */
    val event: Long? = null,
    /** The line its app's own widget gives (hosted, read; 23 Dec), or null: the rule's line then. */
    val shown: String? = null)

/**
 * Home's habit widgets: the store, the listened time and the covers in one place. [current] is the one read: it records today's done once
 * the evidence reaches the rule (so the tile ticks without a tap and the week keeps it) and answers how each habit stands.
 */
class Widgets(val store: RoomWidgetStore, val tallies: MediaTallies, val art: CoverArt, val events: SeenEvents? = null) {
    /** Apps' own widgets, hosted out of sight (set by the app graph). */
    var hosted: HostedWidgets? = null

    /**
     * Home came to the front ([on]) or its habits changed: hosted widgets listen only while it is in front, and only for the apps of the
     * habits kept on now, read from the store (Codex P2: the habits Home last showed can be stale on return, and Android hands over the
     * cached widget at once). An app blocked in App control is never read.
     */
    suspend fun visible(on: Boolean, allowed: (String) -> Boolean = com.misura.phone.access.AppAccess::allows) {
        val apps = if (on) store.all().filter { it.enabled }.mapNotNull { it.spec.app }.filter(allowed).toSet() else emptySet()
        hosted?.visible(on, apps)
    }

    /** Home left: stop listening. */
    fun hidden() { hosted?.visible(false, emptySet()) }
    @Volatile private var watching: Set<String> = emptySet()
    private val tick = MutableStateFlow(0)
    /** Ticks when listened time or a cover changed (the store has its own [RoomWidgetStore.changes]). */
    val evidence: StateFlow<Int> = tick
    var watcher: MediaWatcher? = null

    // The watched apps follow committed widget changes (a Settings switch, the loader, a removal), not Home's refreshes (review round 1).
    init { store.committed = { rewatch(store.all()) } }

    private fun rewatch(all: List<HabitRecord>) {
        keptApps = all.mapNotNull { it.spec.app }.toSet()
        val apps = all.filter { it.enabled && it.spec.done.finish }.mapNotNull { it.spec.app }.toSet()
        if (apps != watching) { watching = apps; watcher?.refresh() }
    }

    /** The apps whose media sessions count: the targets of enabled media habits. */
    fun wanted(): Set<String> = watching

    /** Every kept widget's app: their covers stay in the cover cache whatever its age. */
    @Volatile var keptApps: Set<String> = emptySet(); private set

    fun evidenceChanged() { tick.value++ }

    /**
     * What the media watcher calls on new evidence (the app graph wires exactly this): Home hears of it, and a finish is recorded in the
     * store at once, whether Home is open or not.
     */
    fun recordEvidence(scope: kotlinx.coroutines.CoroutineScope, clock: () -> Long = System::currentTimeMillis, zone: () -> ZoneId = ZoneId::systemDefault) {
        evidenceChanged()
        scope.launch { runCatching { current(clock(), zone()) } }
    }

    /**
     * Keeps [spec] as habit [id] (new, or replacing that habit's description while its state stays), or returns why not ([refusal]).
     * Phase 1: only the debug loader calls this; Phase 2's make_widget will.
     */
    suspend fun keep(spec: com.misura.core.widget.HabitSpec, id: String, now: Long, installed: (String) -> Boolean): String? {
        spec.refusal(installed)?.let { return it }
        if (store.all().any { it.id == id }) store.update(id) { it.copy(spec = spec) } else store.put(HabitRecord(id, spec, createdAt = now))
        return null
    }

    /** Removes habit [id]; its app's cover and listened time go too when no other habit watches that app. */
    suspend fun remove(id: String) {
        val all = store.all()
        val app = all.firstOrNull { it.id == id }?.spec?.app
        store.remove(id)
        if (app != null && all.none { it.id != id && it.spec.app == app }) { art.forget(app); tallies.forget(app) }
    }

    suspend fun current(now: Long, zone: ZoneId): List<HabitNow> {
        val all = store.all()
        rewatch(all) // the first read after start; later changes arrive through the store
        return all.map { r ->
            val event = r.spec.after?.let { a -> com.misura.core.widget.appEvent(a.pkg, a.id)?.let { events?.last(it) } }
            val pkg = r.spec.app
            val evidence = when {
                pkg == null -> com.misura.core.widget.Evidence()
                r.spec.done.finish -> tallies.evidence(pkg, now, zone)
                // The app's widget changed to done after the habit began today: today's check-in (none yet = nothing counts; Codex P1: a
                // morning workout measured from yesterday's check-in closed tonight's tile), else the start of today. Never yesterday's done.
                r.spec.done.widget -> com.misura.core.widget.Evidence(finishedAt = run {
                    val today = com.misura.core.widget.dayStart(now, zone)
                    val since = if (r.spec.after != null) event?.takeIf { it >= today } else today
                    since?.let { hosted?.seen(pkg)?.doneAfter(it) }
                })
                else -> com.misura.core.widget.Evidence()
            }
            val kept = r.withEvidence(evidence, now, zone)
            if (kept != r) store.update(r.id) { it.withEvidence(evidence, now, zone) }
            HabitNow(kept, kept.today(evidence, now, zone, event), evidence, event, pkg?.let { hosted?.line(it) })
        }
    }
}

/** Minutes played today of the current or last item, for a mark made by hand on a finish habit; null for a tap habit or before any play. */
val HabitNow.minutes: Int? get() = if (record.spec.done.finish && evidence.played) (evidence.playedMs / 60_000L).toInt() else null

/** What Home can do to a habit: open its target, hide it until its next window, rename, change size, mark done, remove. */
class HabitActions(
    val open: (HabitNow) -> Unit, val hide: suspend (HabitNow) -> Unit, val rename: suspend (HabitNow, String) -> Unit,
    val size: suspend (HabitNow, com.misura.core.widget.Size) -> Unit, val markDone: suspend (HabitNow) -> Unit, val remove: suspend (HabitNow) -> Unit,
)

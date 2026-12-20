package com.misura.core.widget

import java.security.MessageDigest
import java.util.UUID

/** Every field a kept habit runs on, with the size it is kept at, so the Add tap approves exactly what the pick card showed. */
fun HabitSpec.digest(size: Size): String {
    val bytes = copy(size = size).encode().toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/**
 * The pick card's gate (Phase 2, spec §6): make_widget only offers; the owner's Add tap keeps the offered description at the size the card
 * was on (bound by [digest] over both), without another model call. As the routine gate: one open card per session (a changed description
 * replaces it, so an old tap adds nothing), an earlier outcome answers a repeat call, in memory only. [answered]'s choice is the size's
 * index (anything else is a no) and [shown] the description the card drew: its digest at that size must be the offered one.
 */
class WidgetGate(private val clock: () -> Long = System::currentTimeMillis, private val validMs: Long = 5 * 60_000, private val prefix: String = "wd") {
    sealed interface Result {
        data class Ask(val id: String) : Result
        data class Done(val summary: String) : Result
    }
    private class Pending(val id: String, val session: String?, val spec: HabitSpec, val digests: Map<Size, String>, val expires: Long, val keep: (HabitSpec) -> String)
    private val pending = mutableListOf<Pending>()
    private val done = mutableMapOf<String, Pair<Long, String>>()
    private val outcomes = mutableMapOf<String, String>()

    @Synchronized fun offer(spec: HabitSpec, session: String?, keep: (HabitSpec) -> String): Result {
        prune()
        done[doneKey(session, spec)]?.let { return Result.Done(it.second) }
        pending.removeAll { it.session == session }
        val id = "$prefix:${UUID.randomUUID()}"
        pending += Pending(id, session, spec, Size.entries.associateWith { spec.digest(it) }, clock() + validMs, keep)
        return Result.Ask(id)
    }

    @Synchronized fun answered(id: String, choice: Int, shown: HabitSpec?) {
        prune()
        val size = Size.entries.getOrNull(choice)
        val p = pending.firstOrNull { it.id == id }
        if (p == null) { if (size != null) outcomes[id] = "Not added: the card had expired or was replaced. Ask again."; return }
        pending.remove(p)
        if (size == null) { outcomes[id] = "Not added: the user said no."; return }
        val chosen = p.spec.copy(size = size)
        if (shown?.digest(size) != p.digests[size]) { outcomes[id] = "Not added: the card did not show this widget. Ask again."; return }
        val result = runCatching { p.keep(chosen) }.getOrElse { "Not added: it failed (${it.javaClass.simpleName})." }
        done[doneKey(p.session, p.spec)] = clock() to result
        outcomes[id] = result
    }

    @Synchronized fun outcome(id: String): String? = outcomes.remove(id)
    @Synchronized fun revoke(session: String?) { pending.removeAll { it.session == session } }

    private fun doneKey(session: String?, spec: HabitSpec) = "$session|${spec.digest(Size.MEDIUM)}"
    private fun prune() {
        val now = clock()
        pending.removeAll { it.expires <= now }
        done.entries.removeAll { it.value.first + validMs <= now }
    }
}

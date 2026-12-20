package com.misura.phone

import com.misura.core.agent.Say

/** One tool that asks on a card: what its tap does, what the tap did (for the model's next turn), and how a stop voids its open cards (that session's only). */
internal class GateOwner(val answered: (String, Boolean) -> Unit, val stopped: (String?) -> Unit, val outcome: (String) -> String? = { null })

/**
 * Routes a card tap to the tool that asked, by the card id's prefix: "cal:" calendar, "rt:" routine, "sc:" shortcut, "wd:" widget pick,
 * anything else use_app. The Agent's onChoose / chooseNote / onStopped in [MisuraGraph] are exactly these, so a test drives the same routing.
 */
internal class CardGates(private val calendar: GateOwner, private val routine: GateOwner, private val shortcut: GateOwner, private val useApp: GateOwner,
    /** "wd:" pick cards (make_widget): the tap's index is the size, and the card's own description goes with it. */
    private val widget: com.misura.phone.widget.MakeWidgetTool? = null) {
    private fun owner(gate: String) = when {
        gate.startsWith("cal:") -> calendar
        gate.startsWith("rt:") -> routine
        gate.startsWith("sc:") -> shortcut
        else -> useApp
    }
    /** Only the first choice (Add / Save / Keep / Remove / Go ahead) is a yes. */
    val onChoose: (Say.Question, Int) -> Unit = { q, i -> q.gate?.let { if (it.startsWith("wd:")) widget?.answered(it, i, q.widget) else owner(it).answered(it, i == 0) } }
    /** Only routine and shortcut cards report what their tap did; others say nothing. */
    val chooseNote: (Say.Question, Int) -> String? = { q, _ -> q.gate?.let { g -> if (g.startsWith("wd:")) widget?.outcome(g) else g.takeIf { it.startsWith("rt:") || it.startsWith("sc:") }?.let { owner(it).outcome(it) } } }
    val onStopped: (String) -> Unit = { s -> calendar.stopped(s); useApp.stopped(s); routine.stopped(s); shortcut.stopped(s); widget?.stopped(s) }
}

/** The four owners as [MisuraGraph] wires them: each tool's own answered / stopped (/ outcome). One place, so a test builds exactly this. */
internal fun cardGates(calendar: com.misura.phone.hands.Calendar, routine: com.misura.phone.routine.RoutineTool,
    shortcut: com.misura.phone.shortcut.ShortcutTool, useApp: com.misura.phone.hands.UseApp, widget: com.misura.phone.widget.MakeWidgetTool? = null) =
    CardGates(GateOwner(calendar::answered, calendar::stopped), GateOwner(routine::answered, routine::stopped, routine::outcome),
        GateOwner(shortcut::answered, shortcut::stopped, shortcut::outcome), GateOwner(useApp::answered, useApp::stopped), widget)

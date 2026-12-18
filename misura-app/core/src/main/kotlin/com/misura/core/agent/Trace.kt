package com.misura.core.agent

/**
 * A run's trace, for debug builds (SYSTEM.md 11 Dec): what happened, in order, without what was said. Metadata only: kinds, names,
 * counts, outcome codes and screen geometry. Never the user's words, typed text, tool arguments or results, transcripts or audio:
 * encryption at rest does not make a password safe to keep. The app decides where events go ([TraceSink]); release builds drop them.
 */
sealed interface TraceEvent {
    val session: String?; val at: Long

    /** Words came into a session: who sent them (owner, app, shortcut, debug), spoken or typed, how long. Steering = said while a step worked. */
    data class TurnIn(override val session: String, override val at: Long, val turn: Int, val origin: String, val voice: Boolean, val chars: Int, val steering: Boolean = false) : TraceEvent

    /** One call of a model reply and how it ended: [outcome] = ok, error, ask, … (the result's top-level keys, never their values). */
    data class Call(override val session: String, override val at: Long, val turn: Int, val index: Int, val name: String, val outcome: List<String>) : TraceEvent

    /** A turn ended: the session's status and what it shows (answer, question, approve, problem, none). */
    data class TurnEnd(override val session: String, override val at: Long, val status: String, val say: String) : TraceEvent

    /** One step of a hand run in an app, or one web listings read or pick, as its reviewed, word-free log line (action, outcome code, counts, geometry, a host; never screen or page words). */
    data class Hand(override val session: String?, override val at: Long, val line: String) : TraceEvent
}

/** Where trace events go. Must never throw into the work it watches: callers wrap it ([safe]). */
fun interface TraceSink {
    fun record(e: TraceEvent)

    companion object {
        val NONE = TraceSink { }
        /** [sink], but a failure is dropped: a trace never changes what a run does. */
        fun safe(sink: TraceSink) = TraceSink { e -> runCatching { sink.record(e) } }
    }
}

/** What a session shows, as a trace word: its reply, else its message card. */
fun Session.traceKind() = when (say) { is Say.Answer -> "answer"; is Say.Question -> "question"; is Say.Problem -> "problem"; null -> if (message != null) "approve" else "none" }

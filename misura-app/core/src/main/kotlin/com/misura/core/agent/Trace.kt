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

    /** One call of a model reply and how it ended: [outcome] = ok, error, ask, … (the result's top-level keys, never their values).
     *  [code] = why it failed, a fixed code word from the code that failed it ([errorCode]), never the error's words (log review, 20 Dec). */
    data class Call(override val session: String, override val at: Long, val turn: Int, val index: Int, val name: String, val outcome: List<String>, val code: String? = null) : TraceEvent

    /** A turn ended: the session's status and what it shows (answer, question, approve, problem, none); [why] = a failed turn's code word. */
    data class TurnEnd(override val session: String, override val at: Long, val status: String, val say: String, val why: String? = null) : TraceEvent

    /** One step of a hand run in an app, or one web listings read or pick, as its reviewed, word-free log line (action, outcome code, counts, geometry, a host; never screen or page words). */
    data class Hand(override val session: String?, override val at: Long, val line: String) : TraceEvent
}

/** The result field that says why a call failed, as one code word (lowercase, digits, _ - :, at most 40): what the trace keeps of an error. */
const val ERROR_CODE = "errorCode"
private val CODE_WORD = Regex("[a-z0-9_:-]{1,40}")

/** Why [result] failed, for the trace: its [ERROR_CODE] when that is a code word, "unspecified" for an error without one, null when it did not fail.
 *  Anything else in that field (a word that is not a code word) is never kept. */
fun errorCode(result: kotlinx.serialization.json.JsonObject): String? =
    if (result["error"] == null) null else ((result[ERROR_CODE] as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { CODE_WORD.matches(it) } ?: "unspecified")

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

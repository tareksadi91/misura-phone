package com.misura.core.agent

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** WILL = happens on your tap (a draft waiting on its card); never written for anything already running. */
@Serializable enum class StepState { RUNNING, DONE, FAILED, WILL }

/** One line on screen per tool call. Label and result come from the tool's code, never the model. */
@Serializable
data class Step(
    val id: String, val turn: Int, val label: String, val state: StepState, val result: String? = null, val startedAt: Long, val endedAt: Long? = null,
    /** A send's step follows its task: the task is the truth for whether it went out (see [live]). */
    val taskId: String? = null,
    /** Package of the app the step works through (its icon); null = line icon only. */
    val app: String? = null,
    /** First task id of this draft group; legacy steps fall back to their turn and last card. */
    val draftGroup: String? = null,
)

/** The place cards on screen: ids into the session's find_places results, in the model's order. */
/** [line] = what show_places said about them: kept with the places, so a message card drawn in the same reply cannot take it (11 Dec). */
@Serializable data class Places(val placeIds: List<String>, val pick: String? = null, val line: String? = null,
    /** The model's one-line reason for each other place (placeId → reason): good, at most one catch. A place without one shows none. */
    val reasons: Map<String, String> = emptyMap(),
    /** The owner turn (as [turnNumber] counts) that showed these places; null on places saved before it existed. A later settled answer is a newer view than they are. */
    val turn: Int? = null)

/** The item cards on screen (things a tool found in an app): ids into the session's tool results, in the model's order. A session shows places or items, never both. */
@Serializable data class Items(val itemIds: List<String>, val pick: String? = null,
    /** What show_items said about them, like [Places.line]: while it is still what Misura says, the voice names every card (22 Dec). */
    val line: String? = null)

/** What Misura says: plain screen text, or a card when you have something to do. */
@Serializable
sealed interface Say {
    @Serializable @SerialName("answer") data class Answer(val line: String, val citations: List<Citation> = emptyList(), val provider: String? = null) : Say {
        /** [first] in front of this answer, its sources moved with the words (a Not saved line beside a verified lookup, 25 Dec). */
        fun after(first: String): Answer { val add = "$first\n\n"; return copy(line = add + line, citations = citations.map { c -> c.copy(start = c.start?.plus(add.length), end = c.end?.plus(add.length)) }) }
    }
    @Serializable @SerialName("question") data class Question(val line: String, val choices: List<String> = emptyList(),
        /** Set when a tool's own code asked (a tap that commits, stopped for your OK): the tool's id for this question; first choice = go ahead. Never set from the model's `ask`. */
        val gate: String? = null,
        /** A stopped send whose words and recipient were read off the app's screen: the quiet line above ("WhatsApp · FriendA"); [line] is then the exact text. */
        val label: String? = null,
        /** A tool's own card that says in a few words what the tap does ("I'll check if your train is late"); [line] is the exact thing it acts on, or the title itself when the card shows only the title (a routine card, 15 Dec). Such a card is never a message card: no spoken "go". */
        val title: String? = null,
        /** A pick card (make_widget, 18 Dec): the habit description it draws as three sizes; [choices] are "Add small/medium/large" and a tap's index is the size. */
        val widget: String? = null) : Say
    @Serializable @SerialName("problem") data class Problem(val line: String) : Say
}

/**
 * The message card: drafted messages waiting for your tap, kept apart from [Session.say] (the current reply), so an answer, a question
 * or a problem shows beside it without hiding it (16 Dec). The card draws each task's own payload, so the tap approves what it shows.
 */
@Serializable data class MessageCard(val taskId: String, val name: String, val app: String,
    /** More messages on the same card (one per person): one go sends them all, each as its own tracked task. */
    val also: List<Also> = emptyList(),
    /** Nothing carries on after this card any more: its messages went out and Misura finished with them (a quiet end). Replaces `more` (its opposite). */
    val told: Boolean = false) {
    /** Every send task on this card, in the order drafted. */
    val all: List<String> get() = listOf(taskId) + also.map { it.taskId }
    @Serializable data class Also(val taskId: String, val name: String)
}

package com.misura.phone.brain

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID

const val NOTE_EMPTY_SAY = "Empty note: delete it with Delete, or type something."
const val NOTE_NOT_SAVED = "Not saved. Try again."
const val NOTE_NOT_DELETED = "Not deleted. Try again."
const val NOTE_FORKED = "The note changed meanwhile; your version is saved as its own note."
const val NOTE_UNSAVED = "Not saved yet."

/**
 * The one owner of writing a note by hand (14 Dec): lives with the [Notebook] (so with the process, not with a screen), and the screens only render it and forward taps.
 * An editing [Session] opens with the note's words as the baseline. [leave] is the ONE save path, idempotent per session: Done, "‹ Notes" and Back ask for it
 * ([leave] with explicit = true: a problem keeps the editor open and says so); Home calls it with explicit = false when the owner navigates away from the editor
 * (the Home gesture, a notification), never because a screen was torn down (rotation does not save). The write runs in this controller's own scope, so it
 * survives navigation. The store decides conflicts ([Notebook.editOrFork]). What cannot be saved on an implicit leave waits in the one [unsaved] entry.
 */
class NoteEditing(private val notebook: Notebook, private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)) {
    enum class State { OPEN, SAVING, DONE }

    /** [id] null = a note not yet in the store. [baseline] = what the note said when the session opened. */
    class Session internal constructor(val token: String, val id: String?, val baseline: String, text: String, message: String? = null) {
        var text by mutableStateOf(text); internal set
        var state by mutableStateOf(State.OPEN); internal set
        /** A line for the owner: not saved, empty note, not deleted, or "Not saved yet." on a resumed session. */
        var message by mutableStateOf(message); internal set
        /** The editor goes back to the list when the session ends this way (a Delete lets the pane notice the note is gone by itself). */
        var goBack by mutableStateOf(false); internal set
        val over get() = text.trim().length > NOTE_MAX
    }

    /** Words that could not be saved when the editor was left without Done / Back. */
    class Unsaved(val id: String?, val baseline: String, val text: String)

    var session by mutableStateOf<Session?>(null); private set
    var unsaved by mutableStateOf<Unsaved?>(null); private set
    /** Said on the list: the last save kept as a note of its own. */
    var notice by mutableStateOf<String?>(null)
    /** Bumped whenever this controller changed the store: the list reads again. */
    var version by mutableIntStateOf(0); private set
    /** Bumped on every change of what [snapshot] holds. */
    var stamp by mutableIntStateOf(0); private set

    /** The session for [id] (null = a new note), the one already open if it is for the same note (rotation), else a new one starting from [storeText]. */
    fun begin(id: String?, storeText: String): Session {
        session?.let { if (it.state == State.OPEN && it.id == id) return it; leave(it, explicit = false) }
        return Session(UUID.randomUUID().toString(), id, storeText, storeText).also { session = it; stamp++ }
    }

    /** Opens what [unsaved] held: on its note if [stillThere], else as a new note WITH those words. */
    fun resume(stillThere: Boolean): Session {
        val u = unsaved!!
        unsaved = null
        val s = if (stillThere) Session(UUID.randomUUID().toString(), u.id, u.baseline, u.text, NOTE_UNSAVED)
        else Session(UUID.randomUUID().toString(), null, "", u.text, NOTE_UNSAVED)
        session = s; stamp++
        return s
    }

    fun type(s: Session, text: String) { if (s.state == State.OPEN) { s.text = text; s.message = null; stamp++ } }

    fun leave(s: Session, explicit: Boolean) {
        if (s.state != State.OPEN) return
        val words = s.text.trim()
        when {
            words.isEmpty() -> if (!explicit) finish(s, false) else if (s.id != null) s.message = NOTE_EMPTY_SAY else finish(s, true)
            words == s.baseline.trim() -> finish(s, explicit)
            words.length > NOTE_MAX -> if (!explicit) { unsaved = Unsaved(s.id, s.baseline, words); finish(s, false) }
            else -> {
                s.state = State.SAVING; s.message = null
                scope.launch {
                    val r = try { if (s.id == null) notebook.add(words, "typed", null)?.let { Notebook.Edited.SAVED } else notebook.editOrFork(s.id, s.baseline, words) }
                        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                    when {
                        r != null -> { if (r == Notebook.Edited.FORKED) notice = NOTE_FORKED; version++; finish(s, explicit) }
                        explicit -> { s.message = NOTE_NOT_SAVED; s.state = State.OPEN }
                        else -> { unsaved = Unsaved(s.id, s.baseline, words); finish(s, false) }
                    }
                }
            }
        }
    }

    fun delete(s: Session) {
        val id = s.id ?: return
        if (s.state != State.OPEN) return
        s.state = State.SAVING; s.message = null
        scope.launch {
            val ok = try { notebook.delete(id) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            if (ok) { version++; finish(s, false) } else { s.message = NOTE_NOT_DELETED; s.state = State.OPEN }
        }
    }

    private fun finish(s: Session, goBack: Boolean) { s.goBack = goBack; s.state = State.DONE; if (session === s) session = null; stamp++ }

    /** What survives process death (kept in Home's saved state): the open session and the unsaved entry. */
    fun snapshot(): String = buildJsonObject {
        session?.takeIf { it.state == State.OPEN }?.let { s -> put("s", buildJsonObject { put("id", s.id); put("b", s.baseline); put("t", s.text) }) }
        unsaved?.let { u -> put("u", buildJsonObject { put("id", u.id); put("b", u.baseline); put("t", u.text) }) }
    }.toString()

    /** Re-hydrates an empty controller from [snapshot] (after process death); does nothing when there is already something. */
    fun restore(saved: String) {
        if (saved.isEmpty() || session != null || unsaved != null) return
        runCatching {
            val o = Json.parseToJsonElement(saved).jsonObject
            fun id(e: JsonObject) = (e["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            o["s"]?.jsonObject?.let { e -> session = Session(UUID.randomUUID().toString(), id(e), e["b"]!!.jsonPrimitive.content, e["t"]!!.jsonPrimitive.content) }
            o["u"]?.jsonObject?.let { e -> unsaved = Unsaved(id(e), e["b"]!!.jsonPrimitive.content, e["t"]!!.jsonPrimitive.content) }
            stamp++
        }
    }
}

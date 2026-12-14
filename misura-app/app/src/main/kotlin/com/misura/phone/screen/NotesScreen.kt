package com.misura.phone.screen

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.misura.core.agent.Nav
import com.misura.core.agent.Screen
import com.misura.phone.TaskLine
import com.misura.phone.setup.groupLabel
import com.misura.phone.setup.groupName
import com.misura.phone.cards.Looks
import com.misura.phone.brain.NOTE_MAX
import com.misura.phone.brain.Note
import com.misura.phone.brain.Notebook
import com.misura.phone.brain.RefStatus
import com.misura.phone.brain.ageWords
import com.misura.phone.brain.matching
import com.misura.phone.cards.Field
import com.misura.phone.cards.Kind
import com.misura.phone.cards.LocalRadii
import com.misura.phone.cards.M
import com.misura.phone.cards.MButton
import com.misura.phone.cards.ST
import com.misura.phone.cards.T
import com.misura.phone.cards.u
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Shown when there are no notes (and no search): how one gets made. */
const val NOTES_EMPTY = "Say or type: make a note of …"
const val NOTES_UNREADABLE = "Notes temporarily unreadable."
const val NOTES_SEARCH = "Search notes"

/** Under a note: its project (if the owner named one) and how it came in. */
fun noteSubline(n: Note): String = listOfNotNull(n.project, if (n.origin == "voice") "on a walk" else "typed").joinToString(" · ")

/** Only when the last refresh failed: "References didn't update · 2 h ago" (the age of the last good copy). A refresh that worked, or none yet, says nothing. */
fun referencesLine(s: RefStatus, now: Long): String? =
    if (s.lastError == null) null else "References didn't update" + (s.lastOk?.let { " · ${ageWords(it, now)}" } ?: "")

/** The list's time groups (14 Dec): today, the other days of the last week (a weekday name is never ambiguous), everything older. */
enum class NoteGroup(val label: String) { TODAY("Today"), WEEK("This week"), EARLIER("Earlier") }

fun noteGroup(created: Long, now: Long, zone: ZoneId): NoteGroup {
    val day = Instant.ofEpochMilli(created).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when { !day.isBefore(today) -> NoteGroup.TODAY; day.isAfter(today.minusDays(7)) -> NoteGroup.WEEK; else -> NoteGroup.EARLIER }
}

/** Under a note: how it came in, then when (today HH:mm, this week the weekday, earlier "d MMM"), in the phone's time zone. */
fun noteDetail(n: Note, now: Long, zone: ZoneId, locale: Locale = Locale.getDefault()): String {
    val pattern = when (noteGroup(n.created, now, zone)) { NoteGroup.TODAY -> "HH:mm"; NoteGroup.WEEK -> "EEE"; NoteGroup.EARLIER -> "d MMM" }
    return noteSubline(n) + " · " + DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochMilli(n.created).atZone(zone))
}

/** One `---` block per note (id, created, edited, origin, project when named), then its words. */
fun notesMarkdown(notes: List<Note>): String = notes.joinToString("\n") { n ->
    buildString {
        append("---\n")
        append("id: ").append(n.id).append('\n')
        append("created: ").append(Instant.ofEpochMilli(n.created)).append('\n')
        append("edited: ").append(Instant.ofEpochMilli(n.edited)).append('\n')
        append("origin: ").append(n.origin).append('\n')
        n.project?.let { append("project: ").append(kotlinx.serialization.json.JsonPrimitive(it)).append('\n') } // a JSON string is a valid YAML one
        append("---\n")
        append(n.text).append('\n')
    }
}

/** Most characters one share carries (it travels as text through the system, never as a file on disk). */
const val EXPORT_MAX = 200 * 1024

/** Shares [markdown] through [launch]; null = launched, else the line to show (too large, or sharing would not open). */
fun shareOutcome(markdown: String, launch: (String) -> Unit): String? {
    if (markdown.length > EXPORT_MAX) return "Too many notes to share at once."
    return try { launch(markdown); null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { "Couldn't open sharing." }
}

/** The system share sheet with [markdown] as plain text. */
fun shareNotes(context: Context, markdown: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, markdown)
    context.startActivity(Intent.createChooser(send, "Export notes").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** What the editor says when an existing note is emptied: never a silent delete. */
const val NOTE_EMPTY_SAY = "Empty note: delete it with Delete, or type something."
const val NOTE_NOT_SAVED = "Not saved. Try again."
const val NOTE_PLACEHOLDER = "Write a note…"
const val NOTE_FORKED = "The note changed meanwhile; your version is saved as its own note."
const val NOTE_UNSAVED = "Not saved yet."

/** What an editor saved by leaving ("‹ Notes", Done, Back, the Home gesture, a notification): see [Notebook.Edited]. */
enum class SaveResult { SAVED, FORKED, FAILED }

/**
 * The one slot for words that could not be saved when the owner left the editor any other way than Done / Back (the Home gesture, a notification):
 * over the limit, or the store did not confirm. Kept in Home's saved state; Notes reopens on the editor with these words and "Not saved yet." and empties it.
 * [key] = the note's id, "new" for a new note, "" = nothing.
 */
class UnsavedNote internal constructor(private val k: MutableState<String>, private val t: MutableState<String>, private val b: MutableState<String>) {
    val key get() = k.value
    fun keep(key: String, text: String, baseline: String) { k.value = key; t.value = text; b.value = baseline }
    /** (text, baseline) when the slot holds [key]'s words; empties the slot. */
    fun take(key: String): Pair<String, String>? = if (k.value == key && key.isNotEmpty()) (t.value to b.value).also { keep("", "", "") } else null
    fun text() = t.value; fun baseline() = b.value
    fun clear() = keep("", "", "")
}
@Composable fun rememberUnsavedNote() = UnsavedNote(rememberSaveable { mutableStateOf("") }, rememberSaveable { mutableStateOf("") }, rememberSaveable { mutableStateOf("") })

/**
 * The Notes screens, shown on Home while the nav stack's top is [Screen.Notes] (the list), [Screen.Note] (one note open) or [Screen.NewNote]
 * (the editor, empty). The stack lives in Home's saved nav state, so rotation and process restore land on the same screen. Debug builds only:
 * Home passes a notebook only then. [onNav] = a new stack; [onHome] = back from the list. [query] = what the bottom field says ("Search notes").
 * [now] and [zone] group the list by day. Never throws to the caller.
 */
@Composable
fun NotesPane(nav: Nav, onNav: (Nav) -> Unit, onHome: () -> Unit, notebook: Notebook, query: String, now: Long, refStatus: () -> RefStatus?, onExport: (String) -> Unit, modifier: Modifier = Modifier,
    zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), unsaved: UnsavedNote = rememberUnsavedNote()) {
    var loaded by remember { mutableStateOf(false) }
    var notes by remember { mutableStateOf<List<Note>?>(emptyList()) }
    var status by remember { mutableStateOf<RefStatus?>(null) }
    var line by remember { mutableStateOf<String?>(null) }
    // Said on the list after a save that was kept as its own note; cleared when an editor opens.
    var notice by remember { mutableStateOf<String?>(null) }
    val top = nav.top
    // The activity can outlive a lock or a trip to another app while the notebook changes (a note saved or deleted by voice): after each resume
    // the store is read again, whatever screen of Notes is open (final review P2).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var resumes by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        var paused = false
        val observer = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) paused = true else if (e == Lifecycle.Event.ON_RESUME && paused) { paused = false; resumes++ } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var handled by remember { mutableIntStateOf(0) }
    // Read from the store (never a copy that could be stale) at the start, each time the list comes back to the front and on resume; opening a note reads nothing.
    LaunchedEffect(notebook, top == Screen.Notes, resumes) {
        if (loaded && top !is Screen.Notes && handled == resumes) return@LaunchedEffect
        handled = resumes
        withContext(Dispatchers.IO) { notebook.all() to runCatching(refStatus).getOrNull() }.let { (all, refs) -> notes = all; status = refs; loaded = true; line = null }
    }
    val scope = rememberCoroutineScope()
    fun back() { nav.back()?.let(onNav) ?: onHome() }
    LaunchedEffect(top != Screen.Notes) { if (top != Screen.Notes) notice = null }
    // One write path for both editors; [id] "new" = a note not yet in the store. A note changed or deleted meanwhile is never overwritten: the words become a note of their own.
    suspend fun save(id: String, text: String, baseline: String): SaveResult {
        val r = withContext(Dispatchers.IO) { if (id == "new") notebook.add(text, "typed", null)?.let { Notebook.Edited.SAVED } else notebook.editOrFork(id, baseline, text) }
        if (r == null) return SaveResult.FAILED
        notes = withContext(Dispatchers.IO) { notebook.all() }
        if (r == Notebook.Edited.FORKED) notice = NOTE_FORKED
        return if (r == Notebook.Edited.FORKED) SaveResult.FORKED else SaveResult.SAVED
    }
    // The editor was left without Done / Back (the Home gesture, a notification): it saves what differs from its start on its own, in a scope that outlives this
    // screen; words that cannot be saved (over the limit, the store did not confirm) go to the one unsaved slot, never lost.
    fun leaveSave(key: String, words: String, baseline: String) {
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
            val ok = words.length <= NOTE_MAX && try {
                if (key == "new") notebook.add(words, "typed", null) != null else notebook.editOrFork(key, baseline, words) != null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
            if (!ok) unsaved.keep(key, words, baseline)
        }
    }
    // Back on Notes with words that could not be saved: the editor with those words (the note, or a new one if it is gone).
    LaunchedEffect(loaded, top == Screen.Notes, unsaved.key) {
        if (!loaded || top != Screen.Notes || unsaved.key.isEmpty()) return@LaunchedEffect
        val k = unsaved.key
        onNav(nav.open(if (k == "new" || notes?.none { it.id == k } == true) Screen.NewNote else Screen.Note(k)))
    }
    Column(modifier) {
        if (top is Screen.Note) {
            val note = notes?.firstOrNull { it.id == top.id }
            // The note is gone (deleted on the phone, or the list could not be read): back to the list rather than an empty editor.
            LaunchedEffect(loaded, note == null) { if (loaded && note == null) back() }
            if (note != null) NoteEditor(key = note.id, initial = note.text, existing = true, onBack = ::back, unsaved = unsaved, onLeave = ::leaveSave,
                onSave = { text, baseline -> save(note.id, text, baseline) },
                // A deleted note is gone from the list, and the effect above takes you back to it.
                onDelete = { withContext(Dispatchers.IO) { notebook.delete(note.id) }.also { ok -> if (ok) notes = withContext(Dispatchers.IO) { notebook.all() } } })
        } else if (top == Screen.NewNote) {
            // Typed by hand: origin "typed", no project.
            NoteEditor(key = "new", initial = "", existing = false, onBack = ::back, unsaved = unsaved, onLeave = ::leaveSave,
                onSave = { text, _ -> save("new", text, "") },
                onDelete = { true })
        } else {
            NavLine("Home", "Notes", 0, onBack = ::back, onSteps = {}, Modifier.padding(horizontal = M.gutter - M.m), title = true)
            if (loaded) NotesList(notes, query, status?.let { referencesLine(it, now) }, line ?: notice, now, zone, locale,
                onOpen = { onNav(nav.open(Screen.Note(it.id))) },
                onRemove = { n ->
                    // A failed delete throws: the line springs back, and says so.
                    if (!withContext(Dispatchers.IO) { notebook.delete(n.id) }) { line = "Not deleted. Try again."; error("not deleted") }
                    line = null; notes = withContext(Dispatchers.IO) { notebook.all() }
                },
                // The notebook as it is at the tap, never what the screen last read.
                onExport = { scope.launch { val all = withContext(Dispatchers.IO) { notebook.all() }; notes = all; all?.let { line = shareOutcome(notesMarkdown(it.matching("")), onExport) } } })
        }
    }
}

/** The list grouped by time (Today, This week, Earlier; a group with no notes shows nothing), swipe to Delete, then the references line (only when the last refresh failed) and Export as the last line. */
@Composable
fun NotesList(notes: List<Note>?, query: String, references: String?, note: String?, now: Long, zone: ZoneId, locale: Locale, onOpen: (Note) -> Unit, onRemove: suspend (Note) -> Unit, onExport: () -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = M.gutter - M.m)) {
        if (notes == null) { Text(NOTES_UNREADABLE, style = ST.step, color = M.text2, modifier = Modifier.padding(vertical = 12.dp)); return@Column }
        val shown = notes.matching(query)
        if (shown.isEmpty()) Text(if (notes.isEmpty()) NOTES_EMPTY else "No notes match.", style = ST.step, color = M.text2, modifier = Modifier.padding(vertical = 12.dp))
        // Search keeps the groups: the same code, and a result still says how old it is.
        val groups = shown.groupBy { noteGroup(it.created, now, zone) }
        NoteGroup.entries.forEach { g -> groups[g]?.let { inGroup ->
            Text(groupLabel(g.label), style = groupName,
                modifier = Modifier.padding(top = 14.u, bottom = 5.u).semantics { heading() })
            inGroup.forEach { n -> androidx.compose.runtime.key(n.id) {
                TaskLine(n.text, maxLines = 2, action = "Delete", onRemove = { onRemove(n) }, detail = noteDetail(n, now, zone, locale)) { onOpen(n) }
            } }
        } }
        note?.let { Text(it, style = ST.step, color = M.text2, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 12.dp)) }
        references?.let { Text(it, style = ST.date, modifier = Modifier.padding(vertical = 12.dp)) }
        if (notes.isNotEmpty()) Text("Export all notes", style = ST.step, color = M.text2,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Export notes", onClick = onExport).padding(vertical = 16.dp))
    }
}

/**
 * The full-screen editor for one note, new ([existing] false) or open. One save path ([finish]) serves Done, "‹ Notes" and the system Back.
 * [onSave] / [onDelete] return whether the store confirmed; a failure says so and keeps the words. Over [NOTE_MAX] characters Done is off and
 * says why; the text is never cut, and nothing is thrown away unsaid: leaving with too many characters, or an open note emptied, stays here and says so.
 * A new note left blank saves nothing. [key] ties the draft to the saved state (rotation, process restore). [onBack] = back to the list.
 */
@Composable
fun NoteEditor(key: String, initial: String, existing: Boolean, onBack: () -> Unit, onSave: suspend (text: String, baseline: String) -> SaveResult, onDelete: suspend () -> Boolean,
    unsaved: UnsavedNote = rememberUnsavedNote(), /** Called when the editor is left without Done / Back (see the pane's leaveSave). */ onLeave: (key: String, words: String, baseline: String) -> Unit = { _, _, _ -> }) {
    // Words that could not be saved on an earlier leave come back first, with the start they belonged to. [baseline] = what the note said when the editor
    // opened (kept for rotation and restore, never reset): only a difference from it is written, and the store checks it again under its lock.
    val taken = remember(key) { unsaved.take(key) }
    val baseline by rememberSaveable(key) { mutableStateOf(taken?.second ?: initial) }
    var field by rememberSaveable(key, stateSaver = TextFieldValue.Saver) { mutableStateOf((taken?.first ?: initial).let { TextFieldValue(it, TextRange(it.length)) }) }
    var problem by remember { mutableStateOf<String?>(if (taken != null) NOTE_UNSAVED else null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Set when a save is confirmed; the effect below leaves on the main thread (a coroutine that comes back from the store may resume anywhere in tests).
    var leaving by remember { mutableStateOf(false) }
    val exit = remember { booleanArrayOf(false) }      // [0] = left by an explicit exit (nothing more to save when the editor goes away)
    LaunchedEffect(leaving) { if (leaving) { exit[0] = true; onBack() } }
    val liveField by rememberUpdatedState(field); val liveBusy by rememberUpdatedState(busy); val liveLeave by rememberUpdatedState(onLeave)
    // Gone any other way (the Home gesture, a notification, the note deleted elsewhere): what differs from the start is saved, never dropped.
    DisposableEffect(key) { onDispose {
        val w = liveField.text.trim()
        if (!exit[0] && !liveBusy && w.isNotEmpty() && w != baseline.trim()) liveLeave(key, w, baseline)
    } }
    var failLine by remember { mutableStateOf(NOTE_NOT_SAVED) }
    val words = field.text.trim()
    val length = words.length
    val over = length > NOTE_MAX
    // [leave] false for Delete: the pane sees the note gone and goes back itself (a second back would pass the list).
    fun run(failure: String, leave: Boolean = true, work: suspend () -> Boolean) {
        if (busy) return
        busy = true; problem = null; failLine = failure
        // Only the store's answer decides "not saved"; leaving the screen afterwards is not part of the save.
        scope.launch {
            val ok = try { work() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false } finally { busy = false }
            if (!ok) problem = failLine else if (leave) leaving = true else exit[0] = true
        }
    }
    // Reads the live text (not the values above): the system Back handler may hold an older lambda than the last frame.
    fun finish() {
        val words = field.text.trim()
        when {
            busy || words.length > NOTE_MAX -> {}
            words.isEmpty() -> if (existing) problem = NOTE_EMPTY_SAY else { exit[0] = true; onBack() }
            words == baseline.trim() -> { exit[0] = true; onBack() }
            else -> run(NOTE_NOT_SAVED) { onSave(words, baseline) != SaveResult.FAILED }
        }
    }
    BackHandler { finish() }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus(); keyboard?.show() } }
    Column(Modifier.fillMaxSize()) {
        NavLine("Notes", if (existing) "Delete" else "typed · now", 0, onBack = { finish() }, onSteps = {}, Modifier.padding(horizontal = M.gutter - M.m),
            onWords = if (existing) ({ run("Not deleted. Try again.", leave = false) {
                // Marked first: the pane drops this editor the moment the note is gone, and that must not read as leaving it unsaved.
                exit[0] = true; onDelete().also { if (!it) exit[0] = false }
            } }) else null)
        // The words fill the screen and scroll inside it; locked while a save is out.
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = M.gutter - M.m, vertical = 8.dp)) {
            if (field.text.isEmpty()) Text(NOTE_PLACEHOLDER, style = ST.said, color = M.text2)
            BasicTextField(field, { if (!busy) { field = it; problem = null } }, textStyle = ST.said, cursorBrush = SolidColor(M.orange),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Note text" })
        }
        val say = if (over) "$length characters, over the $NOTE_MAX limit. Shorten it." else problem
        Row(Modifier.fillMaxWidth().padding(horizontal = M.gutter - M.m), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (say != null) Text(say, style = ST.step, color = M.text2, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
            else Spacer(Modifier.weight(1f))
            if (say == null && length > COUNT_FROM) Text("$length / $NOTE_MAX", style = ST.date, modifier = Modifier.padding(start = 12.dp))
        }
        // Rides on the keyboard (Home's column insets); the left is for the format buttons (PR B).
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = M.gutter - M.m), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            MButton("Done", Kind.Commit, enabled = !over && !busy, compact = true) { finish() }
        }
    }
}

/** The quiet "N / 400" shows only past this many characters. */
private const val COUNT_FROM = 300

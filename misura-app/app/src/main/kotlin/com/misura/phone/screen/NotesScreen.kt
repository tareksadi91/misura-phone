package com.misura.phone.screen

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.misura.phone.brain.LineKind
import com.misura.phone.brain.Mark
import com.misura.phone.brain.NOTE_ITALIC
import com.misura.phone.brain.fromMarkdown
import com.misura.phone.brain.lineKind
import com.misura.phone.brain.plainLength
import com.misura.phone.brain.shown
import com.misura.phone.brain.toMarkdown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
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
import com.misura.phone.brain.NoteEditing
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

const val NOTE_PLACEHOLDER = "Write a note…"

/**
 * The Notes screens, shown on Home while the nav stack's top is [Screen.Notes] (the list), [Screen.Note] (one note open) or [Screen.NewNote]
 * (the editor, empty). The stack lives in Home's saved nav state, so rotation and process restore land on the same screen. Debug builds only:
 * Home passes a notebook only then. [onNav] = a new stack; [onHome] = back from the list. [query] = what the bottom field says ("Search notes").
 * [now] and [zone] group the list by day. Writing is [NoteEditing]'s (it lives with the notebook); this only draws and forwards. Never throws to the caller.
 */
@Composable
fun NotesPane(nav: Nav, onNav: (Nav) -> Unit, onHome: () -> Unit, notebook: Notebook, query: String, now: Long, refStatus: () -> RefStatus?, onShare: (String) -> Unit, modifier: Modifier = Modifier,
    zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault(), editing: NoteEditing = notebook.editing) {
    var loaded by remember { mutableStateOf(false) }
    var notes by remember { mutableStateOf<List<Note>?>(emptyList()) }
    var status by remember { mutableStateOf<RefStatus?>(null) }
    var line by remember { mutableStateOf<String?>(null) }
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
    var handledVersion by remember { mutableIntStateOf(0) }
    // Read from the store (never a copy that could be stale) at the start, each time the list comes back to the front, on resume and when the editor's controller wrote.
    LaunchedEffect(notebook, top == Screen.Notes, resumes, editing.version) {
        if (loaded && top !is Screen.Notes && handled == resumes && handledVersion == editing.version) return@LaunchedEffect
        handled = resumes; handledVersion = editing.version
        withContext(Dispatchers.IO) { notebook.all() to runCatching(refStatus).getOrNull() }.let { (all, refs) -> notes = all; status = refs; loaded = true; line = null }
    }
    val scope = rememberCoroutineScope()
    fun back() { nav.back()?.let(onNav) ?: onHome() }
    LaunchedEffect(top != Screen.Notes) { if (top != Screen.Notes) editing.notice = null }
    // Back on Notes with words that could not be saved: straight into the editor with those words (on their note, or as a new one if it is gone).
    val unsaved = editing.unsaved
    LaunchedEffect(loaded, top == Screen.Notes, unsaved) {
        if (!loaded || top != Screen.Notes || unsaved == null) return@LaunchedEffect
        val s = editing.resume(unsaved.id != null && notes?.any { it.id == unsaved.id } == true)
        onNav(nav.open(if (s.id == null) Screen.NewNote else Screen.Note(s.id)))
    }
    Column(modifier) {
        if (top is Screen.Note) {
            val note = notes?.firstOrNull { it.id == top.id }
            // The note is gone (deleted on the phone, or the list could not be read): back to the list rather than an empty editor.
            LaunchedEffect(loaded, note == null) { if (loaded && note == null) back() }
            if (note != null) NoteEditor(remember(top) { editing.begin(note) }, editing, onBack = ::back)
        } else if (top == Screen.NewNote) {
            // Typed by hand: origin "typed", no project.
            NoteEditor(remember(top) { editing.begin(null) }, editing, onBack = ::back)
        } else {
            NavLine("Home", "Notes", 0, onBack = ::back, onSteps = {}, Modifier.padding(horizontal = M.gutter - M.m), title = true)
            if (loaded) NotesList(notes, query, status?.let { referencesLine(it, now) }, line ?: editing.notice, now, zone, locale,
                onOpen = { onNav(nav.open(Screen.Note(it.id))) },
                onRemove = { n ->
                    // A failed delete throws: the line springs back, and says so.
                    if (!withContext(Dispatchers.IO) { notebook.delete(n.id) }) { line = "Not deleted. Try again."; error("not deleted") }
                    line = null; notes = withContext(Dispatchers.IO) { notebook.all() }
                },
                // One note's words as the list shows them (plain, never Markdown).
                onShare = { n -> line = shareOutcome(n.shown, onShare) })
        }
    }
}

/** Home (and any host) calls this with whether an editor is on screen: going from yes to no is the owner navigating away (the Home gesture, a notification), which saves. A screen being rebuilt (rotation) is not that. */
@Composable
fun LeaveEditorOnNavAway(editing: NoteEditing, inEditor: Boolean) {
    LaunchedEffect(inEditor) { if (!inEditor) editing.session?.let { editing.leave(it, explicit = false) } }
}

/** The list grouped by time (Today, This week, Earlier; a group with no notes shows nothing), swipe or long-press to Delete (long-press also Share), then the references line (only when the last refresh failed) as the last line. */
@Composable
fun NotesList(notes: List<Note>?, query: String, references: String?, note: String?, now: Long, zone: ZoneId, locale: Locale, onOpen: (Note) -> Unit, onRemove: suspend (Note) -> Unit, onShare: (Note) -> Unit) {
    val scope = rememberCoroutineScope()
    var menuFor by remember { mutableStateOf<String?>(null) }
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
                Box {
                    TaskLine(n.shown, maxLines = 2, action = "Delete", onRemove = { onRemove(n) }, detail = noteDetail(n, now, zone, locale),
                        onLongClick = { menuFor = n.id }, longLabel = "Share or delete",
                        moreActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction("Share") { onShare(n); true })) { onOpen(n) }
                    if (menuFor == n.id) MenuPopup(onDismiss = { menuFor = null }) {
                        MenuItem("Share") { menuFor = null; onShare(n) }
                        MenuItem("Delete") {
                            menuFor = null
                            // The same remove as the swipe; a failure is already said on the list's line (the pane sets it).
                            scope.launch { try { onRemove(n) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {} }
                        }
                    }
                }
            } }
        } }
        note?.let { Text(it, style = ST.step, color = M.text2, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(vertical = 12.dp)) }
        references?.let { Text(it, style = ST.date, modifier = Modifier.padding(vertical = 12.dp)) }
    }
}

/**
 * The full-screen editor for one note, new or open: it draws [session] and forwards. Done, "‹ Notes" and the system Back all ask [editing] to leave; Delete asks it to
 * delete. Nothing is saved from here and nothing when this screen is torn down (rotation); a problem comes back as [NoteEditing.Session.message] and keeps the words.
 * Formatting (PR B): the words show with their list glyphs and styles, never a Markdown symbol; [NoteText] holds them, the session gets them as Markdown.
 */
@Composable
fun NoteEditor(session: NoteEditing.Session, editing: NoteEditing, onBack: () -> Unit) {
    val note = remember(session.token) { NoteText(fromMarkdown(session.text)) }
    val busy = session.state != NoteEditing.State.OPEN
    val locked by rememberUpdatedState(busy)   // read by the long-lived tap handler
    LaunchedEffect(session.state) { if (session.state == NoteEditing.State.DONE && session.goBack) onBack() }
    // Every change of words or styles reaches the session as Markdown (the one save path reads it there).
    LaunchedEffect(note) { snapshotFlow { toMarkdown(note.doc()) }.collect { md -> if (md != session.text) editing.type(session, md) } }
    val length = fromMarkdown(session.text).plainLength()
    val over = session.over
    val existing = session.id != null
    fun finish() = editing.leave(session, explicit = true)
    BackHandler { finish() }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus(); keyboard?.show() } }
    var layout by remember { mutableStateOf<() -> TextLayoutResult?>({ null }) }
    val boxes = note.boxes()
    val slop = with(LocalDensity.current) { 12.dp.toPx() }
    Column(Modifier.fillMaxSize()) {
        NavLine("Notes", if (existing) "Delete" else "typed · now", 0, onBack = { finish() }, onSteps = {}, Modifier.padding(horizontal = M.gutter - M.m),
            onWords = if (existing) ({ editing.delete(session) }) else null)
        // The words fill the screen and scroll inside it; locked while a save is out.
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = M.gutter - M.m, vertical = 8.dp)) {
            if (note.state.text.isEmpty()) Text(NOTE_PLACEHOLDER, style = ST.said, color = M.text2)
            BasicTextField(note.state, readOnly = busy, inputTransformation = note.input, outputTransformation = note.output, textStyle = ST.said, cursorBrush = SolidColor(M.orange),
                onTextLayout = { get -> layout = get },
                modifier = Modifier.fillMaxWidth().focusRequester(focus)
                    // A tap on a checkbox's glyph ticks it (before the field places the cursor there).
                    .pointerInput(note) { awaitEachGesture {
                        val down = awaitFirstDown(pass = PointerEventPass.Initial)
                        val line = boxAt(layout(), note.state.text, down.position, slop) ?: return@awaitEachGesture
                        down.consume()
                        waitForUpOrCancellation(PointerEventPass.Initial)?.let { it.consume(); if (!locked) note.tick(line) }
                    } }
                    // Undo and redo are the editor's own (words and styles together); the field's own undo is never reached.
                    .onPreviewKeyEvent { e ->
                        val redo = e.isCtrlPressed && (e.key == Key.Y || e.key == Key.Z && e.isShiftPressed)
                        val undo = e.isCtrlPressed && e.key == Key.Z && !e.isShiftPressed
                        if (e.type == KeyEventType.KeyDown && !busy) { if (undo) note.undo(); if (redo) note.redo() }
                        undo || redo
                    }
                    .semantics {
                        contentDescription = "Note text"
                        customActions = boxes.map { (ls, ticked, words) -> CustomAccessibilityAction((if (ticked) "Uncheck: " else "Check: ") + words) { if (!busy) note.tick(ls); !busy } }
                    })
        }
        val say = if (over) "$length characters, over the $NOTE_MAX limit. Shorten it." else session.message
        Row(Modifier.fillMaxWidth().padding(horizontal = M.gutter - M.m), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (say != null) Text(say, style = ST.step, color = M.text2, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
            else Spacer(Modifier.weight(1f))
            if (say == null && length > COUNT_FROM) Text("$length / $NOTE_MAX", style = ST.date, modifier = Modifier.padding(start = 12.dp))
        }
        // Rides on the keyboard (Home's column insets): the format buttons, then Done.
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = M.gutter - M.m), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FormatButton("Bold", "B", note.on(Mark.BOLD), ST.step.copy(fontWeight = FontWeight.Bold)) { if (!busy) note.toggle(Mark.BOLD) }
            if (NOTE_ITALIC) FormatButton("Italic", "I", note.on(Mark.ITALIC), ST.step.copy(fontStyle = FontStyle.Italic)) { if (!busy) note.toggle(Mark.ITALIC) }
            FormatButton("Bullet list", "•", null, ST.step) { if (!busy) note.list(LineKind.BULLET) }
            FormatButton("Checkbox list", "☐", null, ST.step) { if (!busy) note.list(LineKind.BOX) }
            Spacer(Modifier.weight(1f))
            MButton("Done", Kind.Commit, enabled = !over && !busy, compact = true) { finish() }
        }
    }
}

/** One round format button (the pencil's component); [on] = a toggle's state (filled when on, TalkBack "on" / "off"), null = an action. */
@Composable
private fun FormatButton(label: String, glyph: String, on: Boolean?, style: androidx.compose.ui.text.TextStyle, onClick: () -> Unit) =
    com.misura.phone.cards.FieldButton(label, on = on, onClick = onClick) { Text(glyph, style = style, color = if (on == true) M.ink else M.text) }

/** The checkbox line whose glyph is at [at] (with [slop] to its left for a finger, never into the words), as its start; null = not on a box. */
private fun boxAt(layout: TextLayoutResult?, text: CharSequence, at: Offset, slop: Float): Int? {
    layout ?: return null
    if (text.isEmpty()) return null
    val offset = layout.getOffsetForPosition(at).coerceIn(0, text.length)
    val ls = if (offset <= 0) 0 else text.lastIndexOf('\n', offset - 1) + 1
    val kind = lineKind(text.subSequence(ls, text.indexOf('\n', ls).let { if (it < 0) text.length else it }))
    if (kind != LineKind.BOX && kind != LineKind.TICKED) return null
    if (layout.getLineForVerticalPosition(at.y) != layout.getLineForOffset(ls)) return null
    val box = layout.getBoundingBox(ls)
    return ls.takeIf { at.x >= box.left - slop && at.x <= box.right }
}

/** The quiet "N / 400" shows only past this many characters. */
private const val COUNT_FROM = 300

package com.misura.phone

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import com.misura.phone.screen.Atmosphere
import com.misura.phone.screen.AppSheet
import com.misura.phone.screen.AppSheetState
import com.misura.phone.screen.appSheetGesture
import com.misura.phone.screen.launchSheetEntry
import com.misura.phone.screen.rememberAppSheetState
import com.misura.phone.screen.sheetRows
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import com.misura.phone.screen.sheetImePadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.key
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.drop
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.geometry.Offset
import com.misura.core.agent.Step
import com.misura.core.agent.shownSteps
import com.misura.core.exec.Controller
import com.misura.core.exec.TaskStore
import com.misura.core.task.Task
import com.misura.core.task.TaskState
import com.misura.phone.cards.Card
import com.misura.phone.cards.cardFor
import com.misura.phone.screen.ApproveCard
import kotlinx.coroutines.CoroutineScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.misura.core.agent.Agent
import com.misura.core.shortcut.pkg
import com.misura.core.agent.Nav
import com.misura.core.agent.ItemFact
import com.misura.core.agent.Looking
import com.misura.core.agent.PlaceFact
import com.misura.core.agent.itemFacts
import com.misura.core.agent.looking
import com.misura.core.agent.Say
import com.misura.core.agent.MessageCard
import com.misura.core.agent.Screen
import com.misura.core.agent.Session
import com.misura.core.agent.SessionStatus
import com.misura.core.agent.SessionStore
import com.misura.core.agent.Turn
import com.misura.core.agent.backLabel
import com.misura.core.agent.homeLine
import com.misura.core.agent.placeFacts
import com.misura.core.agent.stale
import com.misura.phone.cards.Field
import com.misura.phone.cards.Kind
import com.misura.phone.cards.M
import com.misura.phone.cards.MButton
import com.misura.phone.cards.MisuraSurface
import com.misura.phone.cards.ST
import com.misura.phone.cards.u
import com.misura.phone.screen.AnswerText
import com.misura.phone.screen.DecisionScreen
import com.misura.phone.screen.ItemScreen
import com.misura.phone.screen.Docked
import com.misura.phone.screen.Echo
import com.misura.phone.screen.NavLine
import com.misura.phone.screen.Past
import com.misura.phone.screen.PhotoLoader
import com.misura.phone.screen.PlaceDetail
import com.misura.phone.screen.ProblemCard
import com.misura.phone.screen.QuestionCard
import com.misura.phone.screen.Steps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.misura.core.widget.app
import com.misura.core.widget.hide
import com.misura.core.widget.markDone
import com.misura.core.widget.urgency
import com.misura.phone.widget.minutes
import java.text.DateFormat
import java.util.Date

const val ASK_FIELD = "What should we do?"
/** After a spoken "go", how long Undo stays before the messages leave. Shared with a spoken yes over the headset. */
const val UNDO_MS = com.misura.core.voice.UNDO_MS
/** Places content older than this renders as name + why only (Places terms). */
const val PLACES_MAX_AGE_MS = 30L * 24 * 3_600_000

/** A request to open one task (from a notification); [nonce] makes the same id open again. */
data class OpenRequest(val sessionId: String, val nonce: Long)

/** One open task as the screen needs it, worked out from the last read ([OpenRaw]) and the clock. */
/** [turn] = how many things you said in this task; the screen shows only that turn's steps. */
/** [steps] = the session's steps as shown (sends follow their tasks); [tasks] = the send tasks those steps and the card point at. */
private data class Open(
    val s: Session, val asked: String, val echo: String, val facts: Map<String, PlaceFact>, val stale: Boolean, val turn: Int, val items: Map<String, ItemFact> = emptyMap(),
    val steps: List<Step> = s.steps, val tasks: Map<String, Task> = emptyMap(), val checking: Set<String> = emptySet(),
    /** Everything said in this task so far, oldest first; the last one is the exchange in front. */
    val thread: List<com.misura.core.agent.Exchange> = emptyList(),
)

/** What the screen needs to show and send a drafted message. Sends run on [scope] (app lifetime): a send outlives the screen. */
class Sends(val tasks: TaskStore, val controller: Controller, val scope: CoroutineScope)

/** [line] = the task as the Earlier list shows it; [name] + [kind] = how home shows it while it is open; [fresh] = from the last day. */
private data class Row(val id: String, val line: String, val kind: com.misura.core.agent.HomeKind = com.misura.core.agent.HomeKind.DONE, val name: String = line, val fresh: Boolean = true)
private val Row.visibleOnHome get() = fresh && kind != com.misura.core.agent.HomeKind.DONE
/** One task as Home last read it: the stored inputs only. [dismissed] = swiped off Home here, ahead of the store's answer. */
private data class HomeRaw(val s: Session, val asked: String, val kind: com.misura.core.agent.HomeKind, val sent: Set<String>, val dismissed: Boolean = false)
private fun HomeRaw.row(now: Long) = Row(s.id, homeLine(s, asked, stale = now - s.createdAt > PLACES_MAX_AGE_MS, sent = sent), kind,
    com.misura.core.agent.homeName(s, asked), !dismissed && com.misura.core.agent.onHome(s, now, kind))
/** The open task as last read, histories parsed once per read; [present] adds what depends on the clock and the controller. */
private data class OpenRaw(val s: Session, val asked: String, val echo: String, val facts: Map<String, PlaceFact>, val turn: Int, val items: Map<String, ItemFact>,
    val tasks: Map<String, Task>, val thread: List<com.misura.core.agent.Exchange>, val ids: Set<String>)
private fun OpenRaw.present(stale: Boolean, checking: Set<String>) = Open(s, asked, echo, com.misura.core.agent.reasonedFacts(facts, s.places).let { r -> if (stale) r.mapValues { it.value.stale() } else r }, stale, turn, items,
    shownSteps(s.steps, s.message, { tasks[it] }, { it in checking }), tasks, checking,
    // Old answers can carry old hours (Places terms): past 30 days the thread keeps your words only.
    if (stale) thread.map { it.copy(answer = null) } else thread)
/** At least this long between two of Home's store reads, so a busy agent's stream of writes costs at most ~2 reads a second. */
private const val READ_GAP_MS = 300L
/** How many tasks the Earlier list shows; open ones further back are added to it. */
private const val EARLIER_ROWS = 30

internal val NavSaver = Saver<Nav, String>(
    save = { n -> (listOf("${n.index}") + n.stack.map { when (it) { Screen.Root -> "r"; Screen.FullMap -> "m"; Screen.History -> "h"; Screen.Answer -> "a"; Screen.Notes -> "n"; is Screen.Note -> "n:${it.id}"; Screen.NewNote -> "nn"; is Screen.Detail -> "d:${it.placeId}" } }).joinToString("|") },
    restore = { s -> s.split("|").let { p -> Nav(p.drop(1).map { when { it == "m" -> Screen.FullMap; it == "h" -> Screen.History; it == "a" -> Screen.Answer; it == "n" -> Screen.Notes; it == "nn" -> Screen.NewNote; it.startsWith("n:") -> Screen.Note(it.drop(2)); it.startsWith("d:") -> Screen.Detail(it.drop(2)); else -> Screen.Root } }, p[0].toInt()) } },
)

/**
 * Home and the open task (design-system §6). Screen talks (echo, steps, answers), cards ask (places, questions, problems).
 * The text field stands in for the side key until the day-one key check (§7).
 */
@Composable
fun HomeScreen(agent: Agent, sessions: SessionStore, photos: PhotoLoader?, openRequest: OpenRequest?, sends: Sends? = null, homeTap: Long = 0, voice: com.misura.phone.voice.Voice? = null,
    apps: List<Pair<String, String>> = emptyList(), onOpenItem: ((ItemFact) -> Unit)? = null, appsProvider: () -> List<Pair<String, String>> = { apps }, onOpenSettings: (() -> Unit)? = null,
    shortcutStore: com.misura.phone.shortcut.ShortcutStore? = null, shortcutKeeper: com.misura.phone.shortcut.ShortcutKeeper? = null,
    /** Opens a shortcut's direct target (MisuraGraph.openTarget); false = it did not open. Never throws. */
    openTarget: suspend (com.misura.core.shortcut.Target) -> Boolean = { false },
    /** The app list's Home items ("+ Home", "Add to Home"); null = none. */
    sheetHome: com.misura.phone.screen.SheetHome? = null,
    /** Debug builds only: the owner's notebook (Home's "Notes ›" link and the Notes screens) and the reference files' status for its last line; null = no Notes. */
    notebook: com.misura.phone.brain.Notebook? = null, referenceStatus: () -> com.misura.phone.brain.RefStatus? = { null },
    /** Home's navigation counter; the activity passes its own so an arriving intent bumps it synchronously. Null = Home keeps one. */
    navEpoch: java.util.concurrent.atomic.AtomicInteger? = null,
    /** Emits whenever the stored sessions, turns or tasks change (Room's invalidation flow; its first emission is the initial load).
     *  Home reads the store on these, not on a timer. Null = no such signal (fakes in tests, previews): Home reads every 250 ms as before. */
    changes: kotlinx.coroutines.flow.Flow<*>? = null,
    /** The next-up tile's calendar reader, the packages its rules care about that are installed, the calendar's event view, and the swiped-off events; null = the real ones. */
    nextUpCalendar: com.misura.phone.nextup.NextUpCalendar? = null, installedApps: (() -> Set<String>)? = null, openEvent: ((Long) -> Unit)? = null,
    nextUpHidden: com.misura.phone.nextup.NextUpHidden? = null,
    /** The kept trip facts (platform, coach, seat, delay) for the tile; null = none, the tile as without facts. */
    tripFacts: com.misura.phone.store.RoomTripFactStore? = null,
    /** Home's habit widgets (18 Dec); null = none (tests, previews). */
    widgets: com.misura.phone.widget.Widgets? = null, openApp: (String) -> Unit = {}) {
    // Every shortcut mutation goes through the keeper; a Home built with only a store (tests, previews) gets one with no pin work.
    val keeper = shortcutKeeper ?: remember(shortcutStore) { shortcutStore?.let { com.misura.phone.shortcut.ShortcutKeeper(it, pins = null) } }
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    var nav by rememberSaveable(stateSaver = NavSaver) { mutableStateOf(Nav()) }
    // What the last read found, before anything that depends on the clock; [rows] and [open] are worked out from these and [now].
    var homeRaw by remember { mutableStateOf<List<HomeRaw>>(emptyList()) }
    var openRaw by remember { mutableStateOf<OpenRaw?>(null) }
    // The open task's sends the controller is still checking (sampled, not stored).
    var checking by remember { mutableStateOf<Set<String>>(emptySet()) }
    // Kept shortcuts, read in the same deferred poll as [rows], so a change never reflows Home under a sheet drag. The first frame
    // reads them at once (a small preferences file): a rebuilt Home shows its shortcuts, not "What should we do?" until the task read ends.
    var shortcuts by remember { mutableStateOf(runCatching { shortcutStore?.all() }.getOrNull().orEmpty()) }
    // A tapped shortcut is starting its task: a second tap before the task screen opens starts nothing.
    var startingShortcut by remember { mutableStateOf(false) }
    // Bumped by every submission and every change of what is in front: a shortcut whose open fails late falls back to its saved
    // words only if nothing newer happened while it waited (Codex final P2: a hidden-display handoff can suspend the open).
    val navEpoch = navEpoch ?: remember { java.util.concurrent.atomic.AtomicInteger() }
    // A direct open returns while Home may still be resumed: a second tap inside the double-tap window after a successful open opens nothing.
    var directUntil by remember { mutableLongStateOf(0L) }
    // The shortcut line that shows an inline failure (id to its text), and the one whose long-press menu is open.
    var lineNote by remember { mutableStateOf<Pair<String, String>?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    // The shortcut line that is a text field right now (rename). It is gone with Home, with a pause, or when the keyboard goes.
    var renameId by remember { mutableStateOf<String?>(null) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // Rows follow the clock (a day on Home, an hour for a failed look-up, 30 days for Places content) without reading again.
    val rows by remember { derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) { homeRaw.map { it.row(now) } } }
    val openStale by remember { derivedStateOf { openRaw?.let { now - it.s.createdAt > PLACES_MAX_AGE_MS } == true } }
    val open = remember(openRaw, openStale, checking) { openRaw?.present(openStale, checking) }
    var text by rememberSaveable { mutableStateOf("") }
    var focused by remember { mutableStateOf(false) }
    // The card you were looking at when you started typing, and its task; both survive recreation.
    var targetId by rememberSaveable { mutableStateOf<String?>(null) }
    var targetSession by rememberSaveable { mutableStateOf<String?>(null) }
    var cleared by rememberSaveable { mutableStateOf(false) }
    var detailRevision by rememberSaveable { mutableStateOf(-1) }
    var pressed by remember { mutableStateOf(false) }
    // Tapped Send, waiting for the controller to move the task: blocks a second tap before the state shows it.
    var tapped by remember { mutableStateOf<String?>(null) }
    // Said "go" on the card in front: it is armed for a few seconds (Undo) before the sends start. Null = nothing armed.
    var armed by remember { mutableStateOf<Any?>(null) }
    // What a spoken "go" does right now: set while a card of routine messages is in front and waits; null otherwise.
    // [key] = exactly which card that is (its tasks and the digest of each message). A go counts only for the card that was
    // in front when the talk button went down AND is still in front, unchanged, when the words arrive (Codex P1).
    val go = remember { object { var now: (() -> Unit)? = null; var key: Any? = null } }
    // What was said with a go that was armed: if the go can't send after Undo (the session moved on), the words go to Misura instead.
    var armedWords by remember { mutableStateOf("") }; var armedIn by remember { mutableStateOf<String?>(null) }
    var listening by remember { mutableStateOf(false) }
    // The list of all tasks, finished ones included: one tap away from home, never on it.
    var earlier by rememberSaveable { mutableStateOf(false) }
    // Debug builds: the Notes screens sit on Home's nav stack while no task is open (reads state, so closures see it fresh).
    fun notesOpen() = notebook != null && openId == null && (nav.top is Screen.Notes || nav.top is Screen.Note || nav.top == Screen.NewNote)
    // The editor saves on Back itself (its own handler), so Home's does not pop the stack under it.
    fun notesEditing() = notesOpen() && nav.top != Screen.Notes
    // What the bottom field says on the Notes list ("Search notes").
    var notesQuery by rememberSaveable { mutableStateOf("") }
    val fieldFocus = remember { FocusRequester() }
    // Change on a pick card (session id to the card's gate): the next words typed in that conversation are a change to that card.
    var changing by remember { mutableStateOf<Pair<String, String>?>(null) }
    // The input row's height: the bottom card slot leaves it this much room (measured after the slot in the column).
    var inputPx by remember { mutableIntStateOf(0) }
    val parentScope = rememberCoroutineScope()
    val scope = remember(parentScope) { com.misura.phone.store.storageChildScope(parentScope) }
    val nativeKeyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    val sheet = rememberAppSheetState()
    val plainHome = openId == null && !earlier && !notesOpen()
    val notesOn = notesOpen()
    // Writing a note by hand is the notebook's own controller (it outlives screens). Home tells it when the owner navigates away from the editor, and keeps
    // what must survive process death (the open session, words that could not be saved) in its saved state.
    val noteEditing = notebook?.editing
    if (noteEditing != null) {
        var editingSaved by rememberSaveable { mutableStateOf("") }
        remember(noteEditing) { noteEditing.restore(editingSaved) }
        LaunchedEffect(noteEditing.stamp) { editingSaved = noteEditing.snapshot() }
        com.misura.phone.screen.LeaveEditorOnNavAway(noteEditing, notesOn && notesEditing())
    }
    LaunchedEffect(notesOn) { if (!notesOn) notesQuery = "" }
    val view = LocalView.current
    val requestIme = remember(view, nativeKeyboard, fieldFocus, focus) {
        com.misura.phone.screen.RequestKeyboard(view, nativeKeyboard,
            { openId == null && !earlier && !notesOpen() && !sheet.engaged && !listening },
            { fieldFocus.requestFocus() }, { focus.clearFocus() })
    }
    val animateRequest = plainHome && !sheet.engaged && !listening
    val keyboard = if (animateRequest) requestIme else nativeKeyboard
    androidx.compose.runtime.DisposableEffect(requestIme) { onDispose { requestIme.focusLost(); requestIme.cancel() } }
    LaunchedEffect(animateRequest, focused, sheet.engaged) {
        if (!animateRequest) requestIme.cancel(transfer = sheet.engaged)
        else if (focused) requestIme.show() else requestIme.focusLost()
    }
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val imeOnScreen by remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val requestKeyboard = plainHome && (focused || imeOnScreen) && !sheet.engaged && !listening && renameId == null
    LaunchedEffect(plainHome) { if (!plainHome) { renameId = null; menuFor = null } } // a menu left open never comes back stale (Codex re-check)
    LaunchedEffect(renameId) {
        if (renameId != null) {
            // Same as the bottom field: the keyboard going away (Back) ends the rename without saving.
            snapshotFlow { ime.getBottom(density) > 0 }.first { it }
            snapshotFlow { ime.getBottom(density) == 0 }.first { it }
            renameId = null
        }
    }
    LaunchedEffect(focused, sheet.engaged) {
        if (focused && !sheet.engaged) {
            // Wait for opening before treating zero insets as dismissal; the sheet keeps its own focus owner.
            snapshotFlow { ime.getBottom(density) > 0 }.first { it }
            snapshotFlow { ime.getBottom(density) == 0 && !listening }.first { it }
            focus.clearFocus()
        }
    }
    var currentApps by remember { mutableStateOf(apps) }
    val currentAppsProvider by rememberUpdatedState(appsProvider)
    val markPx = with(LocalDensity.current) { 20.dp.roundToPx() }
    androidx.lifecycle.compose.LifecycleResumeEffect(sheet, apps, markPx) {
        val load = scope.launch {
            val loaded = withContext(Dispatchers.IO) { currentAppsProvider() }
            sheet.refreshStored()
            currentApps = loaded
            val firstApps = sheetRows(loaded, sheet.pins, sheet.counts, "").entries
                .distinctBy { it.pkg }.take(40)
            withContext(Dispatchers.IO) {
                firstApps.forEach { com.misura.phone.screen.appMark(context, it.pkg, markPx) }
            }
        }
        onPauseOrDispose { load.cancel() }
    }
    fun openFirstApp() {
        if (listening || sheet.typed.isBlank()) return
        val first = sheetRows(currentApps, sheet.pins, sheet.counts, sheet.typed).entries.firstOrNull()
        // Enter opens the first row; when Misura settings is the only one, that is it (Codex P2).
        if (first != null) launchSheetEntry(context, sheet, first, openApp)
        else if (onOpenSettings != null && com.misura.phone.screen.sheetMatches("Misura settings", sheet.typed)) { sheet.close(); onOpenSettings() }
    }
    LaunchedEffect(plainHome, homeTap, openRequest) { if (sheet.engaged || sheet.searching) sheet.close() }

    LaunchedEffect(openRequest) { openRequest?.let { navEpoch.incrementAndGet(); openId = it.sessionId; nav = Nav() } }
    // Every navigation also bumps it synchronously where it happens (taps, back, Home); this catches any other change of what is in front.
    LaunchedEffect(openId, earlier) { navEpoch.incrementAndGet() }
    // Home reads the store when it changes, not on a timer (2 Dec): Room's invalidation of sessions/turns/tasks, a kept-shortcut
    // write, or Home coming to the front. Only while resumed; a resume or a new openId reads at once. One reader: at most one read
    // in flight, at least READ_GAP_MS between reads, and a change that lands during a read is read right after (never dropped).
    // The clock ticks once a second without reading; anything that depends on the time is worked out from the last read.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    // The next-up tile (8 Dec): read from the calendar while Home is resumed, on the minute and whenever the calendar changes; nothing is read in the background.
    val appContext = androidx.compose.ui.platform.LocalContext.current
    val calendar = nextUpCalendar ?: remember { com.misura.phone.nextup.NextUpCalendar(appContext) }
    val hiddenStore = nextUpHidden ?: remember { com.misura.phone.nextup.NextUpHidden(appContext) }
    val installedNow = installedApps ?: remember { { setOf(NEXT_UP_DB).filter { com.misura.phone.shortcut.ShortcutLauncher(appContext).installed(it) }.toSet() } }
    val lifeState by lifecycle.currentStateFlow.collectAsState()
    val resumed = lifeState.isAtLeast(Lifecycle.State.RESUMED)
    var calendarTick by remember { mutableIntStateOf(0) }
    var hiddenTick by remember { mutableIntStateOf(0) }
    DisposableEffect(resumed, calendar) {
        val stop = if (resumed) calendar.observe { calendarTick++ } else ({})
        onDispose(stop)
    }
    val factsTick by remember(tripFacts) { tripFacts?.changes ?: kotlinx.coroutines.flow.MutableStateFlow(0) }.collectAsState()
    val nextUp by produceState<com.misura.core.nextup.NextUp?>(null, now / 60_000, calendarTick, hiddenTick, factsTick, resumed, calendar) {
        if (!resumed) return@produceState
        value = if (!hiddenStore.on) null else withContext(Dispatchers.IO) {
            val hiddenKeys = hiddenStore.all()
            val events = calendar.events(now).filterNot { com.misura.phone.nextup.NextUpHidden.key(it.id, it.begin) in hiddenKeys }
            // Trip facts (16 Dec) are kept as the trip app's notifications arrive (TripFactReader); here they are only read.
            val facts = tripFacts?.let { runCatching { it.read(now) }.getOrNull() }.orEmpty()
            com.misura.core.nextup.nextUp(events, now, installedNow(), java.time.ZoneId.systemDefault(), facts)
        }
    }
    // Habit widgets (18 Dec): read on the minute, on every store write and on new evidence (a media state change, a cover), while resumed.
    // Reading records today's done once the minutes are reached, so the tile ticks without a tap.
    val widgetTick by remember(widgets) { widgets?.store?.changes ?: kotlinx.coroutines.flow.MutableStateFlow(0) }.collectAsState()
    val evidenceTick by remember(widgets) { widgets?.evidence ?: kotlinx.coroutines.flow.MutableStateFlow(0) }.collectAsState()
    LaunchedEffect(resumed, widgets) { if (resumed) widgets?.watcher?.refresh() }
    val habits by produceState(emptyList<com.misura.phone.widget.HabitNow>(), now / 60_000, widgetTick, evidenceTick, resumed, widgets) {
        if (!resumed || widgets == null) return@produceState
        value = runCatching { widgets.current(System.currentTimeMillis(), java.time.ZoneId.systemDefault()) }.getOrDefault(value)
    }
    // Apps' own widgets (the gym tile's workout) are listened to only while Home is in front, for the habits it has.
    LaunchedEffect(resumed, widgets, widgetTick) { widgets?.visible(resumed) }
    DisposableEffect(widgets) { onDispose { widgets?.hidden() } }
    LaunchedEffect(openId, lifecycle) {
        var lastPlaces: List<String>? = null
        val id = openId
        if (id == null) openRaw = null
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            now = System.currentTimeMillis()
            val wake = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.CONFLATED)
            // Kept shortcuts: their store bumps a counter on every write (its current value is covered by the first read).
            if (id == null && shortcutStore != null) launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                shortcutStore.changes.drop(1).collect { wake.trySend("shortcut") }
            }
            // Room's flow starts with one emission: that is the read on resume. Without it, every 250 ms as before.
            launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                var first = true
                (changes ?: kotlinx.coroutines.flow.flow { while (true) { emit(Unit); delay(250) } })
                    .collect { wake.trySend(if (first) "resume" else if (changes == null) "timer" else "room"); first = false }
            }
            // The clock: once a second, no store reads; it stands still while the sheet moves (its recomposition would land mid-drag).
            // Plain Home shows minutes only: there it changes only when the minute does (3 Dec: a change each second redrew an otherwise
            // resting Home). An open task, Notes or Earlier still gets every second; checking costs nothing when nothing changes.
            launch { while (true) {
                delay(1_000)
                while (sheet.moving) delay(100)
                val t = System.currentTimeMillis()
                if (id != null || notesOpen() || earlier || t / 60_000 != now / 60_000) now = t
            } }
            // Whether a send is still being checked lives in the controller, not the store: a cheap look at it, no store reads.
            if (id != null) launch {
                while (true) {
                    delay(250)
                    val raw = openRaw?.takeIf { it.s.id == id } ?: continue
                    if (pressed || sheet.moving) continue
                    val c = raw.ids.filter { sends?.controller?.isChecking(it) == true }.toSet()
                    if (c != checking) checking = c
                }
            }
            while (true) {
                val trigger = wake.receive()
                val timed = com.misura.phone.store.TIMING
                val readStart = if (timed) android.os.SystemClock.uptimeMillis() else 0L
                if (id == null) {
                    if (timed) com.misura.phone.store.CipherTiming.take()
                    var turnReads = 0
                    var turnMs = 0L
                    // Open tasks are looked for far past what Earlier lists, so a draft never drops out of sight behind 30 newer tasks (Codex P1).
                    // ponytail: 200 tasks back; past that an open task is only reachable from its notification.
                    val recentList = sessions.recent(com.misura.core.agent.CONFIRM_LOOKBACK)
                    val recentMs = if (timed) android.os.SystemClock.uptimeMillis() - readStart else 0L
                    val read = recentList.mapIndexedNotNull { i, s ->
                        val draft = s.message?.let { a -> com.misura.core.agent.cardState(a.all.map { sends?.tasks?.load(it)?.state }) }
                        val kind = com.misura.core.agent.homeKind(s, draft)
                        if (i >= EARLIER_ROWS && kind == com.misura.core.agent.HomeKind.DONE && s.dismissedAt == null) return@mapIndexedNotNull null
                        val sent = (s.steps.mapNotNull { it.taskId } + s.message?.all.orEmpty()).toSet().filter { sends?.tasks?.load(it)?.state in SENT }.toSet()
                        turnReads++
                        val t0 = if (timed) android.os.SystemClock.uptimeMillis() else 0L
                        val asked = sessions.firstText(s.id) ?: "Earlier task"
                        if (timed) turnMs += android.os.SystemClock.uptimeMillis() - t0
                        HomeRaw(s, asked, kind, sent)
                    }
                    // An unreadable list reads as empty in the store; anything else it throws keeps what Home already shows.
                    val kept = if (shortcutStore == null) null
                        else try { withContext(Dispatchers.IO) { shortcutStore.all() } } catch (_: com.misura.phone.store.StorageUnavailableException) { shortcuts }
                    // Debug timing (counts only): one Home read, what woke it, and since process start for the first ones.
                    if (timed) com.misura.phone.hidden.hiddenTiming("home-poll kind=home trigger=$trigger ms=${android.os.SystemClock.uptimeMillis() - readStart} rows=${read.size} turnReads=$turnReads turnMs=$turnMs recentMs=$recentMs recentN=${recentList.size} ${com.misura.phone.store.CipherTiming.take()} ${com.misura.phone.store.MemoStats.take()} sinceStart=${android.os.SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis()}")
                    // Never reflow Home under a sheet drag or settle: what was read waits for the sheet to rest, then shows (no new write needed).
                    while (sheet.moving) delay(100)
                    if (openId != id) continue
                    homeRaw = read
                    if (kept != null) shortcuts = kept
                } else {
                    val s = sessions.load(id)
                    if (s != null) {
                        val turns = sessions.turns(id)
                        val ids = (s.steps.mapNotNull { it.taskId } + s.message?.all.orEmpty()).toSet()
                        val tasks = sends?.let { x -> ids.mapNotNull { x.tasks.load(it) }.associateBy { it.id } }.orEmpty()
                        val raw = OpenRaw(s, firstText(turns) ?: "Earlier task", lastText(turns) ?: "", placeFacts(turns), com.misura.core.agent.turnNumber(turns),
                            itemFacts(turns), tasks, com.misura.core.agent.thread(turns), ids)
                        if (timed) com.misura.phone.hidden.hiddenTiming("home-poll kind=open trigger=$trigger ms=${android.os.SystemClock.uptimeMillis() - readStart} turns=${turns.size} tasks=${tasks.size}")
                        // Frozen while a finger is on a card or the sheet moves (§9.2): what was read waits, then shows.
                        while (sheet.moving) delay(100)
                        snapshotFlow { pressed }.first { !it }
                        if (openId != id) continue
                        // New places came in: back to the carousel's first card.
                        val shown = s.places?.placeIds ?: s.items?.itemIds
                        if (shown != lastPlaces && lastPlaces != null) nav = nav.reset()
                        lastPlaces = shown
                        checking = ids.filter { sends?.controller?.isChecking(it) == true }.toSet()
                        openRaw = raw
                    }
                }
                // Bounded reads under a burst of writes (an agent at work writes turns all the time); a change during the gap waits in [wake].
                delay(READ_GAP_MS)
            }
        }
    }

    fun goHome() { navEpoch.incrementAndGet(); openId = null; nav = Nav(); targetId = null; targetSession = null; cleared = false; earlier = false }
    // A new task: typed or spoken words (OWNER), or a kept shortcut's saved request (SHORTCUT: same path, full tools, but not the owner's words now).
    suspend fun startTask(t: String, origin: com.misura.core.agent.TurnOrigin) { val new = agent.start(t, origin); openId = new; nav = Nav(); targetId = null; targetSession = null; cleared = false }
    // A shortcut's saved words start a task; it comes to the front only if nothing newer was asked or opened while it was being
    // made (Agent.start suspends on its session save). Otherwise it is a normal task in the list, behind what the owner chose.
    suspend fun startShortcutTask(t: String, epoch: Int) {
        val new = agent.start(t, com.misura.core.agent.TurnOrigin.SHORTCUT)
        if (navEpoch.get() == epoch && openId == null && !earlier && !notesOpen()) { openId = new; nav = Nav(); targetId = null; targetSession = null; cleared = false }
    }
    // The tile's button only opens: the link, else the app that can show it, else (or when neither opens) the calendar's own view of the event.
    fun viewEvent(id: Long) = (openEvent ?: { e -> runCatching {
        appContext.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.content.ContentUris.withAppendedId(android.provider.CalendarContract.Events.CONTENT_URI, e))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } })(id)
    fun openNextUp(n: com.misura.core.nextup.NextUp) {
        if (startingShortcut || android.os.SystemClock.uptimeMillis() < directUntil || sheet.moving || sheet.engaged || sheet.searching || openId != null) return
        startingShortcut = true
        scope.launch {
            try {
                when (val o = n.open) {
                    is com.misura.core.nextup.NextOpen.Event -> viewEvent(o.id)
                    is com.misura.core.nextup.NextOpen.Link -> {
                        suspend fun tryOpen(t: com.misura.core.shortcut.Target) =
                            try { withContext(Dispatchers.IO) { openTarget(t) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
                        val opened = tryOpen(o.target) || (n.fallbackPkg?.let { tryOpen(com.misura.core.shortcut.Target.App(it)) } ?: false)
                        if (opened) directUntil = android.os.SystemClock.uptimeMillis() + android.view.ViewConfiguration.getDoubleTapTimeout()
                        else viewEvent(n.eventId) // last resort: a tap never does nothing
                    }
                }
            } finally { startingShortcut = false }
        }
    }
    // A habit's Play (or its line) only opens: its target, else its app.
    fun openHabit(target: com.misura.core.shortcut.Target) {
        if (startingShortcut || android.os.SystemClock.uptimeMillis() < directUntil || sheet.moving || sheet.engaged || sheet.searching || openId != null) return
        startingShortcut = true
        scope.launch {
            try {
                suspend fun tryOpen(t: com.misura.core.shortcut.Target) =
                    try { withContext(Dispatchers.IO) { openTarget(t) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
                val opened = tryOpen(target) || (target.pkg?.let { tryOpen(com.misura.core.shortcut.Target.App(it)) } ?: false)
                if (opened) directUntil = android.os.SystemClock.uptimeMillis() + android.view.ViewConfiguration.getDoubleTapTimeout()
            } finally { startingShortcut = false }
        }
    }
    val habitActions = widgets?.let { w ->
        val zone = java.time.ZoneId.systemDefault()
        com.misura.phone.widget.HabitActions(
            open = { h -> openHabit(h.record.spec.target) },
            hide = { h -> w.store.update(h.record.id) { it.hide(System.currentTimeMillis(), zone, h.event) } },
            rename = { h, title -> w.store.update(h.record.id) { it.copy(spec = it.spec.copy(title = title)) } },
            size = { h, size -> w.store.update(h.record.id) { it.copy(spec = it.spec.copy(size = size)) } },
            markDone = { h -> w.store.update(h.record.id) { it.markDone(System.currentTimeMillis(), zone, h.minutes) } },
            remove = { h -> w.remove(h.record.id) },
        )
    }
    fun startShortcut(sc: com.misura.core.shortcut.Shortcut) {
        if (startingShortcut || android.os.SystemClock.uptimeMillis() < directUntil || sheet.moving || sheet.engaged || sheet.searching || openId != null) return
        startingShortcut = true; lineNote = null
        val epoch = navEpoch.get()
        scope.launch {
            try {
                val target = sc.target
                if (target != null) {
                    val opened = try { withContext(Dispatchers.IO) { openTarget(target) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { false }
                    // Something newer was asked or opened while the open waited: the late answer starts nothing and notes nothing.
                    val current = navEpoch.get() == epoch && openId == null && !earlier && !notesOpen()
                    if (opened) directUntil = android.os.SystemClock.uptimeMillis() + android.view.ViewConfiguration.getDoubleTapTimeout()
                    else if (!current) return@launch
                    // A target that will not open falls back to the saved words when there are some; otherwise the line says so and stays.
                    else if (sc.prompt == null) { lineNote = sc.id to "Couldn't open. Try again."; return@launch }
                    if (!opened) startShortcutTask(sc.prompt!!, epoch)
                } else startShortcutTask(sc.prompt!!, epoch)
                try { withContext(Dispatchers.IO) { shortcutStore?.used(sc.id, System.currentTimeMillis()) } }
                catch (_: com.misura.phone.store.StorageUnavailableException) {} // it ran; only its last-used time is lost
            } finally { startingShortcut = false }
        }
    }
    // Lines on Home (tasks that need you, kept shortcuts): no headline, a quieter texture, no first-use hint, and the field asks.
    val homeHasLines = rows.any { it.visibleOnHome } || shortcuts.isNotEmpty()
    LaunchedEffect(homeTap) { if (homeTap != 0L) goHome() }
    // A task whose message went out is finished: nothing on it needs you (design-system §8 "done, then folds into home").
    val finished = open?.takeIf { it.s.id == openId }?.let { o -> com.misura.core.agent.taskDone(o.s) { o.tasks[it]?.state in SENT } } == true
    // It folds when you leave (screen off, another app), never on a timer that could pull it away while you read.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (finished) goHome() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        renameId = null
        if (focused && openId == null && !earlier && !notesOpen() && !sheet.engaged && !listening) {
            requestIme.focusLost(); requestIme.cancel(); focus.clearFocus()
        }
    }
    BackHandler(enabled = openId != null || earlier || (notesOpen() && !notesEditing())) { navEpoch.incrementAndGet(); if (openId == null) { if (earlier) earlier = false else nav = nav.back() ?: Nav() } else nav = nav.back() ?: run { goHome(); nav } }
    BackHandler(enabled = animateRequest && focused) { requestIme.hide() }
    BackHandler(enabled = renameId != null) { renameId = null; nativeKeyboard?.hide() }

    val atmosphere = atmosphereOf(plainHome, earlier || notesOn, requestKeyboard, listening, homeHasLines, open?.takeIf { it.s.id == openId }, nav, openId != null)
    // Last touch anywhere on Home (seen first, never consumed): the texture moves for a while after it, then rests.
    val touchedAt = remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    androidx.compose.runtime.CompositionLocalProvider(com.misura.phone.screen.LocalTouchedAt provides { touchedAt.longValue }) {
    MisuraSurface {
        Box(Modifier.fillMaxSize().semantics { this[HomeAtmosphereKind] = atmosphere }.pointerInput(Unit) {
            awaitPointerEventScope { while (true) { awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); touchedAt.longValue = android.os.SystemClock.uptimeMillis() } }
        }.pointerInput(requestKeyboard) {
            if (requestKeyboard) detectTapGestures { requestIme.hide() }
        }) {
        HomeDecoration(sheet, listening && plainHome, { voice?.level ?: 0f }, atmosphere) { touchedAt.longValue }
        Column(Modifier.fillMaxSize().systemBarsPadding().sheetImePadding(sheet)
            .onGloballyPositioned { sheet.gestureOffset = it.positionInWindow() + Offset(0f, sheet.applied) }
            .appSheetGesture(sheet, plainHome && menuFor == null && renameId == null).padding(M.m), verticalArrangement = Arrangement.spacedBy(M.p)) {
            // Set again further down only while a waiting card of messages is on screen: on home, on another screen or while
            // Misura works there is nothing a go could mean.
            go.now = null; go.key = null
            val o = open?.takeIf { it.s.id == openId }
            val places = o?.s?.places?.placeIds?.mapNotNull { o.facts[it] }.orEmpty()
            val items = o?.s?.items?.itemIds?.mapNotNull { o.items[it] }.orEmpty()
            val front: PlaceFact? = when (val t = nav.top) {
                is Screen.Detail -> o?.facts?.get(t.placeId)
                else -> places.getOrNull(nav.index)
            }
            val thinking = o?.s?.status == SessionStatus.THINKING
            // A target only counts inside its own task (a notification can switch tasks while you type).
            val target: Looking? = targetId?.takeIf { targetSession == openId }?.let { o?.facts?.get(it)?.looking() ?: o?.items?.get(it)?.looking() }
            val say = o?.s?.say?.let { if (o.stale && it is Say.Answer && it.citations.isEmpty()) Say.Answer("Older answer. Ask again for current details.") else it }
            // What Misura last answered, also while a message card waits beside it.
            val answer = say as? Say.Answer
            val card = o?.s?.message
            // The latest view wins (owner 14 Dec, option B), by turn, never by text: once a turn has ended (not running) with an answer, and that
            // turn is newer than the one that showed the places, the answer is its own screen and back returns to the cards (under "‹ N places").
            // A running turn shows its working state where it is. The pick card keeps the reason saved at show_places.
            val placesTurn = o?.s?.places?.turn
            val laterAnswer = o != null && !o.stale && !thinking && placesTurn != null && o.turn > placesTurn && say is Say.Answer
            LaunchedEffect(openId, laterAnswer, thinking) {
                if (laterAnswer && nav.stack == listOf(Screen.Root)) nav = nav.open(Screen.Answer)
                else if (!laterAnswer && !thinking && nav.top == Screen.Answer) nav = nav.back() ?: nav
            }
            // Cards are only "it" while they are drawn: not under the answer or another screen, and not when a sourced answer took the whole screen.
            val cited = answer?.citations?.isNotEmpty() == true && placesTurn == null
            val cardsDrawn = when (val t = nav.top) { is Screen.Detail -> o?.facts?.get(t.placeId) != null; Screen.FullMap -> true; Screen.Root -> (places.isNotEmpty() || items.isNotEmpty()) && !cited; else -> false }
            // Content rows show every find at once: none is in front, so none is "it" (Codex P2, 24 Dec); the model has its own line for that.
            val lookingFront = if (cardsDrawn) front?.looking() ?: items.takeUnless { com.misura.phone.screen.contentRows(it) }?.getOrNull(nav.index)?.looking() else null
            // The pinned card follows that: gone with the cards, back with them if the field is still being used.
            LaunchedEffect(cardsDrawn, openId) { if (!cardsDrawn) targetId = null else if (focused && !cleared) targetId = lookingFront?.id }

            if (notebook != null && notesOn) com.misura.phone.screen.NotesPane(nav, { next -> navEpoch.incrementAndGet(); keyboard?.hide(); focus.clearFocus(); focused = false; nav = next },
                { navEpoch.incrementAndGet(); keyboard?.hide(); focus.clearFocus(); focused = false; nav = Nav() }, notebook, notesQuery, now, referenceStatus,
                { text -> com.misura.phone.screen.shareNotes(context, text) }, Modifier.weight(1f))
            else if (openId == null && earlier) Column(Modifier.weight(1f)) {
                NavLine("Home", "Earlier", 0, onBack = { navEpoch.incrementAndGet(); earlier = false }, onSteps = {}, Modifier.padding(horizontal = M.gutter - M.m), title = true)
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = M.gutter - M.m)) {
                    // Open ones first, each with its sign, then everything else newest first.
                    rows.sortedBy { it.kind == com.misura.core.agent.HomeKind.DONE }.forEach { r -> key(r.id) { TaskLine(r.line, sign = when (r.kind) {
                        com.misura.core.agent.HomeKind.YOURS -> ({ com.misura.phone.screen.YourGo() }); com.misura.core.agent.HomeKind.RUNNING -> ({ com.misura.phone.screen.WorkingDot() })
                        com.misura.core.agent.HomeKind.FAILED -> ({ Text("✕", style = ST.step, color = M.orange) }); else -> null }, maxLines = 2, action = "Delete", onRemove = { agent.delete(r.id).await(); homeRaw = homeRaw.filter { it.s.id != r.id } }) { navEpoch.incrementAndGet(); openId = r.id; nav = Nav() } } }
                }
            }
            else if (openId == null) Box(Modifier.weight(1f).fillMaxWidth()) {
                Box(Modifier.fillMaxSize().semantics { if (sheet.searching) hideFromAccessibility() }.graphicsLayer {
                    val p = sheet.progress.value
                    alpha = (1f - p / .45f).coerceIn(0f, 1f)
                    translationY = p * 130.dp.toPx()
                }) {
                    if (!requestKeyboard) Home(rows, now, Modifier.fillMaxSize(), shortcuts, nextUp = nextUp, onNextUp = { nextUp?.let { openNextUp(it) } },
                        habits = habits, habitActions = habitActions, habitCover = { p -> widgets?.art?.load(p) }, coverTick = evidenceTick,
                        onHideNextUp = { nextUp?.let { n -> withContext(Dispatchers.IO) { hiddenStore.hide(n.eventId, n.begin) }; hiddenTick++ } },
                        renameId = renameId, onEdit = { renameId = it; if (it != null) lineNote = null },
                        onRenameShortcut = { sc, title ->
                            withContext(Dispatchers.IO) { keeper?.rename(sc.id, title) }
                            shortcuts = shortcutStore?.all() ?: shortcuts
                        }, onMoveShortcut = { sc, over ->
                            val at = shortcuts.indexOfFirst { it.id == over.id }
                            if (at >= 0) withContext(Dispatchers.IO) { keeper?.move(sc.id, at) }
                            shortcuts = shortcutStore?.all() ?: shortcuts
                        },
                        onShortcut = { startShortcut(it) }, onRemoveShortcut = { sc ->
                        // A failed write throws: the line springs back (SwipeTaskLine) and the shortcut stays kept.
                        withContext(Dispatchers.IO) { keeper?.remove(sc.id) }
                        shortcuts = shortcuts.filter { it.id != sc.id }
                    }, note = lineNote, menuFor = menuFor, onMenu = { menuFor = it }, onNote = { lineNote = it }, onEarlier = { if (!sheet.searching) { navEpoch.incrementAndGet(); earlier = true } },
                        onNotes = if (notebook == null) null else ({ if (!sheet.searching) { navEpoch.incrementAndGet(); notesQuery = ""; nav = nav.open(Screen.Notes) } }), onDismiss = { ids ->
                        if (!sheet.searching) { ids.map { agent.dismiss(it) }.forEach { it.await() }; homeRaw = homeRaw.map { if (it.s.id in ids) it.copy(dismissed = true) else it } }
                    }, hint = { com.misura.phone.screen.FirstUseHints(sheet, !focused && !listening && !homeHasLines) }) {
                        if (!sheet.searching) { navEpoch.incrementAndGet(); openId = it; nav = Nav() }
                    }
                }
                AppSheet(sheet, currentApps, openApp, onSettings = onOpenSettings, home = sheetHome)
            }
            else if (o != null) {
                val openHistory = { if (nav.top != Screen.History) nav = nav.open(Screen.History) }
                // At the root, your words already show as the echo while Misura works or asks: the nav line doesn't repeat them.
                val echoed = thinking || (places.isEmpty() && items.isEmpty() && (card == null || !finished))
                NavLine(backLabel(o.s, o.facts, nav), when (val t = nav.top) { is Screen.Detail -> o.facts[t.placeId]?.label ?: ""; Screen.FullMap -> "Map"; Screen.History -> "Steps"; Screen.Notes -> "Notes"; is Screen.Note -> "Note"; Screen.NewNote -> "New note"; Screen.Root, Screen.Answer -> if (echoed) "" else o.asked },
                    o.steps.size, onBack = { nav = nav.back() ?: run { keyboard?.hide(); focus.clearFocus(); goHome(); nav } }, onSteps = openHistory,
                    Modifier.padding(horizontal = M.gutter - M.m))
                Box(Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) { awaitEachGesture { awaitFirstDown(requireUnconsumed = false); pressed = true; waitForUpOrCancellation(); pressed = false } }) {
                    // The exchange in front, with the steps from before a tap on its question (a look-up keeps its sources line).
                    val turnSteps = (o.thread.lastOrNull()?.let { it.turn..it.last } ?: o.turn..o.turn).let { r -> o.steps.filter { it.turn in r } }
                    // What the task found (places, things) stays in front while a card docks under it; a card's own screen (your words,
                    // the steps with their will line) shows only when nothing was found (11 Dec). One rule with the atmosphere ([foundInFront]).
                    val found = foundInFront(thinking, places.isNotEmpty() || items.isNotEmpty(), cited) && nav.top != Screen.Answer
                    // A done card leaves the dock; what it did is said above what was found.
                    val done = card?.takeIf { finished }?.let { "✓ " + com.misura.core.agent.sentLine(it) + "." }
                    when (val t = nav.top) {
                        Screen.History -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = M.gutter - M.m), verticalArrangement = Arrangement.spacedBy(16.u)) {
                            // The whole task, oldest first: what you said, what Misura did, what it said.
                            if (o.thread.isEmpty()) o.steps.groupBy { it.turn }.forEach { (_, st) -> Steps(st, now) }
                            else o.thread.forEach { x -> Past(x.asked, o.steps.filter { it.turn in x.turn..x.last }, x.answer, now, cited = x.citedAnswer) }
                        }
                        // Notes sit on Home, never inside a task (nav is reset when one opens): nothing to draw here.
                        Screen.Notes, is Screen.Note, Screen.NewNote -> {}
                        is Screen.Detail -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(M.p)) {
                            if (card != null && !finished && front == null && !thinking) Drafted(o, card, turnSteps, now, openHistory)
                            else if (thinking) Working(o, turnSteps, now, openHistory, thinking = true)
                            else answer?.takeIf { o.s.revision > detailRevision }?.let { AnswerText(it.line, Modifier.padding(horizontal = M.gutter - M.m), it) }
                            // While Misura works on it, the place steps aside: the "Working on" chip names it, and the steps no longer push
                            // the card down a step at a time (owner, 26 Nov). It comes back with the answer.
                            if (!thinking) front?.let { PlaceDetail(it, photos, today = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate()) }
                        }
                        Screen.FullMap, Screen.Root, Screen.Answer -> when {
                            t == Screen.FullMap || (found && places.isNotEmpty() && items.isEmpty()) -> Column(Modifier.fillMaxSize()) {
                                if (t != Screen.FullMap) DoneLine(done)
                                // The same "you" dot as near-me app finds (owner 10 Dec: no dot on the café map); only a search around the phone keeps one.
                                val pids = places.map { it.id }
                                val you by remember(o.s.id, pids) { derivedStateOf { now; com.misura.phone.hands.NearYou.at(o.s.id, pids) } }
                                DecisionScreen(places, o.s.places?.pick, nav.index, { nav = nav.select(it) },
                                    { id -> detailRevision = o.s.revision; nav = nav.open(Screen.Detail(id)) }, photos,
                                    onMapTap = { if (nav.top != Screen.FullMap) nav = nav.open(Screen.FullMap) }, Modifier.weight(1f), expanded = t == Screen.FullMap, you = you)
                            }
                            !found -> androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                                // The thread: earlier exchanges sit above, a scroll away. The one in front fills the screen from the top,
                                // so a long answer starts where you read and the next words you say start a clean screen.
                                val scroll = rememberScrollState()
                                val full = maxHeight
                                val past = o.thread.dropLast(1)
                                var pastPx by remember { mutableStateOf(0) }
                                // To the start of the exchange in front (never the end: a long answer is read from its first line).
                                // Two frames: the first lays the new exchange out, so the height above it is known by the second.
                                LaunchedEffect(o.s.id, o.turn) { repeat(2) { androidx.compose.runtime.withFrameNanos {} }; scroll.scrollTo(pastPx) }
                                Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                                    Column(Modifier.onSizeChanged { pastPx = it.height }) {
                                        past.forEach { x -> Past(x.asked, o.steps.filter { it.turn in x.turn..x.last }, x.answer, now, Modifier.padding(horizontal = M.gutter - M.m).padding(bottom = 28.u), cited = x.citedAnswer) }
                                    }
                                    Column(Modifier.heightIn(min = full)) {
                                        if (card != null && !thinking) Drafted(o, card, turnSteps, now, openHistory) else Working(o, turnSteps, now, openHistory, thinking)
                                        if (!thinking && card == null) (say as? Say.Answer)?.let {
                                            if (o.stale && it.citations.isNotEmpty()) Text("Older answer", style = ST.nav, modifier = Modifier.padding(horizontal = M.gutter - M.m))
                                            AnswerText(it.line, Modifier.padding(horizontal = M.gutter - M.m, vertical = 12.u), it)
                                        }
                                    }
                                }
                            }
                            else -> Column(Modifier.fillMaxSize()) {
                                DoneLine(done)
                                // The "you" dot follows the screen's clock tick (now), so it goes when it turns an hour old while the screen stays open;
                                // derived, so the map only hears of it when the dot itself changes, not on every tick.
                                val ids = items.map { it.id }
                                val you by remember(o.s.id, ids) { derivedStateOf { now; com.misura.phone.hands.NearYou.at(o.s.id, ids) } }
                                val cantOpen by agent.cantOpen.collectAsState()
                                ItemScreen(items, o.s.items?.pick, answer?.line, nav.index, { nav = nav.select(it) }, onOpenItem ?: { item: ItemFact -> agent.openItem(o.s.id, item); Unit }, Modifier.weight(1f), stale = o.stale, you = you, cantOpen = cantOpen)
                            }
                        }
                    }
                }
                // One slot for the bottom card, always there: its size animates when a card comes or goes, so what sits above
                // (the map, then the photos) gives way and comes back smoothly, with the same timing (11 Dec).
                // The input row is measured after this slot in the column, so the slot leaves it its room first (Codex P2, 18 Dec: with the
                // keyboard up a tall card squeezed Ask to nothing); a card taller than what is left scrolls in its own space.
                Column(Modifier.fillMaxWidth().layout { m, c ->
                    val room = if (c.hasBoundedHeight) (c.maxHeight - inputPx - M.p.roundToPx()).coerceAtLeast(0) else c.maxHeight
                    val p = m.measure(c.copy(minHeight = 0, maxHeight = room))
                    layout(p.width, p.height) { p.place(0, 0) }
                }.animateContentSize(tween(DOCK_MS, easing = M.ease), alignment = Alignment.BottomCenter), verticalArrangement = Arrangement.spacedBy(M.p)) {
                if (!thinking) { when (say) {
                    is Say.Question -> {
                        val choose = { i: Int -> scope.launch { agent.choose(o.s.id, i, o.s.revision).await() }; Unit }
                        // A pick card (make_widget): the sizes as real tiles; Add taps the size in front, Change hands the field to the owner.
                        val pick = say.widget?.let { runCatching { com.misura.core.widget.parseHabit(it) }.getOrNull() }
                        if (pick != null) key(o.s.id, o.s.revision) {
                            com.misura.phone.screen.WidgetPickCard(pick, { p -> widgets?.art?.load(p) }, onAdd = { size -> choose(size.ordinal) },
                                onChange = { changing = o.s.id to (say.gate ?: ""); runCatching { fieldFocus.requestFocus() }; keyboard?.show() })
                        } else {
                        // A message typed in an app (the card names the chat and shows the exact words) is a message card like any
                        // other: a spoken "go" sends it, with the same Undo window. Every other stopped commit (pay, delete…) takes a tap.
                        // A titled card (a routine to save, remove or run) is not a message: it takes a tap (Codex P1, 22 Nov).
                        val gateKey = say.gate?.takeIf { say.label != null && say.title == null && say.choices.size == 2 }?.let { it to o.s.revision }
                        if (gateKey != null) { go.key = gateKey; if (armed == null) go.now = { armed = gateKey } }
                        val isArmed = gateKey != null && armed == gateKey
                        // Undo clears [armed] at once but this effect only stops at the next frame: check again before the yes (Codex P1).
                        if (isArmed) LaunchedEffect(gateKey) { delay(UNDO_MS); if (armed == gateKey) { armed = null; choose(0) } }
                        key(o.s.id, o.s.revision) { QuestionCard(say, armed = isArmed, onUndo = { armed = null }, onChoice = choose) }
                        }
                    }
                    is Say.Problem -> ProblemCard(say) { agent.retry(o.s.id) }
                    else -> {}
                } }
                // The message card stands beside the reply above, never in its place, and stays while Misura works on another request in the
                // same conversation: its Send goes out at once (owner, 16 Dec; hand task 56). A spoken go never sends it mid-run, only a tap.
                o.s.message?.let { say ->
                        // Every message on the card, each its own send task. The card shows nothing until all of them are loaded.
                        val ts = say.all.mapNotNull { o.tasks[it] }.takeIf { it.size == say.all.size && it.all { t -> t.payload != null } }.orEmpty()
                        val cardApps = ts.map { it.payload!!["app"] ?: say.app }.distinct()
                        val cardApp = cardApps.joinToString(" · ")
                        val msgs = ts.map { t ->
                            val p = t.payload!!
                            val name = p["name"] ?: say.name
                            (if (cardApps.size > 1) "$name (${p["app"] ?: say.app})" else name) to p["content"].orEmpty()
                        }
                        val sendAll = {
                            tapped = say.taskId
                            // The go approves exactly what this card drew: each message's own digest. One go, one tracked send per message.
                            sends?.scope?.launch {
                                try {
                                    agent.resumeDraft(o.s.id, say.taskId).await()
                                    ts.forEach { t -> sends.controller.approve(t.id, t.payload!!.digest())?.let { sends.controller.execute(t.id) } ?: run { tapped = null } }
                                } catch (_: com.misura.phone.store.StorageUnavailableException) {
                                    withContext(Dispatchers.Main) {
                                        tapped = null
                                        android.widget.Toast.makeText(context, "Misura couldn't save progress. Check this task before trying again.", android.widget.Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                            Unit
                        }
                        val cardKey = ts.map { it.id to it.payload!!.digest() }
                        val approvalScroll = key(cardKey) { rememberScrollState() }
                        // Don't (and the swipe): the agent declines exactly this card, as a spoken no or discard_draft would.
                        val dont = suspend { agent.declineDraft(o.s.id, cardKey).await(); Unit }
                        // A spoken go has one meaning: beside a step's own stopped tap, it is that tap's, never this card's.
                        // The go is bound to this card AND the session as it was when the talk button went down (its revision): the agent sends
                        // only if both are still exactly so, in the session's own order (Codex P1, round 3).
                        val goKey = cardKey to o.s.revision
                        if (!thinking && ts.isNotEmpty() && ts.all { it.state == TaskState.NEEDS_APPROVAL } && tapped != say.taskId && (o.s.say as? Say.Question)?.gate == null) { go.key = goKey; if (armed == null) go.now = { armed = goKey } }
                        when {
                            ts.isEmpty() -> {}
                            // Said "go": a few seconds to take it back before anything leaves.
                            armed == goKey && ts.all { it.state == TaskState.NEEDS_APPROVAL } -> {
                                LaunchedEffect(goKey) { delay(UNDO_MS); if (armed == goKey) { armed = null; tapped = say.taskId; val words = armedWords; val sid = o.s.id
                                    // A go sends only through the agent's check; one it refuses is the owner's words like any other (never lost).
                                    sends?.scope?.launch { if (!agent.approveSpoken(sid, cardKey, goKey.second)) { tapped = null; agent.followUp(sid, words) } } } }
                                ApproveCard(cardApp, msgs, sending = true, onSend = {}, onDont = {}, onUndo = { armed = null }, scroll = approvalScroll)
                            }
                            // Keyed by tasks + digests: if a draft changes under a finger, the pending press (or swipe) dies with the old card.
                            ts.all { it.state == TaskState.NEEDS_APPROVAL } && tapped != say.taskId -> key(cardKey) {
                                com.misura.phone.screen.SwipeTaskLine("Don't", dont) { actions ->
                                    ApproveCard(cardApp, msgs, sending = false, onSend = sendAll, onDont = { scope.launch { dont() }; Unit }, scroll = approvalScroll, modifier = actions) } }
                            ts.all { it.state in SENT } -> {}
                            // Declined (the session's answer follows at once): nothing to retry.
                            ts.all { it.state == TaskState.CANCELLED } -> {}
                            ts.any { it.state in SENDING || it.state == TaskState.OUTCOME_UNKNOWN && it.id in o.checking } || tapped == say.taskId && ts.any { it.state == TaskState.NEEDS_APPROVAL } ->
                                ApproveCard(cardApp, msgs, sending = true, onSend = {}, onDont = {}, scroll = approvalScroll)
                            // Never a blind resend: Try again has Misura draft this card's message again, which you tap yourself; never the latest request.
                            // The card stays until then, until Don't, or until it is swiped away (owner, 16 Dec).
                            ts.size == 1 -> com.misura.phone.screen.SwipeTaskLine("Dismiss", { agent.dismissCard(o.s.id, say.all).await() }) { m -> Box(m) {
                                ProblemCard(Say.Problem(sendProblem(ts[0], ts[0].id in o.checking)),
                                    if (ts[0].state == TaskState.OUTCOME_UNKNOWN || ts[0].state == TaskState.PARTIAL) "Prepare new draft" else "Try again") { tapped = null; agent.retrySend(o.s.id, say.all, emptyList(), listOf(0)) } } }
                            else -> {
                                val went = ts.indices.filter { ts[it].state in SENT }
                                // Unsure is not "not sent": a message that may have gone out is never drafted again behind your back (Codex P1).
                                val unsure = ts.indices.filter { ts[it].state == TaskState.OUTCOME_UNKNOWN || ts[it].state == TaskState.PARTIAL }
                                val not = ts.indices - went.toSet() - unsure.toSet()
                                fun names(l: List<Int>) = l.joinToString { msgs[it].first }
                                val line = listOfNotNull("${went.size} of ${ts.size} messages went out.", names(not).takeIf { not.isNotEmpty() }?.let { "Not sent: $it." },
                                    names(unsure).takeIf { unsure.isNotEmpty() }?.let { "Not confirmed: $it. Check the chat before sending again." }).joinToString(" ")
                                // Only what surely did not go out is drafted again. With nothing but unsure ones left, Try again drafts those,
                                // and the card has already said to check first: the new card still needs your own tap.
                                com.misura.phone.screen.SwipeTaskLine("Dismiss", { agent.dismissCard(o.s.id, say.all).await() }) { m -> Box(m) {
                                    ProblemCard(Say.Problem(line), if (not.isEmpty()) "Prepare new draft" else "Retry ${not.size} unsent") { tapped = null; agent.retrySend(o.s.id, say.all, went + if (not.isEmpty()) emptyList() else unsure, not.ifEmpty { unsure }) } } }
                            }
                        }
                    }
                }
                // The card you're talking about docks while you type, and stays docked while Misura works on it.
                val docked = target?.takeIf { focused || thinking }
                if (docked != null && nav.top != Screen.FullMap) {
                    val label = if (thinking) "Working on" else "Asking about"
                    val clear = if (thinking) null else ({ targetId = null; cleared = true })
                    o.facts[docked.id]?.let { Docked(it, label, photos, clear) } ?: o.items[docked.id]?.let { Docked(it, label, clear) }
                }
            } else Spacer(Modifier.weight(1f))
            // An armed go belongs to one exact card. If that card is not what is on screen now (redrafted, another task, home,
            // Misura working), the go is void: it never waits around to fire later (Codex P2).
            // The words of a go that died this way are still the owner's: they go to Misura as words (Codex P2: words never vanish). Undo is not this.
            androidx.compose.runtime.SideEffect { if (armed != null && armed != go.key) { armed = null; val sid = armedIn; val w = armedWords
                if (sid != null && w.isNotEmpty()) scope.launch { agent.followUp(sid, w) } } }

            // Typed or spoken, words go the same way. Words on a finished task start a new one: there's no card in front to talk to.
            fun submit(t: String, note: Looking?) {
                val id = openId
                navEpoch.incrementAndGet()
                scope.launch {
                    // After Change on a pick card, the next words go to the model as a change to that card, not a new request; only while that
                    // very card is still the one in front (its gate), and only once (Codex P2, 18 Dec).
                    val card = changing?.takeIf { (sid, gate) -> sid == id && (open?.takeIf { it.s.id == id }?.s?.say as? Say.Question)?.gate == gate }
                    changing = null
                    if (id == null || cleared || finished) startTask(t, com.misura.core.agent.TurnOrigin.OWNER)
                    else agent.followUp(id, t, note, change = card?.let { "widget card" })
                }
            }
            // Nothing typed: the button is hold-to-talk (stands in for the side key, like the field).
            // Spoken only: "go" (and nothing but go) on a waiting card of messages sends what the card shows. The app matches the
            // words itself; the model never decides that you meant go. Anything else you say goes to Misura as before.
            // Each press is bound to what was in front when it went down (session and card with its revision). A "go" arms only that
            // card, still exactly in front; anything else, a go included (no card, another card, mid-run), goes to Misura as words (Codex P2).
            val currentSubmit by rememberUpdatedState<(String, Any?) -> Unit> { said, bound ->
                val g = go.now
                val held = bound as? Pair<*, *>
                if (com.misura.core.agent.isGo(said) && held != null && held.first == openId && held.second != null && held.second == go.key && g != null) { armedWords = said; armedIn = openId; g() }
                // The words belong to the conversation the press went down in, even if another one is open by the time they arrive (Codex P2).
                else if (held == null || held.first == openId) submit(said, target)
                else (held.first as? String).let { pressedIn -> scope.launch { if (pressedIn != null) agent.followUp(pressedIn, said) else startTask(said, com.misura.core.agent.TurnOrigin.OWNER) } }
            }
            val talk = remember(voice) { voice?.let { v -> com.misura.phone.voice.HoldToTalk(v, { /* words are not shown while you talk: the Listening sign is; they show as the echo after */ }, { listening = it }) { said, bound -> currentSubmit(said, bound) } } }
            // Like focusing the field: what you say is about the card in front right now.
            val talkDown by rememberUpdatedState { targetId = lookingFront?.id; targetSession = openId; cleared = false; talk?.down(openId to go.key); Unit }
            // The side key does what the button does. Pressed in another app it brings this screen up; if it is still down by then, listen.
            androidx.lifecycle.compose.LifecycleResumeEffect(talk) {
                val key = com.misura.phone.hidden.SideKey
                if (talk != null) { key.listener = { down -> if (down) talkDown() else talk.up() }; if (key.held) talkDown() }
                onPauseOrDispose { key.listener = null; talk?.cancel() } // leaving mid-hold drops what was heard: no ask, no go
            }
            // A phone with a side key has no talk button (his call, 15 Nov); the Listening sign in the field's place says it hears you.
            val sideKey = com.misura.phone.hidden.SideKey.seen
            // An open note has its own card at the bottom; the list searches with this field.
            if (!(notesOn && notesEditing()) && renameId == null) Box(Modifier.onSizeChanged { inputPx = it.height }) {
                DisposableEffect(Unit) { onDispose { inputPx = 0 } }
                HomeInput(sheet, plainHome, plainHome && homeHasLines, text, onTextChange = { text = it },
                notesSearch = notesOn && nav.top is Screen.Notes, notesQuery = notesQuery, onNotesQuery = { notesQuery = it }, listening = listening,
                requestIme = if (animateRequest) requestIme else null,
                level = { voice?.level ?: 0f }, fieldFocus = fieldFocus, onFocus = { isFocused ->
                    if (!(plainHome && sheet.searching) && isFocused && !focused) { targetId = lookingFront?.id; targetSession = openId; cleared = false }
                    focused = isFocused
                    if (!isFocused) requestIme.focusLost()
                }, openFirstApp = { openFirstApp() }) {
                if (notesOn && nav.top is Screen.Notes) com.misura.phone.cards.FieldButton("New note", onClick = {
                    navEpoch.incrementAndGet(); keyboard?.hide(); focus.clearFocus(); focused = false; nav = nav.open(Screen.NewNote)
                }) { com.misura.phone.screen.LineIcon(com.misura.phone.screen.Icon.Pencil, color = M.text) }
                else if (talk != null && !sideKey && (listening || text.isBlank() && !focused)) TalkButton(listening, enabled = true,
                    onDown = { talkDown() },
                    onUp = { talk.up() }, onCancel = { talk.cancel() })
                else if (sideKey && text.isBlank()) Unit
                else MButton("Ask", Kind.Forward, Modifier.fillMaxHeight(), enabled = text.isNotBlank() && !listening, padV = 8.u) { if (!listening) {
                    val t = text.trim(); text = ""
                    if (sheet.engaged) sheet.hideKeyboard() else { keyboard?.hide(); focus.clearFocus() }
                    submit(t, target)
                }
                }
            }
            }
        }
    }
    }
}
}

/** The texture strength Home chose, as a semantics property for tests only (accessibility services ignore it). */
internal val HomeAtmosphereKind = androidx.compose.ui.semantics.SemanticsPropertyKey<Atmosphere>("HomeAtmosphereKind")

/**
 * Which texture strength the screen in front gets (design-system §12 Atmosphere). Mirrors the render branches below
 * (full map wins, a place detail hides its card while working, a bottom card wins over Steps) without changing them.
 */
private fun atmosphereOf(plainHome: Boolean, earlier: Boolean, requestKeyboard: Boolean, listening: Boolean, populated: Boolean,
    o: Open?, nav: Nav, taskOpen: Boolean): Atmosphere {
    if (plainHome) return when {
        requestKeyboard -> Atmosphere.HIDDEN
        listening -> Atmosphere.LISTENING
        populated -> Atmosphere.HOME_QUIET
        else -> Atmosphere.HOME
    }
    if (o == null) return if (earlier && !taskOpen) Atmosphere.READING else Atmosphere.HOLD
    val thinking = o.s.status == SessionStatus.THINKING
    val say = o.s.say
    val places = o.s.places?.placeIds?.mapNotNull { o.facts[it] }.orEmpty()
    val items = o.s.items?.itemIds?.mapNotNull { o.items[it] }.orEmpty()
    val cited = (say as? Say.Answer)?.citations?.isNotEmpty() == true && o.s.places?.turn == null
    val bottomCard = !thinking && (say is Say.Question || say is Say.Problem ||
        o.s.message?.let { m -> m.all.mapNotNull { o.tasks[it] }.let { ts -> ts.size == m.all.size && ts.all { it.payload != null } && !ts.all { it.state in SENT } } } == true)
    val cardInFront = when (val t = nav.top) {
        Screen.FullMap -> true
        is Screen.Detail -> !thinking && o.facts[t.placeId] != null
        Screen.Root -> foundInFront(thinking, places.isNotEmpty() || items.isNotEmpty(), cited)
        else -> false
    }
    // A sent card has no bottom card left, so a finished task reads as done text.
    return when {
        cardInFront || bottomCard -> Atmosphere.CARD
        nav.top == Screen.History -> Atmosphere.READING // the Steps list wins over the working view
        thinking -> Atmosphere.WORKING
        else -> Atmosphere.READING
    }
}

/** Observe only discrete sheet state here, keeping frame progress and eased strength out of HomeScreen composition. */
@Composable
private fun HomeDecoration(sheet: AppSheetState, listening: Boolean, level: () -> Float, kind: Atmosphere, touchedAt: () -> Long) {
    val fullSheet by remember(sheet) { androidx.compose.runtime.derivedStateOf { sheet.progress.value >= .999f } }
    val behindSheet by remember(sheet) { androidx.compose.runtime.derivedStateOf { sheet.progress.value > .01f } }
    val home = kind == Atmosphere.HOME || kind == Atmosphere.HOME_QUIET || kind == Atmosphere.LISTENING
    val wanted = when {
        kind == Atmosphere.HOLD -> null
        home && fullSheet -> 0f
        home && behindSheet -> com.misura.phone.screen.QUIET
        else -> kind.strength
    }
    val target = remember { androidx.compose.runtime.mutableFloatStateOf((wanted ?: 0f)) }
    // Work brightens the texture only after a second of it; until then it keeps what showed (or less).
    LaunchedEffect(wanted, kind == Atmosphere.WORKING) {
        if (wanted == null) return@LaunchedEffect
        if (kind == Atmosphere.WORKING) {
            target.floatValue = minOf(target.floatValue, wanted)
            delay(com.misura.phone.screen.WORKING_DELAY_MS)
        }
        target.floatValue = wanted
    }
    com.misura.phone.screen.HomeAtmosphere(listening, level, { target.floatValue }, Modifier.fillMaxSize(), touchedAt)
}

/** Only this input leaf switches field mode and removes the home action, after release. */
@Composable
private fun HomeInput(sheet: AppSheetState, plainHome: Boolean, homeHasLines: Boolean, text: String, onTextChange: (String) -> Unit,
    notesSearch: Boolean = false, notesQuery: String = "", onNotesQuery: (String) -> Unit = {},
    requestIme: androidx.compose.ui.platform.SoftwareKeyboardController?,
    listening: Boolean, level: () -> Float, fieldFocus: FocusRequester, onFocus: (Boolean) -> Unit,
    openFirstApp: () -> Unit, action: @Composable () -> Unit) {
    val searchingApps = plainHome && sheet.searching
    // The Notes list reuses the "Search apps" look of this field: a search icon, one line, no Ask or talk button.
    val searching = searchingApps || notesSearch
    // The field sets the row's height; the button beside it fills that height and never adds to it, so the row doesn't jump when
    // Ask comes and goes (owner, 26 Nov: the button was ~15 dp taller than the field). Measured directly, not with
    // IntrinsicSize.Min: that asked the text field for its intrinsic height on every pass, about half of all layout in a
    // swipe's first frames on the phone (6 Dec trace). Only the button is asked: its width (one line of text) and its own least height.
    androidx.compose.ui.layout.Layout({
        Box(contentAlignment = androidx.compose.ui.Alignment.CenterStart) {
            // While it listens the field steps aside for the Listening sign (bars + word, bottom left as in the design).
            // It stays in place, unseen, so focus and anything typed survive the hold.
            // Route the field's own tap/show requests through the same owner too.
            val fieldKeyboard = if (sheet.engaged) sheet.keyboard else requestIme ?: LocalSoftwareKeyboardController.current
            CompositionLocalProvider(LocalSoftwareKeyboardController provides fieldKeyboard) {
                Field(if (searchingApps) sheet.typed else if (notesSearch) notesQuery else text,
                    { if (searchingApps) sheet.typed = it else if (notesSearch) onNotesQuery(it) else onTextChange(it) }, if (notesSearch) com.misura.phone.screen.NOTES_SEARCH else homePlaceholder(searchingApps, homeHasLines),
                    Modifier.alpha(if (listening) 0f else 1f)
                        .focusRequester(fieldFocus).focusRequester(sheet.fieldFocus)
                        .onFocusChanged { onFocus(it.isFocused) }.pointerInput(searchingApps, requestIme) {
                            if (searchingApps) awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                if (waitForUpOrCancellation(pass = PointerEventPass.Initial) != null) sheet.showKeyboard()
                            }
                            else if (requestIme != null) awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                if (waitForUpOrCancellation(pass = PointerEventPass.Initial) != null) requestIme.show()
                            }
                        }.onPreviewKeyEvent { event ->
                            if (searchingApps && event.key == Key.Enter) {
                                if (event.type == KeyEventType.KeyUp) openFirstApp()
                                true
                            } else false
                        },
                    leading = if (searching) ({ com.misura.phone.screen.LineIcon(com.misura.phone.screen.Icon.Search, Modifier.size(16.dp)) }) else null,
                    keyboardOptions = KeyboardOptions(imeAction = if (sheet.engaged) ImeAction.Go else if (notesSearch) ImeAction.Search else ImeAction.Default,
                        showKeyboardOnFocus = !sheet.engaged && requestIme == null),
                    useStateField = true, label = if (searchingApps) "Search apps" else if (notesSearch) com.misura.phone.screen.NOTES_SEARCH else ASK_FIELD, acceptInput = !listening,
                    onKeyboardAction = if (searchingApps) ({ openFirstApp() }) else if (notesSearch) ({ fieldKeyboard?.hide() }) else null,
                    singleLine = sheet.engaged || notesSearch)
                androidx.compose.runtime.SideEffect { if (sheet.engaged) sheet.keyboard.fieldReady() }
            }

            if (listening) com.misura.phone.screen.Listening(Modifier.padding(start = M.gutter - M.m), level = level)
        }
        if (!searchingApps) action()
    }) { parts, c ->
        val button = parts.getOrNull(1)
        val gap = if (button == null) 0 else M.gap.roundToPx()
        val buttonW = button?.maxIntrinsicWidth(androidx.compose.ui.unit.Constraints.Infinity)?.coerceAtMost(c.maxWidth) ?: 0
        val fieldW = (c.maxWidth - buttonW - gap).coerceAtLeast(0)
        val field = parts[0].measure(androidx.compose.ui.unit.Constraints(minWidth = fieldW, maxWidth = fieldW, maxHeight = c.maxHeight))
        val h = maxOf(field.height, button?.minIntrinsicHeight(buttonW) ?: 0).coerceAtMost(c.maxHeight)
        val placedButton = button?.measure(androidx.compose.ui.unit.Constraints.fixed(buttonW, h))
        layout(c.maxWidth, h) { field.place(0, 0); placedButton?.place(fieldW + gap, 0) }
    }
}


/** The request field's placeholder: Home with lines on it asks (the headline has gone); empty Home invites typing. */
internal fun homePlaceholder(searchingApps: Boolean, homeHasLines: Boolean): String = when {
    searchingApps -> "Search apps"
    homeHasLines -> ASK_FIELD
    else -> "Type a request…"
}

private val SENDING = setOf(TaskState.EXECUTING, TaskState.CHECKING)
private val SENT = setOf(TaskState.DONE, TaskState.WAITING)

/** A send that didn't confirm, in the words the card system uses (whether anything may have gone out). */
private fun sendProblem(t: Task, checking: Boolean): String = when (val c = cardFor(t, emptyList(), checking)) {
    is Card.Problem -> c.line
    else -> "Couldn't reach the chat. Nothing was sent." // PLANNING after every route was unavailable
}

/**
 * A drafted message. Before and while sending: echo + steps (will / sending) with the card under them.
 * Done (design-system §6, mockup frame 9): the outcome first, its ✓ steps under it, no echo, no card.
 */
@Composable
private fun Drafted(o: Open, card: MessageCard, steps: List<Step>, now: Long, onOpen: () -> Unit) {
    // With more on the list, a sent message is a ✓ line on the way, not the outcome. The reply beside the card shows under it.
    Column(verticalArrangement = Arrangement.spacedBy(16.u)) {
        if (com.misura.core.agent.cardDone(card) { o.tasks[it]?.state in SENT })
            Column(Modifier.padding(horizontal = M.gutter - M.m), verticalArrangement = Arrangement.spacedBy(16.u)) {
                AnswerText("Sent.")
                Steps(steps, now, onOpen = onOpen)
            }
        else Working(o, steps, now, onOpen)
        (o.s.say as? Say.Answer)?.let { AnswerText(it.line, Modifier.padding(horizontal = M.gutter - M.m), it) }
    }
}

/** Hold to talk: listens while a finger is down. Same look as a forward button; it prepares, never commits. */
@Composable
private fun TalkButton(listening: Boolean, enabled: Boolean, onDown: () -> Unit, onUp: () -> Unit, onCancel: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(com.misura.phone.cards.LocalRadii.current.tile)
    val label = if (listening) "Listening" else "Hold to talk"
    // The gesture outlives recompositions; it must call the callbacks of the screen as it is now (the card in front changes).
    val down by rememberUpdatedState(onDown); val up by rememberUpdatedState(onUp); val cancel by rememberUpdatedState(onCancel)
    Box(Modifier.fillMaxHeight().heightIn(min = 48.dp).alpha(if (enabled) 1f else 0.4f)
        .border(1.5.dp, M.orange, shape) // never solid orange: solid means a tap commits
        .semantics { contentDescription = label; role = Role.Button }
        .pointerInput(enabled) { if (enabled) detectTapGestures(onPress = {
            down()
            var released = false
            try { released = tryAwaitRelease() } finally { if (released) up() else cancel() }
        }) }
        .padding(horizontal = 12.u, vertical = 8.u), contentAlignment = androidx.compose.ui.Alignment.Center) {
        Text(label, style = com.misura.phone.cards.T.btn, color = M.orange, maxLines = 1)
    }
}

/** Echo + this turn's steps (Working layout). */
@Composable
private fun Working(o: Open, steps: List<com.misura.core.agent.Step>, now: Long, onOpen: () -> Unit, thinking: Boolean = false) = Column(Modifier.padding(horizontal = M.gutter - M.m), verticalArrangement = Arrangement.spacedBy(16.u)) {
    if (o.echo.isNotEmpty()) Echo(o.echo)
    Steps(steps, now, onOpen = onOpen)
    // Between steps the model is deciding what to do next: without this line the screen sat blank for seconds.
    if (thinking && steps.none { it.state == com.misura.core.agent.StepState.RUNNING }) com.misura.phone.screen.Thinking(since = o.turn to o.echo)
}

const val EARLIER = "Earlier ›"

/**
 * Home: the clock, and only what is still open. Lines for what you started: a beating ring when it is ready for your go,
 * ✕ when it failed, the working sign for what runs (by name when it is one task, a count when it is several). Finished
 * tasks are behind "Earlier". [onEarlier] = null: a plain list, no signs.
 */
@Composable
private fun Home(rows: List<Row>, now: Long, modifier: Modifier, shortcuts: List<com.misura.core.shortcut.Shortcut> = emptyList(),
    onShortcut: (com.misura.core.shortcut.Shortcut) -> Unit = {}, onRemoveShortcut: suspend (com.misura.core.shortcut.Shortcut) -> Unit = {},
    renameId: String? = null, onEdit: (String?) -> Unit = {}, onRenameShortcut: suspend (com.misura.core.shortcut.Shortcut, String) -> Unit = { _, _ -> },
    onMoveShortcut: suspend (com.misura.core.shortcut.Shortcut, com.misura.core.shortcut.Shortcut) -> Unit = { _, _ -> },
    note: Pair<String, String>? = null, menuFor: String? = null, onMenu: (String?) -> Unit = {}, onNote: (Pair<String, String>?) -> Unit = {}, onEarlier: (() -> Unit)? = null, onNotes: (() -> Unit)? = null, onDismiss: suspend (List<String>) -> Unit = {},
    nextUp: com.misura.core.nextup.NextUp? = null, onNextUp: () -> Unit = {}, onHideNextUp: suspend () -> Unit = {},
    habits: List<com.misura.phone.widget.HabitNow> = emptyList(), habitActions: com.misura.phone.widget.HabitActions? = null,
    habitCover: (String) -> android.graphics.Bitmap? = { null }, coverTick: Int = 0,
    hint: @Composable () -> Unit = {}, onOpen: (String) -> Unit) = androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
    val density = LocalDensity.current
    val drag = remember { LineDrag() }
    // While a line is renamed, a tap anywhere else only ends it (nothing under the finger opens or hides).
    val renameField = remember { object { var rect: androidx.compose.ui.geometry.Rect = androidx.compose.ui.geometry.Rect.Zero; var home = Offset.Zero } }
    val measure = androidx.compose.ui.text.rememberTextMeasurer(cacheSize = 16)
    val baseStyle = androidx.compose.material3.LocalTextStyle.current
    val contentWidth = with(density) { (maxWidth - (M.gutter - M.m) * 2).roundToPx().coerceAtLeast(1) }
    fun heightOf(text: String, style: androidx.compose.ui.text.TextStyle, lines: Int = Int.MAX_VALUE, width: Int = contentWidth) = with(density) {
        measure.measure(androidx.compose.ui.text.AnnotatedString(text), baseStyle.merge(style), maxLines = lines,
            constraints = androidx.compose.ui.unit.Constraints(maxWidth = width)).size.height.toDp()
    }
    val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(now))
    val locale = java.util.Locale.getDefault()
    val date = java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, if (com.misura.phone.cards.Looks.nothing) "EEEdMMM" else "EEEEdMMMM"), locale).format(Date(now))
    val open = rows.filter { it.visibleOnHome }
    // No caps per kind: the four-line budget in homeFit is the only cap, so a task always outranks a shortcut (Codex P1).
    val yoursAll = open.filter { it.kind == com.misura.core.agent.HomeKind.YOURS }
    val failedAll = open.filter { it.kind == com.misura.core.agent.HomeKind.FAILED }
    val running = open.filter { it.kind == com.misura.core.agent.HomeKind.RUNNING }
    val runningName = if (running.size == 1) running[0].name else "Working on ${running.size} things"
    val allOpen = rows.count { it.kind != com.misura.core.agent.HomeKind.DONE }
    val earlierReserve = if (rows.isEmpty() && onNotes == null) 0.dp else maxOf(48.dp,
        heightOf(if (allOpen > 0) "Earlier · $allOpen still open ›" else EARLIER, ST.nav) + 32.dp)
    val rowHeight = maxOf(48.dp, (yoursAll + failedAll).map { heightOf(it.name, ST.step, 1) }
        .plus(shortcuts.map { heightOf(it.title, ST.step, 1) })
        .plus(habits.map { heightOf(it.record.spec.title, ST.step, 1) })
        .plus(heightOf(runningName, ST.step, 1)).maxOrNull()!! + 24.dp)
    val cueHeight = maxOf(14.u, heightOf("Swipe down for apps", ST.date,
        width = (contentWidth - with(density) { 22.u.roundToPx() }).coerceAtLeast(1)))
    // A kept shortcut is a line too: the clock and date give way before the only line does.
    val dateHeight = heightOf(date, ST.day)
    val clockHeight = 24.u + heightOf(time, ST.clock)
    class Layout(val showDate: Boolean, val showClock: Boolean, val header: androidx.compose.ui.unit.Dp, val fit: com.misura.core.shortcut.HomeFit)
    // The header and the visible lines are worked out together; [noteH] is the height of an inline failure that is charged to the fit.
    fun layoutOf(noteH: androidx.compose.ui.unit.Dp, showDate: Boolean, showClock: Boolean): Layout {
        val header = (if (showDate) dateHeight else 0.dp) + (if (showClock) clockHeight else 0.dp)
        // Reserve Earlier before fitting task lines; no extra home scroll competes with the accepted sheet drag.
        val slots = ((maxHeight - header - earlierReserve - noteH).value / rowHeight.value).toInt().coerceAtLeast(0)
        // At most four lines, tasks first (yours, failed, running), then shortcuts in the order they were kept (spec Home 5).
        return Layout(showDate, showClock, header, com.misura.core.shortcut.homeFit(yoursAll.size, failedAll.size, running.size, shortcuts.size, slots))
    }
    fun layout(noteH: androidx.compose.ui.unit.Dp): Layout {
        val tail = earlierReserve + noteH + if (open.isEmpty() && shortcuts.isEmpty()) cueHeight else rowHeight
        return layoutOf(noteH, dateHeight + tail <= maxHeight, clockHeight + dateHeight + tail <= maxHeight)
    }
    // The inline failure under a shortcut line takes its own height out of the fit. The clock and date yield first (both, then the clock
    // only, then neither) until the line, its note and every task fit; if even that cannot, the failed line is not shown at all:
    // a line is never shown without its note, and no task loses its place to a note.
    val noted = note?.let { n -> shortcuts.firstOrNull { it.id == n.first } }
    val withNote = noted?.let {
        val h = heightOf(note.second, ST.step); val base = layout(h)
        listOf(base, layoutOf(h, base.showDate, false), layoutOf(h, false, false)).firstOrNull { it.fit.shortcuts > 0 }
    }
    val noteShown = withNote != null
    val lay = withNote ?: layout(0.dp)
    val showDate = lay.showDate; val showClock = lay.showClock; val header = lay.header; val fit = lay.fit
    val yours = yoursAll.take(fit.yours)
    val failed = failedAll.take(fit.failed)
    val showRunning = fit.running
    // The line that shows the failure stays on screen: it takes the last shortcut place when the fit would have dropped it.
    val renamed = renameId?.let { r -> shortcuts.firstOrNull { it.id == r } }
    val fitShortcuts = (if (noted == null || noteShown) shortcuts.take(fit.shortcuts).let { l -> if (noteShown && noted !in l) l.dropLast(1) + noted!! else l }
        else shortcuts.filter { it !== noted }.take(fit.shortcuts))
        // The line being renamed stays on screen with the keyboard up, however little room it leaves.
        .let { l -> if (renamed != null && renamed !in l) l.dropLast(1) + renamed else l }
    val hidden = allOpen - yours.size - failed.size - if (showRunning) running.size else 0
    val headlineFits = open.isEmpty() && shortcuts.isEmpty() && maxHeight - header - earlierReserve >= heightOf("What should we do?", ST.home) + 24.u + cueHeight
    // Widgets (18 Dec) share Home's room through one allocator (core homeSurface): tasks and the first three shortcuts are reserved,
    // then widgets by urgency, then shortcuts 4–6. One slot under the clock holds the only tile (next-up whenever it has something, else
    // the most urgent habit with a tile size); every other widget is a line directly under it. A widget never moves the clock, the date or a task line (none of the fit above reads it).
    // The facts line gives way first (Codex P3): the tile is placed without facts; the line is added only from the room left over.
    fun nextUpHeight(n: com.misura.core.nextup.NextUp): androidx.compose.ui.unit.Dp {
        val button = heightOf(n.action, com.misura.phone.cards.T.btn, 1) + com.misura.phone.screen.TILE_BUTTON_PAD
        val label = maxOf(16.u, heightOf(n.label, com.misura.phone.cards.T.src, 1))
        val title = heightOf(n.title, com.misura.phone.cards.T.who, 1)
        val detail = heightOf(n.detail, com.misura.phone.screen.detail(), 1)
        val body = if (n.progress != null) detail + 6.u + button + 12.u else 6.u + maxOf(detail, button) + 8.u
        return 12.u + 24.u + label + title + body
    }
    val tail = earlierReserve + (if (noteShown) heightOf(note!!.second, ST.step) else 0.dp) + (if (open.isEmpty() && shortcuts.isEmpty()) cueHeight else 0.dp) +
        (if (headlineFits) heightOf("What should we do?", ST.home) + 24.u else 0.dp)
    // A habit tile has the next-up tile's anatomy (label, title, one line beside the button), large adds the week's row.
    fun habitHeight(h: com.misura.phone.widget.HabitNow, large: Boolean): androidx.compose.ui.unit.Dp {
        val button = heightOf(com.misura.phone.screen.HABIT_PLAY, com.misura.phone.cards.T.btn, 1) + com.misura.phone.screen.TILE_BUTTON_PAD
        val label = maxOf(16.u, heightOf(h.record.spec.title, com.misura.phone.cards.T.src, 1))
        val title = heightOf(h.record.spec.title, com.misura.phone.cards.T.who, 1)
        val line = heightOf(h.record.spec.title, com.misura.phone.screen.detail(), 1) // one line, whatever it says
        val week = if (large) 4.u + com.misura.phone.screen.WEEK_GAP + heightOf("M", com.misura.phone.cards.T.src, 1) +
            com.misura.phone.screen.WEEK_LABEL_GAP + com.misura.phone.screen.WEEK_DOT else 0.dp
        return 12.u + 24.u + label + title + week + 6.u + maxOf(line, button) + 8.u
    }
    val habitScope = rememberCoroutineScope()
    val shownHabits = if (onEarlier == null || habitActions == null) emptyList() else habits.filter { it.today.shows }
    val candidates = listOfNotNull(nextUp?.takeIf { onEarlier != null }?.let {
        com.misura.core.widget.Candidate(NEXT_UP_ID, com.misura.core.widget.CandidateKind.NEXT_UP, it.urgency(now), done = false,
            tiles = mapOf(com.misura.core.widget.Size.MEDIUM to nextUpHeight(it).value), line = false)
    }) + shownHabits.map { h ->
        val chosen = h.record.spec.size
        com.misura.core.widget.Candidate(widgetKey(h), com.misura.core.widget.CandidateKind.HABIT, h.today.urgency, h.today.done,
            tiles = buildMap {
                if (chosen >= com.misura.core.widget.Size.MEDIUM) put(com.misura.core.widget.Size.MEDIUM, habitHeight(h, false).value)
                if (chosen >= com.misura.core.widget.Size.LARGE) put(com.misura.core.widget.Size.LARGE, habitHeight(h, true).value)
            }, line = true, editing = renameId == widgetKey(h)) // the allocator reserves the one being renamed (as a renamed shortcut's floor)
    }
    val besideFloor = noted ?: renamed
    val surface = com.misura.core.widget.homeSurface(com.misura.core.widget.HomeRoom(space = (maxHeight - header - tail).value, row = rowHeight.value,
        margin = 16.u.value, tasks = yours.size + failed.size + (if (showRunning) 1 else 0), shortcuts = fitShortcuts.size,
        floor = shortcutFloor(fitShortcuts, besideFloor)), candidates)
    val shownShortcuts = keepShortcuts(fitShortcuts, besideFloor, surface.shortcuts)
    val tileShown = surface.widgets.any { it.id == NEXT_UP_ID }
    val placedHabits = surface.widgets.mapNotNull { p -> shownHabits.firstOrNull { widgetKey(it) == p.id }?.let { it to p.size } }
    val habitTile = placedHabits.firstOrNull { it.second != com.misura.core.widget.Size.SMALL }
    val habitLines = placedHabits.filter { it.second == com.misura.core.widget.Size.SMALL }
    val tileFacts = tileShown && nextUp?.facts?.let { heightOf(it, com.misura.phone.screen.factsStyle(), 1) + 4.u <= surface.spare.dp } == true
    // A menu or a rename belongs to a line that is on screen: when its line is gone (a task took its place) the state goes with it,
    // so nothing stays open that cannot be seen (the menu popup, the hidden question bar, the disabled sheet swipe).
    val shownIds = shownShortcuts.map { it.id } + placedHabits.map { widgetKey(it.first) }
    LaunchedEffect(shownIds, menuFor, renameId) {
        if (menuFor != null && menuFor !in shownIds) onMenu(null)
        if (renameId != null && renameId !in shownIds) onEdit(null)
    }
    Column(Modifier.fillMaxSize()
    .onGloballyPositioned { renameField.home = it.positionInWindow() }
    .pointerInput(renameId != null) {
        if (renameId != null) awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = androidx.compose.ui.input.pointer.PointerEventPass.Initial)
            if (!renameField.rect.contains(down.position + renameField.home)) {
                down.consume()
                waitForUpOrCancellation(androidx.compose.ui.input.pointer.PointerEventPass.Initial)?.consume()
                onEdit(null)
            }
        }
    }.padding(horizontal = M.gutter - M.m)) {
        if (showClock) Text(time, style = ST.clock, modifier = Modifier.padding(top = 24.u))
        if (showDate) Text(date, style = ST.day)
        if (tileShown && nextUp != null) Box(Modifier.padding(top = 12.u)) {
            val markPkg = (nextUp.open as? com.misura.core.nextup.NextOpen.Link)?.target?.pkg ?: nextUp.fallbackPkg
            // Keyed per event: a swiped-away tile's offset and zero height never carry over to the next event's tile.
            key(nextUp.eventId, nextUp.begin) {
                com.misura.phone.screen.SwipeTaskLine("Hide", onHideNextUp) { m ->
                    com.misura.phone.screen.NextUpTile(if (tileFacts) nextUp else nextUp.copy(facts = null), markPkg?.let { p -> { NextUpMark(p) } }, onNextUp, m)
                }
            }
        }
        // The slot's other holder: a habit tile, in exactly the next-up tile's place and gap.
        if (habitActions != null) habitTile?.let { (h, size) -> key(widgetKey(h)) { Box(Modifier.padding(top = 12.u)) {
            HomeHabit(h, size, now, habitActions, menuFor == widgetKey(h), renameId == widgetKey(h), onMenu, onEdit, { renameField.rect = it }, habitCover, coverTick, habitScope)
        } } }
        // Every other widget is a line directly under the slot: unfinished first, then done (the allocator's order).
        if (habitActions != null) habitLines.forEach { (h, size) -> key(widgetKey(h)) {
            HomeHabit(h, size, now, habitActions, menuFor == widgetKey(h), renameId == widgetKey(h), onMenu, onEdit, { renameField.rect = it }, habitCover, coverTick, habitScope)
        } }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = androidx.compose.ui.Alignment.Center) { hint() }
        if (headlineFits) Text("What should we do?", style = ST.home, modifier = Modifier.padding(bottom = 24.u))
        if (onEarlier == null) rows.forEach { r -> TaskLine(r.line, maxLines = 2) { onOpen(r.id) } }
        else {
            yours.forEach { r -> key(r.id) { TaskLine(r.name, "${r.name}, ready for your go", { com.misura.phone.screen.YourGo() }, onRemove = { onDismiss(listOf(r.id)) }) { onOpen(r.id) } } }
            failed.forEach { r -> key(r.id) { TaskLine(r.name, "${r.name}, failed", { Text("✕", style = ST.step, color = M.orange) }, onRemove = { onDismiss(listOf(r.id)) }) { onOpen(r.id) } } }
            if (showRunning && running.size == 1) key(running[0].id) { TaskLine(runningName, "$runningName, working", { com.misura.phone.screen.WorkingDot() }, onRemove = { onDismiss(listOf(running[0].id)) }) { onOpen(running[0].id) } }
            else if (showRunning) key(running.map { it.id }) { TaskLine(runningName, sign = { com.misura.phone.screen.WorkingDot() },
                onRemove = { onDismiss(running.map { it.id }) }, onClick = onEarlier) }
            shownShortcuts.forEachIndexed { i, sc -> key("shortcut:" + sc.id) { Column {
                ShortcutLine(sc, i, shownShortcuts, drag, menuFor == sc.id, renameId == sc.id, onMenu, onEdit, { onShortcut(sc) },
                    { onRemoveShortcut(sc) }, { title -> onRenameShortcut(sc, title) }, { over -> onMoveShortcut(sc, over) },
                    { onNote(sc.id to it) }, { renameField.rect = it })
                note?.takeIf { noteShown && it.first == sc.id }?.let { Text(it.second, style = ST.step, color = M.text2, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            } } }
            // Notes (debug builds) sits beside Earlier as the same small link: no new tile, nothing else on Home changes.
            if (rows.isNotEmpty() || onNotes != null) Row(Modifier.fillMaxWidth()) {
                if (rows.isNotEmpty()) Text(if (hidden > 0) "Earlier · $hidden still open ›" else EARLIER, style = ST.nav, color = if (hidden > 0) M.text else M.text2,
                    maxLines = if (onNotes != null) 1 else Int.MAX_VALUE, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = (if (onNotes != null) Modifier.weight(1f, fill = false) else Modifier.fillMaxWidth()).heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = "Earlier tasks", onClick = onEarlier).padding(vertical = 16.dp))
                if (onNotes != null) Text("Notes ›", style = ST.nav, color = M.text, maxLines = 1,
                    modifier = Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Notes", onClick = onNotes)
                        .padding(start = if (rows.isNotEmpty()) 24.dp else 0.dp, top = 16.dp, bottom = 16.dp))
            }
        }
    }
}

private const val NEXT_UP_DB = "de.hafas.android.db"

/** The target app's one-colour mark on the tile, like a shortcut's sign; nothing until it loads. */
@Composable
private fun NextUpMark(pkg: String) {
    val mark = com.misura.phone.screen.rememberAppMark(pkg)
    if (mark != null) androidx.compose.foundation.Image(mark, null, Modifier.size(16.u), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(M.text2))
}

/** A shortcut's sign: its app's one-colour mark in text-2, else the line icon a step in that app shows. 16 u, centred on the 14 u sign column. */
@Composable
internal fun ShortcutSign(app: String?) = Box(Modifier.requiredSize(16.u), contentAlignment = androidx.compose.ui.Alignment.Center) {
    val mark = app?.let { com.misura.phone.screen.rememberAppMark(it) }
    if (mark != null) androidx.compose.foundation.Image(mark, null, Modifier.size(16.u), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(M.text2))
    else com.misura.phone.screen.LineIcon(when (app) {
        com.misura.core.agent.WEB -> com.misura.phone.screen.Icon.Search
        com.misura.core.agent.NOTE -> com.misura.phone.screen.Icon.Note
        else -> com.misura.phone.screen.Icon.Pin
    })
}

/** One tappable line of screen text, with its sign in front when it has one. Opens, never commits. */
@Composable
internal fun TaskLine(text: String, says: String = text, sign: (@Composable () -> Unit)? = null, maxLines: Int = 1,
    action: String = "Dismiss", onRemove: (suspend () -> Unit)? = null, onLongClick: (() -> Unit)? = null, longLabel: String = "Remove from Home",
    moreActions: List<androidx.compose.ui.semantics.CustomAccessibilityAction> = emptyList(), detail: String? = null, onClick: () -> Unit) {
    val line: @Composable (Modifier) -> Unit = { actions ->
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(
                if (onLongClick == null) Modifier.clickable(role = Role.Button, onClickLabel = "Open", onClick = onClick)
                else Modifier.combinedClickable(role = Role.Button, onClickLabel = "Open", onLongClickLabel = longLabel, onLongClick = onLongClick, onClick = onClick))
            .semantics(mergeDescendants = true) { contentDescription = if (detail != null) "$says, $detail" else says }.then(actions).padding(vertical = 12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.u)) {
            if (sign != null) Box(Modifier.width(14.u), contentAlignment = androidx.compose.ui.Alignment.Center) { sign() }
            // A second, quieter line (a note's project and how it came in) sits under the text; the line is still one tap target.
            Column(Modifier.weight(1f)) {
                Text(if (com.misura.phone.cards.Looks.nothing) lookLine(text) else androidx.compose.ui.text.AnnotatedString(text), style = ST.step, maxLines = maxLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                if (detail != null) Text(detail, style = ST.date, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
    if (onRemove != null) com.misura.phone.screen.SwipeTaskLine(action, onRemove, moreActions = moreActions, content = line) else line(Modifier)
}

/** Nothing look (§13): what you asked in text colour, the dot in the accent, the task's state in text-2 (lines are `homeLine`: asked · state). */
internal fun lookLine(text: String): androidx.compose.ui.text.AnnotatedString {
    val i = text.indexOf(" · ")
    if (i < 0) return androidx.compose.ui.text.AnnotatedString(text)
    return androidx.compose.ui.text.buildAnnotatedString {
        append(text.substring(0, i))
        pushStyle(androidx.compose.ui.text.SpanStyle(color = M.orange)); append(" · "); pop()
        pushStyle(androidx.compose.ui.text.SpanStyle(color = M.text2)); append(text.substring(i + 3)); pop()
    }
}

private fun texts(t: Turn) = (t.content["parts"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.content }
private fun firstText(turns: List<Turn>) = com.misura.core.agent.firstText(turns)
/** The last thing you said. A tap on a card's choice isn't speech, so the echo stays on your own words. */
private fun lastText(turns: List<Turn>) = turns.lastOrNull { it.role == "user" && texts(it).let { t -> t.isNotEmpty() && com.misura.core.agent.PICK_NOTE !in t && com.misura.core.agent.SENT_NOTE !in t } }?.let { texts(it).first() }

/** How many kept shortcuts always come before a widget; the ones after give way to it. */
internal const val SHORTCUTS_BEFORE_TILE = 3

/** The candidate id of the next-up tile in Home's allocator. */
private const val NEXT_UP_ID = "next-up"

/**
 * Six shortcuts (10 Dec): widgets go before the 4th to 6th shortcut, never before the first three (the old limit, so a Home that
 * fitted the tile with three still does). [noted] (the line holding an inline failure, or the one being renamed) is protected like
 * the first three: it raises the floor by one when it sits after them.
 */
internal fun <T> shortcutFloor(fit: List<T>, noted: T?): Int =
    SHORTCUTS_BEFORE_TILE + if (noted != null && fit.indexOf(noted) >= SHORTCUTS_BEFORE_TILE) 1 else 0

/** The first [n] of [fit], except that [noted] always stays (in place of the last one); the order never changes (Codex P2). */
internal fun <T> keepShortcuts(fit: List<T>, noted: T?, n: Int): List<T> {
    val notedAt = if (noted == null) -1 else fit.indexOf(noted)
    return if (notedAt < n) fit.take(n) else fit.take(n - 1) + fit[notedAt]
}

/** What the task found (places, things) is in front unless Misura is at work or a sourced answer shows; a card docks under it. Home's screen and its atmosphere both ask this. */
private fun foundInFront(thinking: Boolean, found: Boolean, cited: Boolean) = !thinking && found && !cited

/** One timing for everything that gives way to a docked card (ease-out quint, as [M.ease]). */
private const val DOCK_MS = 360

/** Above what was found once a card is done: "✓ Sent to <name>." It comes and goes with the dock's timing. */
@Composable
private fun DoneLine(line: String?) = androidx.compose.animation.AnimatedVisibility(line != null,
    enter = androidx.compose.animation.expandVertically(tween(DOCK_MS, easing = M.ease)) + androidx.compose.animation.fadeIn(tween(DOCK_MS, easing = M.ease)),
    exit = androidx.compose.animation.shrinkVertically(tween(DOCK_MS, easing = M.ease)) + androidx.compose.animation.fadeOut(tween(DOCK_MS, easing = M.ease))) {
    var shown by remember { mutableStateOf("") }
    if (line != null) shown = line
    Text(shown, style = ST.step, modifier = Modifier.padding(horizontal = M.gutter - M.m).padding(bottom = M.p))
}

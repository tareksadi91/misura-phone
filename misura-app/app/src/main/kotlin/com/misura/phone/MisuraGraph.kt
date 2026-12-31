package com.misura.phone

import android.content.Context
import com.misura.phone.store.privateString
import com.misura.core.exec.Controller
import com.misura.core.exec.Hand
import com.misura.core.inbox.Router
import com.misura.phone.hands.HiddenChatHand
import com.misura.phone.hidden.HiddenInput
import com.misura.phone.hidden.ScreenReader
import com.misura.phone.hidden.ShizukuHiddenScreen
import com.misura.phone.hidden.TestChatScript
import kotlinx.coroutines.launch
import com.misura.phone.hands.NotificationReplyHand
import com.misura.phone.notify.MisuraListener
import com.misura.phone.notify.ProblemAlert
import com.misura.core.agent.Agent
import com.misura.phone.glyph.glyphLights
import com.misura.phone.glyph.watchedBy
import com.misura.phone.brain.*
import com.misura.phone.store.MisuraDb
import com.misura.phone.store.RoomInboxStore
import com.misura.phone.store.INBOX_RETENTION_MS
import com.misura.phone.store.RoomSessionStore
import com.misura.phone.store.RoomTaskStore
import com.misura.phone.store.RoomTripFactStore
import com.misura.phone.work.WorkingService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** One controller per process, on an app-lifetime scope. */
object MisuraGraph {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + com.misura.phone.store.storageFailureHandler)
    lateinit var db: MisuraDb; private set
    lateinit var tasks: RoomTaskStore; private set
    lateinit var inbox: RoomInboxStore; private set
    lateinit var sessions: RoomSessionStore; private set
    lateinit var tripFacts: com.misura.phone.store.RoomTripFactStore; private set
    /** The configured main model for one-off reads outside any turn (trip facts, the line announcing a message). */
    lateinit var sideBrain: com.misura.core.agent.Brain; private set
    /** Home's habit widgets (18 Dec): store, listened time, covers. */
    lateinit var widgets: com.misura.phone.widget.Widgets; private set
    /** The owner's own Spotify login (personal Web API use, owner 21 Dec); the tool is offered only while connected. */
    lateinit var spotify: com.misura.phone.spotify.SpotifyAuth; private set
    /** The run trace, debug builds only (read by DebugReceiver `cmd trace`). */
    var traceStore: com.misura.phone.store.TraceStore? = null; private set
    lateinit var controller: Controller; private set
    lateinit var router: Router; private set
    lateinit var agent: Agent; private set
    /** The owner's own Markdown files from a private repo (debug builds only; null in release). */
    var references: com.misura.phone.brain.References? = null; private set
    /** Debug builds only, with [references]: the one notebook (its lock must be the only one); Home's Notes screens read and edit through it. */
    var notebook: com.misura.phone.brain.Notebook? = null; private set
    /** The realtime voice's way to the agent (debug builds declare the service). */
    internal val voice = com.misura.phone.voice.live.VoiceWork(scope, { agent }, { sessions.load(it) }, { sessions.turns(it) },
        about = { voiceAbout() }, index = { references?.indexHead(com.misura.phone.voice.live.VOICE_INDEX_MAX) },
        // A spoken yes approves and sends through the controller, as Home's Send does (foundation step 3b).
        sends = { if (::controller.isInitialized) com.misura.core.voice.ControllerVoiceSends(tasks, controller) else null },
        // The list made in the background; each conversation takes the one in hand and asks for a fresh one for the next.
        words = { voiceWordsNow() })
    /** Names for the voice's transcriber, from the owner's data (debug builds: the voice is debug-only). */
    @Volatile private var voiceWords: List<String> = emptyList()
    private fun refreshVoiceWords() {
        if (!BuildConfig.DEBUG || !::appCtx.isInitialized || !::shortcuts.isInitialized) return
        scope.launch(Dispatchers.IO) { runCatching {
            // Places from the last conversations first (the names misheard on walks), then starred contacts, then Home shortcut titles.
            val places = sessions.recent(20).flatMap { s -> com.misura.core.agent.placeFacts(sessions.turns(s.id)).values.map { it.label } }
            voiceWords = com.misura.phone.voice.live.voiceKeywords(places to 20, com.misura.phone.hands.starredContacts(appCtx) to 12, shortcuts.all().map { it.title } to 8)
            android.util.Log.i("MisuraVoice", "keywords n=${voiceWords.size}") // a count, never the names
        } }
    }
    /** The list in hand (the headset conversation and the Essential Key both read it here), and a fresh one asked for the next. */
    internal fun voiceWordsNow(): List<String> = voiceWords.also { refreshVoiceWords() }
    /** The OpenAI key the Essential Key's transcriber uses, read at each press (a key added in Setup counts at once); null = Android's recogniser. */
    internal fun transcribeKey(): String? = credentials.voiceKey()
    /** Who the owner is, short, for the voice's prompt (debug builds; set in init). */
    @Volatile private var voiceAbout: () -> String? = { null }
    /** Kept Home shortcuts: one store, shared by the shortcut tool and Home. */
    lateinit var shortcuts: com.misura.phone.shortcut.ShortcutStore; private set
    /** The one owner of every shortcut mutation (store write + pins). */
    lateinit var shortcutKeeper: com.misura.phone.shortcut.ShortcutKeeper; private set
    /** The launcher's published shortcuts and target checks (the app list's Home items). */
    lateinit var shortcutTargets: com.misura.phone.shortcut.ShortcutTargets; private set
    private lateinit var credentials: com.misura.phone.setup.CredentialSettings
    /** Who speaks, with the keys stored now; null = no voice key. Reads the Google sign-in lazily ([com.misura.phone.voice.live.VoiceCodec.headers]). */
    /** The OpenAI key the voice conversation uses, for speaking outside a conversation (navigation turns); null when the voice is not OpenAI. */
    internal fun openAiVoiceKey(): String? = if (credentials.voice() == com.misura.phone.setup.VoiceProvider.OPENAI) credentials.voiceKey() else null
    internal fun voiceCodec(): com.misura.phone.voice.live.VoiceCodec? = when (credentials.voice()) {
        // The prompt with who the owner is: the one VoiceWork made when this conversation opened (VoiceLink opens it before the socket).
        com.misura.phone.setup.VoiceProvider.OPENAI -> credentials.voiceKey()?.let { com.misura.phone.voice.live.OpenAiVoice(it, instructions = { voice.instructions }, keywords = { voice.keywords }) }
        com.misura.phone.setup.VoiceProvider.GEMINI -> { val google = credentials.googleAccess(); runCatching { com.misura.phone.voice.live.GeminiVoice({ checkNotNull(google.tokens.token()) { "no token" } }, google.project, instructions = { voice.instructions }) }.getOrNull() }
        null -> null
    }
    /** Place photos sized for the 3a's cards. */
    val photoLoader: com.misura.phone.screen.PhotoLoader = { place, photo ->
        kotlinx.coroutines.withContext(Dispatchers.IO) { credentials.googleAccess().photos.bitmap(place.id, photo, 800) }
    }
    /** Installed apps with a launcher icon, as (name, package), by name. */
    // ponytail: asked of the package manager on every read (a few ms); cache on PACKAGE_ADDED/REMOVED if it ever shows in a profile.
    val apps: List<Pair<String, String>> get() = appCtx.packageManager.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0)
        .map { it.loadLabel(appCtx.packageManager).toString() to it.activityInfo.packageName }.filter { it.second != appCtx.packageName }.distinctBy { it.second }.sortedBy { it.first.lowercase() }
    private lateinit var appCtx: Context
    val hands = mutableListOf<Hand>()
    /** Anything that opens [pkg] lets go of the general hand's parked screen on it (set once the hand exists). */
    @Volatile private var parkedApp: suspend (String) -> Unit = {}
    /** Open an app: a screen parked on it comes to the main screen instead of the app being launched again (see UseApp.bringParked). */
    @Volatile var bringParked: suspend (String) -> Boolean = { false }

    /** Starts an app's launch screen for [openTarget]; a seam so a test can make the launch fail (debug builds only; the setter is a no-op in release). */
    @Volatile internal var appOpener: (Context, String) -> Boolean = { c, p -> com.misura.phone.hands.openApp(c, p) }
        set(v) { if (BuildConfig.DEBUG) field = v } // release dispatch stays bound to the real opener

    /**
     * Opens a shortcut's direct target for the user (Home tap, app sheet): the parked-screen handoff first, then the destination. Never touches the
     * approval gate or the controller, so opening cannot consume or answer a pending approval. False = it did not open.
     */
    suspend fun openTarget(ctx: Context, target: com.misura.core.shortcut.Target): Boolean =
        com.misura.phone.shortcut.ShortcutLauncher(ctx, openApp = appOpener).open(target) { bringParked(it) }

    /** Resolves the handler first and pins it, so a protected app is never the one that opens; Android's chooser is left to the owner. Opens map links and web cards' pages. */
    internal fun openDirections(app: Context, url: String) {
        val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val pm = app.packageManager
        val default = checkNotNull(pm.resolveActivity(i, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName) { "no handler" }
        // No default (Android's chooser): take the first allowed candidate instead of letting the chooser offer a protected one.
        val owner = if (default != "android") default
            else pm.queryIntentActivities(i, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.firstOrNull { com.misura.phone.access.AppAccess.allows(it) }
                ?: throw SecurityException("every app that opens this link is blocked for Misura")
        com.misura.phone.access.AppAccess.refusal(owner)?.let { throw SecurityException(it) }
        app.startActivity(i.setPackage(owner))
    }

    private lateinit var routeLearning: com.misura.phone.hands.RouteLearning
    @Synchronized fun init(ctx: Context) {
        if (::controller.isInitialized) return
        val app = ctx.applicationContext
        appCtx = app
        com.misura.phone.access.AppAccess.init(app)
        com.misura.phone.hidden.HiddenSize.init(app)
        if (BuildConfig.DEBUG || BuildConfig.DIAGNOSTICS) com.misura.phone.hidden.hiddenTiming = { android.util.Log.i("MisuraTiming", it) }
        db = MisuraDb.open(app); tasks = RoomTaskStore(db); inbox = RoomInboxStore(db); sessions = RoomSessionStore(db, java.io.File(app.filesDir, "items"))
        hands += NotificationReplyHand({ MisuraListener.instance })
        hands += NotificationReplyHand({ MisuraListener.instance }, channel = "whatsapp", pkg = "com.whatsapp")
        hands += NotificationReplyHand({ MisuraListener.instance }, channel = "testchat", pkg = "com.misura.testapp")
        // Fallback when there is no notification to reply to: the hidden screen.
        val hidden = ShizukuHiddenScreen(app)
        hands += HiddenChatHand(hidden, ScreenReader, HiddenInput, "testchat", "com.misura.testapp", TestChatScript(hidden, ScreenReader), app.getSharedPreferences("hidden_baselines", Context.MODE_PRIVATE), onOpening = { parkedApp(it) })
        // A message the general hand typed and stopped before Send: pressed by this hand on that same screen (foundation step 2).
        // The run trace (debug builds, SYSTEM.md 11 Dec): the agent's turn and call events plus the hand's reviewed, word-free step lines, sealed on disk for 7 days.
        val trace = if (BuildConfig.DIAGNOSTICS) com.misura.phone.store.TraceStore(java.io.File(app.filesDir, "trace"), com.misura.phone.store.StorageCipher.shared, scope).also { traceStore = it } else null
        // The phone's media sessions Misura may touch (notification access, App control): the media tool, and a finding run pausing what its tap started.
        val mediaSessions = com.misura.phone.media.MediaTool.sessions(app, android.content.ComponentName(app, MisuraListener::class.java)) { p ->
            com.misura.phone.notify.NotificationAccess(app).allows(p) && com.misura.phone.access.AppAccess.allows(p) }
        val useApp = com.misura.phone.hands.UseApp(hidden, ConfiguredHandBrain, { apps }, log = { line -> if (BuildConfig.DEBUG || BuildConfig.DIAGNOSTICS) android.util.Log.i("MisuraAgent", line)
            if (line.startsWith("use_app ")) trace?.record(com.misura.core.agent.TraceEvent.Hand(com.misura.phone.hands.UseApp.HAND_SESSION.get(), System.currentTimeMillis(), com.misura.phone.hands.UseApp.traceLine(line))) }, filesDir = app.filesDir, scope = scope,
            // One location read per near run (a fresh warm fix when Misura was opened, else one read): its city, the pins and the map's dot.
            here = { com.misura.phone.brain.PhoneLocation.now(app) }, whereNow = { at -> at?.let { com.misura.phone.brain.PhoneLocation.city(app, it) } },
            // Item 7: map pins for near-me finds through the turn's own Google route (as find_places); no Google access = no lookup.
            pins = com.misura.phone.brain.routedPins(),
            // Any app's media players (walk 15 Dec): one more after a hand's tap = that tap opened media, which can end a live conversation.
            mediaPlayers = { app.getSystemService(android.media.AudioManager::class.java)?.activePlaybackConfigurations
                ?.count { it.audioAttributes.usage == android.media.AudioAttributes.USAGE_MEDIA } ?: 0 },
            appPlaying = { pkg -> mediaSessions().firstOrNull { it.pkg == pkg && it.playing }?.let { it.title.orEmpty() } },
            appSession = { pkg -> mediaSessions().any { it.pkg == pkg } },
            pauseApp = { pkg -> mediaSessions().filter { it.pkg == pkg && it.playing }.forEach { it.pause() } })
        parkedApp = useApp::beforeHiddenOpen; bringParked = useApp::bringParked
        hands += com.misura.phone.hands.AppSendHand(useApp, app.getSharedPreferences("app_send_evidence", Context.MODE_PRIVATE))
        controller = Controller(tasks, hands, System::currentTimeMillis, scope).apply {
            onLiveChanged = { n -> if (n > 0) WorkingService.start(app) else WorkingService.idle(app) }
            // A failed send: its Problems alert replaces the session's "needs your OK".
            onProblem = { t -> ProblemAlert.show(app, t); com.misura.phone.notify.SessionAlerts.sendFailed(app, scope, t.id, sessions::sessionForTask) }
        }
        val brainPrefs = app.getSharedPreferences("brain", Context.MODE_PRIVATE)
        spotify = com.misura.phone.spotify.SpotifyAuth(app.getSharedPreferences("spotify", Context.MODE_PRIVATE))
        // Playback of whatever already plays, through the phone's media sessions (no account): Misura's own app blocks apply.
        val mediaTool = com.misura.phone.media.MediaTool(mediaSessions, refusal = com.misura.phone.access.AppAccess::refusal)
        val spotifyTool = com.misura.phone.spotify.SpotifyTool(spotify, launch = {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { com.misura.phone.hands.openApp(app, "com.spotify.music") }
        }, refusal = { com.misura.phone.access.AppAccess.refusal("com.spotify.music") })
        credentials = com.misura.phone.setup.CredentialSettings(brainPrefs)
        if (BuildConfig.DEBUG) voiceAbout = { com.misura.phone.brain.aboutWithNotes(brainPrefs.privateString(com.misura.phone.debug.ABOUT_KEY), com.misura.phone.brain.notes(brainPrefs), max = com.misura.phone.voice.live.VOICE_ABOUT_MAX, notesRoom = 700) }
        if (BuildConfig.DEBUG) references = com.misura.phone.brain.References(java.io.File(app.filesDir, "references"), brainPrefs, System::currentTimeMillis,
            com.misura.phone.brain.ZipDownload()::fetch).also { refs -> scope.launch { refs.refresh() } } // on start, in the background: nothing waits for it
        val routes = ModelRoutes(credentials::route)
        val places = RouteTool(FindPlaces(TokenProvider { null }, { "" })) { ctx -> FindPlaces(ctx.google.tokens, { ctx.google.project }, here = { com.misura.phone.brain.PhoneLocation.now(app) }) }
        val lookup = RouteTool(LookUp(TokenProvider { null }, { "" }), ::LookUp)
        ScreenReader.userOpened = useApp::appOpened
        val calendar = com.misura.phone.hands.Calendar(app)
        // A turn can hold a first call (60 s), a hand run (150 s budget + 30 s grace) and the final call (60 s) = 300 s; the 90 s default cut it off.
        // ponytail: a fixed sum; a real fix would give the hand the time that is left.
        val (alertSettled, allSent) = com.misura.phone.notify.SessionAlerts.hooks(app, sessions, scope) { ids ->
            ids.any { tasks.load(it)?.state == com.misura.core.task.TaskState.NEEDS_APPROVAL } }
        com.misura.phone.routine.Routines.init(app, start = { text, origin, deny -> agent.start(text, origin, deny) })
        val settled = { s: com.misura.core.agent.Session -> alertSettled(s); com.misura.phone.routine.Routines.settled(s) }
        val routineTool = com.misura.phone.routine.RoutineTool(com.misura.phone.routine.Routines.store, changed = { com.misura.phone.routine.Routines.resync() },
            runNow = { r -> com.misura.phone.routine.Routines.run(r, manual = true) }, launch = { work -> scope.launch { work() } })
        val appLabel = { pkg: String -> runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg) }
        // Steps as Home shows them (a send follows its task), so only a confirmed send counts as a run that worked.
        shortcuts = com.misura.phone.shortcut.ShortcutStore(app)
        val shortcutLauncher = com.misura.phone.shortcut.ShortcutLauncher(app)
        shortcutKeeper = com.misura.phone.shortcut.ShortcutKeeper(shortcuts, pins = shortcutLauncher)
        shortcutTargets = shortcutLauncher
        // A Spotify link counts only from the owner's own words in that conversation: turns stored with origin OWNER (never a saved
        // shortcut's or routine's prompt, a debug ask, a card tap or a tool result stored as "user").
        val shortcutTool = com.misura.phone.shortcut.ShortcutTool(shortcuts, shortcutKeeper,
            com.misura.phone.shortcut.controllerSteps(sessions, tasks::load, controller::isChecking), appLabel,
            targets = shortcutLauncher, ownerWords = { id -> com.misura.core.agent.ownerUtterances(sessions.turns(id)) }, installedApps = { apps },
            // One read per capture, through the shell user (Shizuku): "<set at>\n<text>". What Misura itself pasted is not a copy (HiddenInput.pasted).
            copied = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.misura.phone.hidden.ShizukuBridge.bind(app).readClip() }
                ?.let { c -> c.substringBefore('\n').toLongOrNull()?.let { com.misura.phone.shortcut.ShortcutTool.Copied(c.substringAfter('\n'), it) } }
                ?.takeIf { it.text != com.misura.phone.hidden.HiddenInput.pasted } })
        // Home widgets phase 2 (18 Dec): make_widget offers a pick card; its Add tap keeps the habit in the widget store.
        val widgetStore = com.misura.phone.widget.RoomWidgetStore(db)
        val makeWidget = com.misura.phone.widget.MakeWidgetTool(widgetStore, installed = { p -> runCatching { app.packageManager.getPackageInfo(p, 0) }.isSuccess },
            refusal = com.misura.phone.access.AppAccess::refusal)
        val gates = cardGates(calendar, routineTool, shortcutTool, useApp, makeWidget)
        // Debug builds only: the owner's notes and reference files, one shared notebook (its lock must be the only one).
        notebook = references?.let { com.misura.phone.brain.Notebook(brainPrefs, System::currentTimeMillis) }
        val memory = references?.let { refs -> notebook!! to refs }
        // Apps people were reached in, learned from confirmed sends only (foundation step 4).
        val routeHints = com.misura.phone.hands.RouteHints(app.getSharedPreferences("route_hints", Context.MODE_PRIVATE))
        routeLearning = com.misura.phone.hands.RouteLearning(sessions::sessionForTask, sessions::turns, tasks, routeHints)
        val drafter = com.misura.phone.hands.ChatDrafter({ MisuraListener.instance?.chatsAll().orEmpty() },
            appLabel, tasks, controller, System::currentTimeMillis, { MisuraListener.instance?.chatPackages().orEmpty() }, installedApps = { apps }, hints = routeHints)
        useApp.prepareSend = drafter::prepared // a message typed in an app and stopped before Send becomes a task like a draft
        val lights = if (BuildConfig.DEBUG) glyphLights(app, scope) else null
        // The Agent's saves pass the lights on their way: a session working or not (the lights' "working").
        val agentSessions = lights?.let { sessions.watchedBy(it) } ?: sessions
        // read_listings: one word-free line per read and pick (host, shape, counts, why-codes; never page words), to logcat and the run trace.
        val shopLog: (String) -> Unit = { line -> if (BuildConfig.DEBUG || BuildConfig.DIAGNOSTICS) android.util.Log.i("MisuraAgent", line); trace?.record(com.misura.core.agent.TraceEvent.Hand(null, System.currentTimeMillis(), line)) }
        agent = Agent(agentSessions, ConfiguredBrain, listOf(com.misura.phone.notify.ReadNotifications(app), places, lookup, com.misura.phone.brain.Remember(brainPrefs)) + (memory?.let { (notebook, refs) -> listOf(com.misura.phone.brain.NoteTool(notebook), com.misura.phone.brain.RecallTool(notebook, refs)) } ?: emptyList()) + listOf(useApp, com.misura.phone.hands.OpenApp(app, { apps }) { bringParked(it) }, calendar, com.misura.phone.hands.Clock(app, useApp::beforeHiddenOpen), com.misura.phone.hands.Contacts(app), com.misura.core.agent.Directions({ url -> openDirections(app, url) }, guide = com.misura.phone.nav.Guides, times = com.misura.phone.brain.routedTravelTimes(app)), routineTool, shortcutTool, makeWidget, mediaTool, spotifyTool) + com.misura.phone.brain.shopTools(app.filesDir, log = shopLog), System::currentTimeMillis, scope, trace = trace ?: com.misura.core.agent.TraceSink.NONE, turnTimeoutMs = 720_000, /* 11 Dec: room for two full app runs (300 s each, while they keep finding things) and the model calls around them */ callTimeoutMs = 60_000, // the call after a long app run carries its items and was timing out at 30 s on a slow evening
            // Each turn also starts the phone's location read (11 Dec): by the time a near-me search asks, it has had the model call's seconds too.
            turnContext = { com.misura.phone.brain.PhoneLocation.warm(app, scope); routes.capture() },
            // Matching notes and reference excerpts, per model call; a refresh starts in the background when the last one is over 30 minutes old and the turn never waits for it.
            context = { words -> memory?.let { (notebook, refs) -> refs.refreshIfStale(scope); runCatching { com.misura.phone.brain.memoryContext(words, notebook, refs) }.getOrDefault("") }.orEmpty() },
            onSettled = voice.joined(settled), onAllSent = allSent, // result / needs-you alerts (SYSTEM §5 M3)
            unavailableTools = { val route = ModelRouteContext.current().route
                (if (route.googleAvailable) emptySet() else setOf("find_places", "show_places", "directions")) + com.misura.phone.brain.shopUnavailable(route) +
                    (if (spotify.connected()) emptySet() else setOf("spotify")) },
            openUrl = { url -> openDirections(app, url) },
            // Route to the card's owner by its id prefix (CardGates): use_app's no also drops its parked screen.
            onChoose = gates.onChoose, onStopped = gates.onStopped, chooseNote = gates.chooseNote,
            // Who the user is: their own briefing when one was put on the phone, else the built-in lines.
            about = { com.misura.phone.brain.aboutWithNotes(brainPrefs.privateString(com.misura.phone.debug.ABOUT_KEY), com.misura.phone.brain.notes(brainPrefs)) },
            device = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}",
            onProblem = { s, why -> ProblemAlert.showSession(app, s.id, why) }, onStep = { if (BuildConfig.DEBUG || (BuildConfig.DIAGNOSTICS && " failed: " !in it)) android.util.Log.i("MisuraAgent", it) }, // fast builds: counts and timings only (failure lines can carry error text)
            drafter = drafter)
        // A list moves on wherever you are: the next message is drafted while you're on home, and its row says who it's for.
        controller.onSent = reportSends(agent, tasks, scope) { t -> routeLearning.sent(t) }
        // ponytail: everyone counts as a person and "?" means a question, until the model classifies (Plan 2).
        router = Router(inbox, isPerson = { true }, asksSomething = { '?' in it.text }, maxAgeMs = INBOX_RETENTION_MS)
        // Trip facts (16 Dec): a trip app's notification naming a calendar trip gets one model read, on the configured main model, outside any turn.
        tripFacts = RoomTripFactStore(db)
        val tripCalendar = com.misura.phone.nextup.NextUpCalendar(app)
        sideBrain = object : com.misura.core.agent.Brain {
            override suspend fun next(system: String, turns: List<com.misura.core.agent.Turn>, tools: List<com.misura.core.agent.ToolSpec>) =
                kotlinx.coroutines.withContext(routes.capture()) { ConfiguredBrain.next(system, turns, tools) }
        }
        val tripBrain = sideBrain
        val tripFeed = com.misura.phone.nextup.TripFactFeed(com.misura.core.nextup.TripFactReader(tripBrain, tripCalendar::events, tripFacts, System::currentTimeMillis,
            log = { if (BuildConfig.DEBUG || BuildConfig.DIAGNOSTICS) android.util.Log.i("MisuraAgent", it) }), scope)
        MisuraListener.onShown = tripFeed::posted
        // Habit widgets (18 Dec): listened time from media sessions, read through the listener's access; done is recorded as soon as it is seen.
        val seenEvents = com.misura.phone.widget.SeenEvents(app) // the gym check-in (23 Dec)
        com.misura.phone.widget.AppEventWatch.events = seenEvents
        widgets = com.misura.phone.widget.Widgets(widgetStore, com.misura.phone.widget.MediaTallies(app), com.misura.phone.widget.CoverArt(app, keepAlways = { widgets.keptApps }), seenEvents)
        // A new event (a check-in) changes which widget shows: Home reads again.
        scope.launch { seenEvents.changes.collect { widgets.evidenceChanged() } }
        // Apps' own widgets read for habit tiles (23 Dec): a new read changes the tile's line, cover or done.
        widgets.hosted = com.misura.phone.widget.HostedWidgets(app, widgets.art) { widgets.recordEvidence(scope) }
        val media = com.misura.phone.widget.MediaWatcher(app, widgets.tallies, widgets.art, widgets::wanted, onChange = { widgets.recordEvidence(scope) })
        widgets.watcher = media
        val listener = android.content.ComponentName(app, MisuraListener::class.java)
        MisuraListener.onConnection = { up -> if (up) media.connect(listener) else media.disconnect() }
        scope.launch { runCatching { widgets.current(System.currentTimeMillis(), java.time.ZoneId.systemDefault()) }; if (MisuraListener.instance != null) media.connect(listener) }
        MisuraListener.onCaptured = { sbn, c ->
            scope.launch {
                // Every message is routed; only the newest one worth hearing is announced (a chat update can carry unseen older lines, Codex P2).
                c.msgs.filter { m -> runCatching { router.route(m, System.currentTimeMillis()) }.getOrNull()?.let { com.misura.phone.voice.live.Announce.worthHearing(it, m) } == true }
                    .maxByOrNull { it.sentAt }?.let { com.misura.phone.voice.live.Announce.hook?.invoke(sbn, it) }
            }
        }
        refreshVoiceWords()
    }
}

/**
 * What a confirmed send does: [also] (route learning), then the agent hears of it, so a list moves on wherever you are; once every
 * message on its card went out. The screen no longer reports sends itself (16 Dec); device tests wire this same function.
 */
fun reportSends(agent: com.misura.core.agent.Agent, tasks: com.misura.core.exec.TaskStore, scope: kotlinx.coroutines.CoroutineScope,
    also: suspend (com.misura.core.task.Task) -> Unit = {}): (com.misura.core.task.Task) -> Unit = { t ->
    scope.launch { runCatching { also(t) }; agent.taskSent(t.id) { id -> tasks.load(id)?.state.let { it == com.misura.core.task.TaskState.DONE || it == com.misura.core.task.TaskState.WAITING } } }
}

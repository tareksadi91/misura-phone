package com.misura.phone.setup

import android.Manifest
import com.misura.phone.access.AppAccess
import com.misura.phone.access.ProtectedApps
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.font.FontWeight
import com.misura.phone.store.privateString
import com.misura.phone.store.putPrivateString
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.misura.phone.cards.*
import com.misura.phone.brain.*
import com.misura.phone.hidden.ShizukuBridge
import com.misura.phone.notify.MisuraListener
import com.misura.phone.notify.NotificationAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/** No secret prefill, saved-instance-state keys, agent calls or screenshots. */
class SetupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val credentials = CredentialSettings(getSharedPreferences("brain", Context.MODE_PRIVATE))
        setContent { SetupScreen(this, credentials) { finish() } }
    }
}

@Composable
fun SetupScreen(activity: ComponentActivity, settings: CredentialSettings, onDone: () -> Unit) {
    var credentialStatus by remember(settings) { mutableStateOf<CredentialStatus?>(null) }
    var phoneStatus by remember(activity) { mutableStateOf<PhoneStatus?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val access = remember(activity) { NotificationAccess(activity) }
    remember(activity) { AppAccess.init(activity) }
    val native = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    LaunchedEffect(settings) {
        credentialStatus = withContext(Dispatchers.IO) { settings.status() }
    }
    LaunchedEffect(activity, refresh) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val generation = refresh
                val next = withContext(Dispatchers.IO) { readPhoneStatus(activity, access) }
                if (generation == refresh) phoneStatus = next
                delay(1000)
            }
        }
    }
    val saved = credentialStatus
    val phone = phoneStatus
    if (saved == null || phone == null) {
        MisuraSurface {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(M.gutter), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Misura settings", style = ST.said, modifier = Modifier.semantics { heading() })
                Text("Loading settings…", style = ST.nav)
            }
        }
        return
    }
    // Secrets deliberately use remember, never rememberSaveable or a Bundle.
    var sa by remember { mutableStateOf("") }
    var providerChoice by remember { mutableStateOf(saved.provider) }
    val provider = providerChoice
    var model by remember(provider) { mutableStateOf(provider?.let { saved.models[it] }.orEmpty()) }
    var apiKey by remember(provider) { mutableStateOf("") }
    var searchChoice by remember { mutableStateOf(saved.search) }
    val search = searchChoice
    var searchKey by remember(search) { mutableStateOf("") }
    var project by remember { mutableStateOf(saved.project) }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun open(intent: Intent) {
        try { native.launch(intent) }
        catch (_: RuntimeException) { message = "Android could not open this setting." }
    }

    var page by rememberSaveable { mutableStateOf(Page.MAIN) }
    BackHandler(enabled = page != Page.MAIN) { page = Page.MAIN; message = null }
    fun connectShizuku() {
        try {
            if (!phone.shizukuOn && Shizuku.pingBinder()) Shizuku.requestPermission(ShizukuBridge.PERMISSION_REQUEST)
            else activity.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")?.let { open(it) }
                ?: run { message = "Install and start Shizuku with wireless debugging, then return here." }
        } catch (_: RuntimeException) { message = "Start Shizuku, then try again." }
    }
    fun askHome() {
        val roles = activity.getSystemService(RoleManager::class.java)
        open(if (roles.isRoleAvailable(RoleManager.ROLE_HOME)) roles.createRequestRoleIntent(RoleManager.ROLE_HOME) else Intent(Settings.ACTION_HOME_SETTINGS))
    }
    val headphonesShown = com.misura.phone.BuildConfig.DEBUG
    // What Misura needs and does not have, in one place: the first thing the main page shows (owner, 10 Dec). Optional access
    // (location, contacts and calendar) is not "missing"; it lives on the Phone access page.
    val missing = buildList<Triple<String, String, () -> Unit>> {
        if (!saved.configured) add(Triple("Model and keys", "Add a model key", { page = Page.MODEL }))
        if (!phone.notificationOn) add(Triple("Notification access", "Off", { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }))
        if (!phone.accessibilityOn) add(Triple("App control", "Off", { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }))
        if (!phone.shizukuOn) add(Triple("Shizuku", "Not connected", ::connectShizuku))
        if (!phone.homeOn) add(Triple("Home app", "Misura isn't Home", ::askHome))
        if (!phone.voiceAlerts) add(Triple("Voice and alerts", "Microphone or alerts off", { permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)) }))
        if (headphonesShown && !phone.headphones) add(Triple("Headphones", "Needs Bluetooth", { permissions.launch(com.misura.phone.voice.live.VoiceWork.NEEDED.toTypedArray()) }))
    }
    val phoneRequired = 5 + (if (headphonesShown) 1 else 0)
    val phoneMissing = missing.count { it.first != "Model and keys" }

    MisuraSurface {
        when (page) {
            Page.MAIN -> SettingsPage("Settings", null, null) {
                if (missing.isNotEmpty()) Group(null) {
                    missing.forEach { (what, why, fix) ->
                        SRow(what, sub = why, needsYou = true, onClick = fix, trailing = {
                            MButton(if (what == "Model and keys") "Set up" else "Allow", Kind.Forward, compact = true, onClick = fix)
                        })
                    }
                }
                message?.let { Text(it, style = ST.nav, modifier = Modifier.padding(horizontal = 6.u, vertical = 6.u).semantics { liveRegion = LiveRegionMode.Polite }) }
                Group("You") {
                    SRow("About you and what Misura learned", chevron = true, onClick = { page = Page.YOU })
                    // Notes exist in debug builds only (the graph has a notebook only then, as Home's "Notes ›" link).
                    com.misura.phone.MisuraGraph.notebook?.let { ShareAllNotesRow(it, { m -> message = m }) { md -> com.misura.phone.screen.shareNotes(activity, md) } }
                }
                Group("Routines", note = if (phone.routines.isEmpty()) "None yet. Ask Misura to add one." else null) {
                    phone.routines.forEach { r ->
                        var open by remember(r.id) { mutableStateOf(false) }
                        // Title and when only, as the card that saved it (15 Dec): the request's words stay stored, not shown.
                        SRow(r.title, value = com.misura.phone.routine.describe(r.trigger as com.misura.core.routine.Trigger.Time).replaceFirstChar { it.uppercase() },
                            onClick = { open = !open }, trailing = if (!open) null else ({
                                MButton("Remove", Kind.Secondary, compact = true) {
                                    com.misura.phone.MisuraGraph.scope.launch {
                                        val ok = runCatching { com.misura.phone.routine.RoutineStore(activity).remove(r.id); com.misura.phone.routine.Routines.reconcile() }.isSuccess
                                        withContext(Dispatchers.Main) { if (ok) refresh++ else message = "Could not remove the routine." }
                                    }
                                }
                            }))
                    }
                }
                // Home widgets (18 Dec): one row; the page behind it lists every widget with an on/off switch (off = kept, never shows).
                Group(null) { WidgetsRow(activity) { page = Page.WIDGETS } }
                // A phone whose side key Misura has seen (the Essential Key on Nothing phones): hold talks, a double press runs one kept shortcut.
                if (com.misura.phone.hidden.SideKey.seen) {
                    val kept = remember { runCatching { com.misura.phone.MisuraGraph.shortcuts.all() }.getOrDefault(emptyList()) }
                    var chosen by remember { mutableStateOf(com.misura.phone.hidden.SideKey.double(activity)) }
                    SideKeyGroup(kept, chosen) { chosen = it; com.misura.phone.hidden.SideKey.setDouble(activity, it) }
                }
                // Headphone voice is in debug builds only (as "Headphone conversations"); the announcer comes with it (30 Dec).
                if (headphonesShown) {
                    var announce by remember { mutableStateOf(com.misura.phone.voice.live.Announce.on(activity)) }
                    Group("Headphones", note = if (announce) "Misura says who a message is from. Press the AI key on your headphones to hear it."
                        else "Misura can tell you about new messages on your headphones.") {
                        SwitchRow("Announce notifications", announce) { on -> com.misura.phone.voice.live.Announce.set(activity, on); announce = on }
                    }
                }
                Group("Setup") {
                    SRow("Apps and notifications", chevron = true, onClick = { page = Page.APPS })
                    SRow("Phone access", value = if (phoneMissing == 0) "All on" else "${phoneRequired - phoneMissing} of $phoneRequired", chevron = true, onClick = { page = Page.PHONE })
                    SRow("Model and keys", value = provider?.label, chevron = true, onClick = { page = Page.MODEL })
                    val looks = remember { com.misura.phone.cards.Looks.available() }
                    if (looks.size > 1) {
                        var lookOpen by remember { mutableStateOf(false) }
                        Box {
                            SRow("Look", value = com.misura.phone.cards.Looks.current.label, chevron = true, onClick = { if (!saving) lookOpen = true })
                            DropdownMenu(lookOpen, onDismissRequest = { lookOpen = false }) {
                                looks.forEach { l -> DropdownMenuItem(text = { Text(l.label) }, onClick = {
                                    lookOpen = false
                                    com.misura.phone.cards.Looks.save(activity, l)
                                    activity.recreate()
                                }) }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.u))
                MButton("Done", Kind.Secondary, Modifier.fillMaxWidth(), enabled = saved.configured && !saving, onClick = onDone)
            }
            Page.YOU -> SettingsPage("You", "Settings", { page = Page.MAIN }) { YouPage(activity) }
            Page.WIDGETS -> SettingsPage("Widgets", "Settings", { page = Page.MAIN }) { WidgetsPage(activity) { m -> message = m } }
            Page.PHONE -> SettingsPage("Phone access", "Settings", { page = Page.MAIN }) {
                Group(null) {
                    SRow("Notification access", value = if (phone.notificationOn) "On" else null, needsYou = !phone.notificationOn, chevron = true,
                        onClick = { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
                    SRow("App control", value = if (phone.accessibilityOn) "On" else null, needsYou = !phone.accessibilityOn, chevron = true,
                        onClick = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
                    SRow("Shizuku", value = if (phone.shizukuOn) "On" else "Connect", needsYou = !phone.shizukuOn, onClick = ::connectShizuku)
                    SRow("Home app", value = if (phone.homeOn) "On" else "Use Misura", needsYou = !phone.homeOn, onClick = ::askHome)
                    SRow("Voice and alerts", value = if (phone.voiceAlerts) "On" else "Allow", needsYou = !phone.voiceAlerts,
                        onClick = { permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)) })
                    if (headphonesShown) SRow("Headphone conversations", value = if (phone.headphones) "On" else "Allow", needsYou = !phone.headphones,
                        onClick = { permissions.launch(com.misura.phone.voice.live.VoiceWork.NEEDED.toTypedArray()) })
                }
                Text("Shizuku needs its own pairing and start.", style = ST.nav.copy(fontWeight = FontWeight(400)),
                    modifier = Modifier.padding(horizontal = 6.u).padding(top = 5.u))
                Group("Optional") {
                    SRow("Location for places near you", value = if (phone.location) "On" else "Allow",
                        onClick = { permissions.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)) })
                    SRow("Contacts and calendar", value = if (phone.contactsCalendar) "On" else "Allow",
                        onClick = { permissions.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALENDAR)) })
                }
                Text("Read only when you ask.", style = ST.nav.copy(fontWeight = FontWeight(400)),
                    modifier = Modifier.padding(horizontal = 6.u).padding(top = 5.u))
                message?.let { Text(it, style = ST.nav, modifier = Modifier.padding(6.u).semantics { liveRegion = LiveRegionMode.Polite }) }
            }
            Page.APPS -> SettingsPage("Apps and notifications", "Settings", { page = Page.MAIN }) {
                fun saveAccess(pkg: String, allowed: Boolean?) {
                    try { AppAccess.set(pkg, allowed); refresh++ }
                    catch (_: RuntimeException) { message = "Could not save app setting." }
                }
                val names = phone.blockable.map { (pkg, label) -> if (phone.blockable.count { it.second == label } > 1) "$label ($pkg)" else label }
                Group("Apps Misura can use", note = "Banking and payment apps start off. Password managers are never used.") {
                    phone.agentApps.forEach { row ->
                        SwitchRow(row.label, row.allowed) { on ->
                            // A known bank back on its default (off) is simply forgotten; any other app turned back on drops off the list.
                            saveAccess(row.pkg, if (on) (if (row.finance) true else null) else (if (row.finance) null else false))
                        }
                    }
                    if (names.isNotEmpty()) {
                        var blockOpen by remember { mutableStateOf(false) }
                        Box {
                            SRow("Block an app", value = "choose", chevron = true, onClick = { blockOpen = true })
                            // Two apps with the same name show their package; the pick is taken by position, so it always maps to the row's own package.
                            DropdownMenu(blockOpen, onDismissRequest = { blockOpen = false }) {
                                names.forEachIndexed { i, n -> DropdownMenuItem(text = { Text(n) }, onClick = {
                                    blockOpen = false
                                    phone.blockable.getOrNull(i)?.let { saveAccess(it.first, false) }
                                }) }
                            }
                        }
                    }
                }
                Group("Notifications", note = if (phone.apps.isEmpty()) "Apps show up here once they notify." else "Turn one off to stop Misura reading it.") {
                    phone.apps.forEach { (pkg, label) ->
                        SwitchRow(label, pkg !in phone.blocked) { on ->
                            try {
                                access.setBlocked(pkg, !on)
                                phoneStatus = phoneStatus?.let { current -> current.copy(blocked = if (on) current.blocked - pkg else current.blocked + pkg) }
                                refresh++
                            } catch (_: RuntimeException) { message = "Could not save notification setting." }
                        }
                    }
                }
                message?.let { Text(it, style = ST.nav, modifier = Modifier.padding(6.u).semantics { liveRegion = LiveRegionMode.Polite }) }
            }
            Page.MODEL -> SettingsPage("Model and keys", "Settings", { page = Page.MAIN }) {
                Column(Modifier.padding(horizontal = M.gutter - M.m), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Picker("Model provider", provider?.label ?: "Unsupported selection", ModelProvider.entries.map { it.label }, !saving) { label ->
                        providerChoice = ModelProvider.entries.first { it.label == label }
                    }
                    if (provider != null) {
                        Text("Model ID", style = ST.nav)
                        Field(model, { model = it }, "Model ID", singleLine = true)
                    }
                    if (provider != null && provider != ModelProvider.VERTEX) SecretField(apiKey, { apiKey = it }, "${provider.label} API key",
                        keyHint(provider in saved.apiKeys, provider in saved.unreadableApiKeys, "Enter ${provider.label} API key"), !saving)
                    if (provider != null && provider != ModelProvider.VERTEX) Text("Optional: a Google Cloud key makes place lookups faster.", style = ST.nav)
                    Text("Service-account JSON", style = ST.nav)
                    SecretField(sa, { sa = it }, "Service-account JSON", keyHint(saved.serviceAccount, saved.serviceAccountUnreadable, "Paste service-account JSON"), !saving)
                    Text("Vertex project", style = ST.nav)
                    Field(project, { project = it }, "Vertex project", singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii))
                    Text("Leave blank to use the key’s project.", style = ST.nav)
                    Picker("Web search", search?.label ?: "Unsupported selection", SearchProvider.entries.map { it.label }, !saving) { label ->
                        searchChoice = SearchProvider.entries.first { it.label == label }
                    }
                    Text("Optional. Providers may charge per search.", style = ST.nav)
                    // The owner's own Spotify developer app (personal use, owner 21 Dec): client ID once, then sign in through Spotify.
                    Text("Spotify client ID", style = ST.nav)
                    var spotifyId by remember { mutableStateOf(com.misura.phone.MisuraGraph.spotify.clientId.orEmpty()) }
                    var spotifyOn by remember { mutableStateOf(com.misura.phone.MisuraGraph.spotify.connected()) }
                    val spotifyScope = rememberCoroutineScope()
                    // Sign-in finishes in the browser: the row follows the live state, so Disconnect shows on return (Codex).
                    // ponytail: a 1 s poll while this page is open; a listener on the prefs if it ever matters.
                    LaunchedEffect(Unit) { while (true) { spotifyOn = com.misura.phone.MisuraGraph.spotify.connected(); kotlinx.coroutines.delay(1_000) } }
                    Field(spotifyId, { spotifyId = it }, "Spotify client ID", singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii))
                    Text("Optional. From your own app at developer.spotify.com, with Redirect URI ${com.misura.phone.spotify.SpotifyAuth.REDIRECT_HINT}. Needs Premium.", style = ST.nav)
                    if (spotifyOn) MButton("Disconnect Spotify", Kind.Secondary, Modifier.fillMaxWidth()) {
                        com.misura.phone.MisuraGraph.spotify.disconnect(); spotifyOn = false
                    } else MButton("Connect Spotify", Kind.Secondary, Modifier.fillMaxWidth(), enabled = spotifyId.isNotBlank()) {
                        // Scoped to this page: leaving Settings ends the sign-in and closes its listener (Codex).
                        spotifyScope.launch {
                            val r = com.misura.phone.MisuraGraph.spotify.connect(spotifyId, { url ->
                                runCatching { activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) } })
                            message = if (r.isSuccess) "Spotify connected." else "Spotify not connected: ${r.exceptionOrNull()?.message ?: "try again"}"
                        }
                    }
                    if (search != null && search != SearchProvider.NATIVE) SecretField(searchKey, { searchKey = it }, "${search.label} key",
                        keyHint(search in saved.searchKeys, search in saved.unreadableSearchKeys, "Enter ${search.label} key"), !saving)
                    // Debug builds only, like the voice itself (debug manifest).
                    if (com.misura.phone.BuildConfig.DEBUG && saved.voices.size > 1) Picker("Voice", saved.voice?.label ?: "choose", saved.voices.map { it.label }, !saving) { label ->
                        val v = saved.voices.first { it.label == label }
                        scope.launch {
                            try { credentialStatus = withContext(Dispatchers.IO) { settings.saveVoice(v); settings.status() } }
                            catch (e: IllegalArgumentException) { message = e.message } catch (e: IllegalStateException) { message = e.message }
                        }
                    }
                    if (provider == null || search == null) Text("Pick a supported provider and search service.", style = ST.nav)
                    // Save lights up only once something on this page changed (owner, 10 Dec); typed secrets always count as a change.
                    val edited = provider != saved.provider || search != saved.search || model != provider?.let { saved.models[it] }.orEmpty() ||
                        project != saved.project || apiKey.isNotEmpty() || sa.isNotEmpty() || searchKey.isNotEmpty()
                    MButton("Save keys", Kind.Commit, Modifier.fillMaxWidth(), enabled = provider != null && search != null && edited, working = saving) {
                        if (provider == null || search == null) return@MButton
                        val input = CredentialInput(provider, model, apiKey, sa, project, "", search, searchKey)
                        saving = true; message = null
                        scope.launch {
                            try {
                                credentialStatus = withContext(Dispatchers.IO) {
                                    settings.saveConfiguration(input)
                                    settings.status()
                                }
                                sa = ""
                                apiKey = ""
                                searchKey = ""
                                message = "Saved. Not tested yet."
                            } catch (e: IllegalArgumentException) { message = e.message }
                            catch (e: IllegalStateException) { message = e.message }
                            catch (e: RuntimeException) {
                                if (e is java.util.concurrent.CancellationException) throw e
                                message = "Could not save credentials. Try again."
                            }
                            finally { saving = false }
                        }
                    }
                    message?.let { Text(it, style = ST.nav, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                }
            }
        }
    }
}

private enum class Page { MAIN, YOU, WIDGETS, PHONE, APPS, MODEL }

@Composable
private fun SwitchRow(label: String, on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) {
    SRow(label, modifier = modifier.toggleable(on, role = Role.Switch, onValueChange = onChange), trailing = {
        Switch(on, onCheckedChange = null, colors = SwitchDefaults.colors(checkedThumbColor = M.ink, checkedTrackColor = M.orange,
            uncheckedThumbColor = M.text2, uncheckedTrackColor = M.sunk))
    })
}

/** Settings' one "Widgets" row: how many are on (Next up and each habit), and the page behind it. */
@Composable
private fun WidgetsRow(activity: ComponentActivity, onOpen: () -> Unit) {
    val w = com.misura.phone.MisuraGraph.widgets
    val nextUpOn = remember { com.misura.phone.nextup.NextUpHidden(activity).on }
    val tick by w.store.changes.collectAsState()
    val habits by produceState(emptyList<com.misura.core.widget.HabitRecord>(), tick) { value = runCatching { w.store.all() }.getOrDefault(value) }
    val on = habits.count { it.enabled } + if (nextUpOn) 1 else 0
    SRow("Widgets", value = if (on > 0) "$on on" else null, chevron = true, onClick = onOpen)
}

/** Settings → Widgets: Next up (a switch only, it can't be removed) and each habit (a switch; swipe the row to remove it, as "What Misura learned"). */
@Composable
private fun WidgetsPage(activity: ComponentActivity, onMessage: (String) -> Unit) {
    val w = com.misura.phone.MisuraGraph.widgets
    val nextUp = remember { com.misura.phone.nextup.NextUpHidden(activity) }
    var nextUpOn by remember { mutableStateOf(nextUp.on) }
    val tick by w.store.changes.collectAsState()
    val habits by produceState(emptyList<com.misura.core.widget.HabitRecord>(), tick) { value = runCatching { w.store.all() }.getOrDefault(value) }
    val scope = rememberCoroutineScope()
    fun save(block: suspend () -> Unit) = scope.launch { if (runCatching { block() }.isFailure) onMessage("Could not save the widget.") }
    Group("Widgets", note = if (habits.isEmpty()) null else "Swipe a widget to remove it.") {
        SwitchRow("Next up", nextUpOn) { on -> nextUp.on = on; nextUpOn = on }
        habits.forEach { h -> key(h.id) { // each row keeps its own swipe state: a removed row's collapse never passes to the next
            // A failed write throws inside SwipeTaskLine: the row springs back and the widget stays.
            com.misura.phone.screen.SwipeTaskLine("Remove", onRemove = { try { w.remove(h.id) } catch (e: Exception) { if (e is kotlinx.coroutines.CancellationException) throw e; onMessage("Could not save the widget."); throw e } }, bleed = 0.dp) { m ->
                SwitchRow(h.spec.title, h.enabled, modifier = m) { on -> save { w.store.update(h.id) { it.copy(enabled = on) } } }
            }
        } }
    }
}

/** "About you" (the briefing Misura reads on every call) and the facts it learned (read-only here: swipe to forget, correct by talking). */
@Composable
private fun YouPage(activity: ComponentActivity) {
    val prefs = remember(activity) { activity.getSharedPreferences("brain", Context.MODE_PRIVATE) }
    var about by remember { mutableStateOf<String?>(null) }
    var stored by remember { mutableStateOf<String?>(null) }
    var learned by remember { mutableStateOf<List<String>?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(prefs) {
        // Both are encrypted; read off the main thread like the keys.
        val (a, l) = withContext(Dispatchers.IO) { prefs.privateString(com.misura.phone.debug.ABOUT_KEY).orEmpty() to notes(prefs) }
        about = a; stored = a; learned = l
    }
    val text = about
    Group("About you", note = note ?: "Misura reads this with every request.") {
        if (text == null) SRow("Loading…")
        else Field(text, { about = it; note = null }, "About you", modifier = Modifier.fillMaxWidth().heightIn(min = 90.u, max = 170.u)) // a long briefing scrolls inside, the learned list stays in view
    }
    MButton("Save", Kind.Forward, Modifier.fillMaxWidth().padding(top = 8.u), enabled = text != null && text.trim() != stored?.trim() && !saving, working = saving) {
        val value = text ?: return@MButton
        saving = true
        scope.launch {
            note = try { withContext(Dispatchers.IO) { prefs.putPrivateString(com.misura.phone.debug.ABOUT_KEY, value.trim()) }; stored = value.trim(); "Saved." }
                catch (e: RuntimeException) { if (e is java.util.concurrent.CancellationException) throw e; "Could not save. Try again." }
            saving = false
        }
    }
    val facts = learned
    Group("What Misura learned", note = if (facts.isNullOrEmpty()) "Nothing yet." else "Swipe to forget. Tell Misura to correct one.") {
        facts?.forEach { line -> key(line) { // each row keeps its own swipe state: a removed row's collapse never passes to the next (Codex P2)
            com.misura.phone.screen.SwipeTaskLine("Forget", onRemove = {
                check(withContext(Dispatchers.IO) { forgetNote(prefs, line) }) { "not forgotten" }
                learned = learned.orEmpty() - line
            }, bleed = 0.dp) { m -> SRow(line.substringAfter(": "), value = line.substringBefore(": ", "").takeIf { it.length == 10 }?.let(::shortDate), modifier = m) }
        } }
    }
}

private fun shortDate(iso: String) = runCatching { java.time.LocalDate.parse(iso).format(java.time.format.DateTimeFormatter.ofPattern("d MMM")) }.getOrDefault(iso)

private data class CredentialStatus(
    val provider: ModelProvider?, val search: SearchProvider?, val models: Map<ModelProvider, String>,
    val project: String, val configured: Boolean, val serviceAccount: Boolean,
    val apiKeys: Set<ModelProvider>, val searchKeys: Set<SearchProvider>,
    val voices: List<VoiceProvider> = emptyList(), val voice: VoiceProvider? = null,
    val serviceAccountUnreadable: Boolean = false,
    val unreadableApiKeys: Set<ModelProvider> = emptySet(), val unreadableSearchKeys: Set<SearchProvider> = emptySet(),
)

/** A saved key the phone can no longer read must be entered again; saving blank over it is refused anyway. */
internal fun keyHint(saved: Boolean, unreadable: Boolean, empty: String) = when {
    unreadable -> "Can't read the saved key. Enter it again"
    saved -> "Saved; leave blank to keep"
    else -> empty
}

private fun CredentialSettings.status() = CredentialStatus(
    providerSelection(), searchSelection(), ModelProvider.entries.associateWith { model(it) }, project(), configured(),
    hasServiceAccount(), ModelProvider.entries.filter { it != ModelProvider.VERTEX && hasApiKey(it) }.toSet(),
    SearchProvider.entries.filter { it != SearchProvider.NATIVE && hasSearchKey(it) }.toSet(),
    voiceOptions(), voice(), serviceAccountUnreadable(),
    ModelProvider.entries.filter { it != ModelProvider.VERTEX && apiKeyUnreadable(it) }.toSet(),
    SearchProvider.entries.filter { it != SearchProvider.NATIVE && searchKeyUnreadable(it) }.toSet(),
)

private data class PhoneStatus(
    val notificationOn: Boolean, val accessibilityOn: Boolean, val homeOn: Boolean, val shizukuOn: Boolean,
    val voiceAlerts: Boolean, val location: Boolean, val apps: List<Pair<String, String>>, val blocked: Set<String>,
    /** Installed known banks plus apps the owner blocked; [blockable] = other launcher apps, (package, label). */
    val agentApps: List<AgentAppRow> = emptyList(), val blockable: List<Pair<String, String>> = emptyList(),
    val routines: List<com.misura.core.routine.Routine> = emptyList(),
    val headphones: Boolean = false, val contactsCalendar: Boolean = false,
)

private data class AgentAppRow(val pkg: String, val label: String, val allowed: Boolean, val finance: Boolean)

private fun readPhoneStatus(activity: ComponentActivity, access: NotificationAccess): PhoneStatus {
    val blocked = access.blockedPackages()
    val current = runCatching { MisuraListener.instance?.activeNotifications?.map { it.packageName }.orEmpty() }.getOrDefault(emptyList())
    val apps = (current + blocked).distinct().filter { it != activity.packageName }.map { pkg ->
        pkg to runCatching { activity.packageManager.getApplicationLabel(activity.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    }.sortedBy { it.second.lowercase() }
    val pm = activity.packageManager
    fun labelOf(pkg: String) = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
    val launcher = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.packageName }.distinct().filter { !AppAccess.isFixed(it) }
    val choices = AppAccess.choices()
    val installedBanks = ProtectedApps.FINANCE.filter { runCatching { pm.getApplicationInfo(it, 0) }.isSuccess }
    val listed = (installedBanks + choices.filterValues { !it }.keys + choices.keys.filter { it in ProtectedApps.FINANCE })
        .distinct().filter { !AppAccess.isFixed(it) }
    val agentApps = listed.map { AgentAppRow(it, labelOf(it), AppAccess.allows(it), it in ProtectedApps.FINANCE) }.sortedBy { it.label.lowercase() }
    val blockable = (launcher - listed.toSet()).map { it to labelOf(it) }.sortedBy { it.second.lowercase() }
    fun granted(permission: String) = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    return PhoneStatus(
        activity.packageName in NotificationManagerCompat.getEnabledListenerPackages(activity),
        activity.getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.packageName == activity.packageName },
        activity.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME), ShizukuBridge.ready(),
        granted(Manifest.permission.RECORD_AUDIO) && granted(Manifest.permission.POST_NOTIFICATIONS),
        granted(Manifest.permission.ACCESS_COARSE_LOCATION) || granted(Manifest.permission.ACCESS_FINE_LOCATION), apps, blocked, agentApps, blockable,
        com.misura.phone.routine.RoutineStore(activity).all().map { it.routine }.sortedBy { it.title.lowercase() },
        com.misura.phone.voice.live.VoiceWork.NEEDED.all(::granted), granted(Manifest.permission.READ_CONTACTS) && granted(Manifest.permission.READ_CALENDAR),
    )
}

@Composable
private fun Picker(label: String, selected: String, choices: List<String>, enabled: Boolean, onPickIndex: ((Int) -> Unit)? = null, onPick: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        MButton("$label · $selected", Kind.Secondary, Modifier.fillMaxWidth(), enabled = enabled) { expanded = true }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            choices.forEachIndexed { i, choice -> DropdownMenuItem(text = { Text(choice) }, onClick = {
                expanded = false
                onPickIndex?.invoke(i) ?: onPick(choice)
            }) }
        }
    }
}

@Composable
private fun SecretField(value: String, change: (String) -> Unit, label: String, hint: String, enabled: Boolean) {
    BasicTextField(value, change, enabled = enabled, singleLine = true, textStyle = T.msg, cursorBrush = SolidColor(M.orange),
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).background(M.sunk, RoundedCornerShape(LocalRadii.current.tile))
            .padding(horizontal = 10.u, vertical = 8.u).semantics { contentDescription = label },
        decorationBox = { inner -> Box { if (value.isEmpty()) Text(hint, style = T.msg, color = M.text2); inner() } })
}

/** "Share all notes" (You group, last row): every note as Markdown through the share sheet, read at the tap; a problem comes back through [onMessage]. */
@Composable
internal fun ShareAllNotesRow(notebook: com.misura.phone.brain.Notebook, onMessage: (String?) -> Unit, share: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    SRow("Share all notes", onClick = { scope.launch {
        val all = withContext(Dispatchers.IO) { notebook.all() }
        onMessage(if (all == null) com.misura.phone.screen.NOTES_UNREADABLE else com.misura.phone.screen.shareOutcome(com.misura.phone.screen.notesMarkdown(all.matching("")), share))
    } })
}

package com.misura.phone.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Says navigation lines in Misura's voice (OpenAI's speech in the conversation's voice), else the phone's own text-to-speech. One line at
 * a time; a line that waits while a newer one comes is dropped (a turn already passed must never be said). Asks transient focus with the
 * navigation-guidance usage, so a running conversation pauses for it and comes back (VoiceService).
 */
class NavVoice(private val app: Context) {
    private class Line(val epoch: Int, val waiting: Int, val text: String, val headphonesOnly: Boolean, val seq: Int, private val then: (Boolean) -> Unit) {
        private val told = java.util.concurrent.atomic.AtomicBoolean()
        /** Once only: a line replaced in the queue is told then, and never again by the loop (Codex P2: the announcer's foreground count). */
        fun done(said: Boolean) { if (told.compareAndSet(false, true)) then(said) }
    }
    /** The line handed in and not yet taken by the loop; protected by this monitor. */
    private var queued: Line? = null
    private val lines = Channel<Line>(Channel.CONFLATED)
    /** Moves on with every [clear]: a line from an older epoch is never started, and one playing stops (Codex P1: no turn after stop). */
    @Volatile private var epoch = 0
    /** Moves on with every [dropWaiting]: a line queued before it is never started; one playing goes on. */
    @Volatile private var waiting = 0
    private val audio = app.getSystemService(AudioManager::class.java)
    private val client = OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build()
    /** Protected by this monitor, including registration versus supersede/stop. */
    private var inFlight: Call? = null
    private var tts: TextToSpeech? = null
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    init { CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { for (l in lines) { synchronized(this) { if (queued === l) queued = null }; l.done(l.epoch == epoch && l.waiting == waiting && runCatching { speak(l.epoch, l.waiting, l.text, l.headphonesOnly, l.seq) }.onFailure { Log.i(TAG, "speak failed ${it.javaClass.simpleName}") }.getOrDefault(false)) } } }

    /**
     * [headphonesOnly]: said in Misura's voice on connected headphones, else not at all (never the phone's speaker or its own voice).
     * [done] hears whether the line was said to its end (false: dropped, refused, cut off by a turn or a conversation).
     */
    fun say(line: String, headphonesOnly: Boolean = false, done: (Boolean) -> Unit = {}) {
        val l = Line(0, 0, line, headphonesOnly, 0, done) // placeholder told "not said" when a headphones-only line yields to an unheard turn
        val out = synchronized(this) {
            // A headphones-only line never pushes out a turn that has not been heard yet.
            if (headphonesOnly && handed != started) return@synchronized l
            // Only navigation lines count for [dropWaiting]; a headphones-only line is not a turn (Codex re-check 2).
            // Conflation covers the channel, not a line already waiting on synthesis. Retire that one too;
            // playback checks only epoch, so a line that has started sounding still finishes.
            val n = if (headphonesOnly) handed else { waiting++; inFlight?.cancel(); ++handed }
            val next = Line(epoch, waiting, line, headphonesOnly, n, done)
            queued.also { queued = next; lines.trySend(next) } // conflated: the line it replaces never runs
        }
        out?.done(false) // outside the lock: the caller's callback may take its own
    }
    /** The last navigation line handed in, and the last one that started to sound: different = the newest was not heard yet. */
    @Volatile private var handed = 0
    private var started = 0
    private fun sounding(seq: Int) { if (seq > 0) synchronized(this) { started = maxOf(started, seq) } }

    /** Drops what waits; what plays goes on. */
    /** Returns whether a line that had not played yet was dropped. */
    fun dropWaiting(): Boolean = synchronized(this) { waiting++; inFlight?.cancel(); (handed != started).also { started = handed } }

    /** Drops what waits and stops what plays. */
    fun clear() = synchronized(this) { epoch++; waiting++; inFlight?.cancel(); started = handed; tts?.stop(); Unit }

    private suspend fun speak(e: Int, w: Int, line: String, headphonesOnly: Boolean, seq: Int): Boolean {
        // A headphones-only line gives way to a conversation and to a navigation turn handed in after it ([seq] = the turns handed then).
        val mine = { !(headphonesOnly && (com.misura.phone.voice.live.VoiceWork.running || handed != seq)) }
        val current = { e == epoch && w == waiting && mine() }
        val pcm = com.misura.phone.MisuraGraph.openAiVoiceKey()?.let { key -> openAi(key, line, current) }
        // Checked again after the speech came back: a reroute or a stop while it was made drops it (Codex P2).
        if (e != epoch || w != waiting) return false
        // A headphones-only line is stale once a conversation or a turn is on (a click while it was made, Codex P2).
        if (!mine()) return false
        val ears = if (headphonesOnly) headphones() ?: run { Log.i(TAG, "not said: no headphones"); return false }  else null
        if (headphonesOnly && pcm == null) { Log.i(TAG, "not said: no voice"); return false }
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).build()
        // A line only for headphones is private and optional: not said when Android refuses the audio (a call, another app's exclusive turn).
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED && headphonesOnly) { Log.i(TAG, "not said: audio refused"); return false }
        try {
            if (pcm != null) {
                // The last checks right before sound: a reroute, a stop or a new conversation meanwhile drops it (Codex re-check).
                if (e != epoch || w != waiting || !mine()) return false
                if (!headphonesOnly) sounding(seq)
                if (!play(e, pcm, ears, mine)) { Log.i(TAG, "cut off ${line.length} chars"); return false }
            } else phoneVoice(e, w, line, seq)
            val said = e == epoch && mine()
            Log.i(TAG, "${if (said) "said" else "cut off"} ${line.length} chars (${if (pcm != null) "Misura's voice" else "phone voice"})")
            return said
        } finally { audio.abandonAudioFocusRequest(focus) }
    }

    /** 24 kHz 16-bit mono PCM in the conversation's voice. */
    private suspend fun openAi(key: String, line: String, current: () -> Boolean): ByteArray? {
        val body = buildJsonObject {
            put("model", "gpt-4o-mini-tts"); put("voice", "cedar"); put("input", line); put("response_format", "pcm")
            put("instructions", "A calm, clear walking-navigation prompt. Brisk, no pauses before the street name.")
        }.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("https://api.openai.com/v1/audio/speech").header("Authorization", "Bearer $key").post(body).build()
        // One total allowance, including a single retry: two slow requests must not double the delay.
        val began = System.nanoTime()
        val until = began + TimeUnit.SECONDS.toNanos(8)
        for (attempt in 1..2) {
            val remaining = until - System.nanoTime()
            if (!current() || remaining <= 0) return null
            val call = client.newCall(req).apply { timeout().timeout(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(5_500)), TimeUnit.NANOSECONDS) }
            synchronized(this) {
                if (!current()) return null
                inFlight = call
            }
            try {
                call.execute().use { r ->
                    val pcm = if (r.isSuccessful) r.body?.bytes()?.takeIf { it.isNotEmpty() && it.size % 2 == 0 } else null
                    Log.i(TAG, "speech attempt=$attempt code=${r.code} ms=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)} pcm=${pcm != null}")
                    if (pcm != null) return pcm
                    if (r.code !in 500..599 && r.code != 408 && r.code != 429) return null
                }
            } catch (e: IOException) {
                Log.i(TAG, "speech attempt=$attempt failed=${e.javaClass.simpleName} ms=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)}")
            } finally {
                synchronized(this) { if (inFlight === call) inFlight = null }
            }
            if (attempt == 1 && current() && until - System.nanoTime() > TimeUnit.MILLISECONDS.toNanos(250)) delay(250)
            else return null
        }
        return null
    }

    /**
     * [ears]: only there; silent until Android says the line is routed to it (the music route reports its device late). Returns whether it
     * played to its end, and for [ears] on them (a line muted by a reroute was not heard, Codex P2).
     */
    private suspend fun play(e: Int, pcm: ByteArray, ears: AudioDeviceInfo? = null, still: () -> Boolean = { true }): Boolean {
        val t = AudioTrack.Builder().setAudioAttributes(attrs).setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(24_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build()
        try {
            if (ears != null) {
                t.preferredDevice = ears; t.setVolume(0f)
                val loud = { runCatching { t.setVolume(if (t.routedDevice?.id == ears.id && still()) 1f else 0f) } }
                t.addOnRoutingChangedListener({ _ -> loud() }, android.os.Handler(android.os.Looper.getMainLooper()))
                t.write(pcm, 0, pcm.size); t.play(); delay(60); loud()
                val until = System.currentTimeMillis() + pcm.size / 48L + 150
                // A new conversation while it waited for the route: stays silent and stops (Codex re-check 2).
                while (System.currentTimeMillis() < until && e == epoch && still()) delay(50)
                val heard = e == epoch && still() && runCatching { t.routedDevice?.id == ears.id }.getOrDefault(false)
                if (!still()) runCatching { t.setVolume(0f); t.stop() }
                if (e != epoch) runCatching { t.stop() }
                return heard
            }
            headset()?.let { t.preferredDevice = it }
            t.write(pcm, 0, pcm.size); t.play()
            val until = System.currentTimeMillis() + pcm.size / 48L + 150 // 24 kHz x 2 bytes = 48 bytes per ms
            while (System.currentTimeMillis() < until && e == epoch) delay(50)
            if (e != epoch) runCatching { t.stop() }
            return e == epoch
        } finally { t.release() }
    }

    fun hasHeadphones() = headphones() != null

    /** Headphones on their music route (the call link is closed by then); never a car or a speaker. */
    private fun headphones() = headphones(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()) { address ->
        runCatching { app.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.getRemoteDevice(address).bluetoothClass?.deviceClass }.getOrNull()
    }

    /** During a conversation the headset link is the way to the ears; otherwise Android's own route (headphones when connected). */
    private fun headset() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    /** The phone's engine, made on the main thread; ready only after its own callback said so (Codex P3). */
    private suspend fun engine(): TextToSpeech? {
        tts?.let { return it }
        val ready = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val made = kotlinx.coroutines.withContext(Dispatchers.Main) { TextToSpeech(app) { ready.complete(it == TextToSpeech.SUCCESS) } }
        if (kotlinx.coroutines.withTimeoutOrNull(5_000) { ready.await() } != true) { made.shutdown(); return null }
        made.setAudioAttributes(attrs); tts = made; return made
    }

    /** Holds the focus until the engine says the line is done (or failed), at most 15 s (Codex P2). */
    private suspend fun phoneVoice(e: Int, w: Int, line: String, seq: Int) {
        val engine = engine() ?: return
        if (e != epoch || w != waiting) return // stopped or rerouted while the engine was starting (Codex P1, re-check)
        sounding(seq) // ponytail: the phone's own voice queues inside the engine; a reroute before it starts still says it (no OpenAI key, or its speech failed for that line)
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        engine.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { done.complete(Unit) }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { done.complete(Unit) }
            override fun onStop(id: String?, interrupted: Boolean) { done.complete(Unit) }
        })
        if (engine.speak(line, TextToSpeech.QUEUE_FLUSH, null, "nav") != TextToSpeech.SUCCESS) return
        kotlinx.coroutines.withTimeoutOrNull(15_000) { done.await() }
    }

    companion object {
        private const val TAG = "MisuraNav"
        /** The kinds Bluetooth reports for things worn on the head. Hands-free is left out: car kits report it too. */
        private val WORN = setOf(android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES, android.bluetooth.BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET)

        /**
         * The Bluetooth music output that is headphones, by the device class Bluetooth reports for it ([classOf] by address). A car, a
         * speaker or a device that reports no class is never one: private lines are said only into someone's ears (Astra, 30 Dec).
         */
        internal fun headphones(outputs: List<AudioDeviceInfo>, classOf: (String) -> Int?): AudioDeviceInfo? =
            outputs.firstOrNull { (it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) && classOf(it.address) in WORN }
    }
}

/** Receives the SDK's step feed (about once a second while navigating) and hands it to [PocketGuide]. Bound by the SDK only. */
class NavFeedService : android.app.Service() {
    private val tbt = com.google.android.libraries.mapsplatform.turnbyturn.TurnByTurnManager.createInstance()
    private val messenger = android.os.Messenger(object : android.os.Handler(android.os.Looper.getMainLooper()) {
        override fun handleMessage(msg: android.os.Message) {
            if (msg.what == com.google.android.libraries.mapsplatform.turnbyturn.TurnByTurnManager.MSG_NAV_INFO)
                runCatching { tbt.readNavInfoFromBundle(msg.data) }.getOrNull()?.let { PocketGuide.instance?.onNavInfo(it) }
        }
    })
    override fun onBind(i: android.content.Intent?): android.os.IBinder = messenger.binder
}

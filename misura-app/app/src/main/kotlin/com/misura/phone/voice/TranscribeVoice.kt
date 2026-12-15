package com.misura.phone.voice

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import com.misura.phone.voice.live.TRANSCRIBER
import com.misura.phone.voice.live.TRANSCRIBE_PROMPT
import com.misura.phone.voice.live.voiceJson
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Hold-to-talk through OpenAI's transcriber (15 Dec, owner's call): the clip recorded while the key is held goes to [TRANSCRIBER] on release,
 * with the headset voice's prompt and the owner's names as keywords ([com.misura.phone.voice.live.voiceKeywords]). One recogniser: no
 * Android recogniser when offline (the agent needs the internet anyway); a phone with no OpenAI key at the press uses [otherwise].
 * No words while you talk: onPartial is never called. Must be called on the main thread; onFinal comes there, once.
 */
class TranscribeVoice(private val activity: Activity, private val key: () -> String?, private val keywords: () -> List<String>,
    private val otherwise: Voice, private val client: OkHttpClient = HTTP,
    /** No answer from OpenAI: said like the agent's "can't reach the model" line, never as nothing heard. */
    private val unreachable: (String) -> Unit = { Toast.makeText(activity, it, Toast.LENGTH_LONG).show() }) : Voice {
    private var heard by mutableFloatStateOf(0f)
    private var other = false
    override val level get() = if (other) otherwise.level else heard
    private var holding: AtomicBoolean? = null

    override fun start(onPartial: (String) -> Unit, onFinal: (String?) -> Unit): Boolean {
        val k = key()
        other = k == null
        if (k == null) return otherwise.start(onPartial, onFinal)
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) // the first hold asks; the next one listens
            return false
        }
        val rec = runCatching { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), CHUNK * 2)) }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) { rec?.release(); return false }
        val names = keywords()
        val held = AtomicBoolean(true).also { holding = it }
        val main = Handler(Looper.getMainLooper())
        rec.startRecording()
        thread(name = "MisuraVoice") {
            val pcm = ByteArrayOutputStream(); val buf = ByteArray(CHUNK); var loudest = -Float.MAX_VALUE; var quietest = Float.MAX_VALUE
            while (held.get()) {
                val n = rec.read(buf, 0, buf.size); if (n <= 0) break
                pcm.write(buf, 0, n); val db = dbfs(buf, n)
                if (db > loudest) loudest = db; if (db < quietest) quietest = db
                heard = ((db - QUIET_DB) / (LOUD_DB - QUIET_DB)).coerceIn(0f, 1f)
            }
            runCatching { rec.stop() }; rec.release(); heard = 0f
            val clip = pcm.toByteArray()
            if (loudest > quietest) android.util.Log.i("MisuraVoice", "level range %.1f..%.1f dBFS".format(quietest, loudest)) // for tuning QUIET_DB / LOUD_DB; never the words
            // A tap, or nothing but silence: nothing to send (the transcriber makes up words from silence).
            val result = if (clip.size < MIN_BYTES || loudest < QUIET_DB) Heard(null) else transcribe(client, k, clip, names)
            main.post { result.unreachable?.let(unreachable); onFinal(result.words) }
        }
        return true
    }

    override fun stop() { if (other) otherwise.stop() else { holding?.set(false); holding = null } }

    internal data class Heard(val words: String?, val unreachable: String? = null)

    internal companion object {
        const val RATE = 16_000
        const val CHUNK = RATE / 10 * 2 // 100 ms of 16-bit mono
        const val MIN_BYTES = RATE * 2 * 3 / 10 // a press shorter than 0.3 s is a tap, not words
        // calibration: chunk loudness in dB below full scale for a quiet room and a clear voice at arm's length (see the MisuraVoice log line).
        const val QUIET_DB = -55f; const val LOUD_DB = -30f // 15 Dec walk: speech peaked -28..-31 dBFS
        private val HTTP by lazy { OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build() }

        fun dbfs(pcm: ByteArray, n: Int): Float {
            var sum = 0.0; var i = 0
            while (i + 1 < n) { val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xff)).toDouble(); sum += s * s; i += 2 }
            return (20 * log10(sqrt(sum / maxOf(1, n / 2)) / 32768 + 1e-9)).toFloat()
        }

        /** 16 kHz mono 16-bit PCM in a WAV file. */
        fun wav(pcm: ByteArray): ByteArray = java.nio.ByteBuffer.allocate(44 + pcm.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(RATE); putInt(RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(pcm.size); put(pcm)
        }.array()

        /** The form the 15 Dec eval measured (its winning `generic::kw`): file, model, prompt, one `keywords[]` per name, no language. */
        fun request(key: String, pcm: ByteArray, keywords: List<String>): Request = Request.Builder()
            .url("https://api.openai.com/v1/audio/transcriptions").header("Authorization", "Bearer $key")
            .post(MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("file", "a.wav", wav(pcm).toRequestBody("audio/wav".toMediaType()))
                .addFormDataPart("model", TRANSCRIBER).addFormDataPart("prompt", TRANSCRIBE_PROMPT)
                .apply { keywords.forEach { addFormDataPart("keywords[]", it) } }.build())
            .build()

        fun transcribe(client: OkHttpClient, key: String, pcm: ByteArray, keywords: List<String>): Heard {
            val began = System.currentTimeMillis()
            val (heard, status) = try {
                client.newCall(request(key, pcm, keywords)).execute().use { r ->
                    if (!r.isSuccessful) Heard(null, cantReach("${r.code}")) to "${r.code}"
                    else Heard(runCatching { voiceJson.parseToJsonElement(r.body!!.string()).jsonObject["text"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                        ?.trim()?.takeIf { it.isNotEmpty() }) to "ok"
                }
            } catch (_: IOException) { Heard(null, cantReach("network")) to "network" }
            // counts and timings only, never the words
            android.util.Log.i("MisuraVoice", "transcribe ms=${System.currentTimeMillis() - began} bytes=${pcm.size} kw=${keywords.size} $status")
            return heard
        }
        private fun cantReach(reason: String) = "Misura can't reach the transcriber ($reason)."
    }
}

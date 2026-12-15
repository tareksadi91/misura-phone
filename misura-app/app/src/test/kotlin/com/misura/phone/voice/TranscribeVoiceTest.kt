package com.misura.phone.voice

import android.Manifest
import android.app.Activity
import android.os.Looper
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The Essential Key's hold-to-talk: the real recording loop (Robolectric's microphone fed with a test signal) → the request OpenAI gets → onFinal. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TranscribeVoiceTest {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val activity = controller.get()
    private val sent = mutableListOf<Request>()
    private val said = mutableListOf<String>()
    private val finals = mutableListOf<String?>()

    /** [chunks] reads of 100 ms each (loud or silent), then the microphone ends, as a finger lifting would. */
    private fun mic(chunks: Int, loud: Boolean = true) {
        var left = chunks
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, isBlocking: Boolean): Int {
                if (left-- <= 0) return 0
                for (i in 0 until sizeInBytes / 2) { val s = if (!loud) 0 else if (i % 2 == 0) 8000 else -8000
                    audioData[offsetInBytes + 2 * i] = s.toByte(); audioData[offsetInBytes + 2 * i + 1] = (s shr 8).toByte() }
                return sizeInBytes
            }
        })
    }
    private fun client(answer: (Request) -> Response) = OkHttpClient.Builder().addInterceptor { c -> sent += c.request(); answer(c.request()) }.build()
    private fun reply(r: Request, code: Int, body: String) = Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x")
        .body(body.toResponseBody()).build()
    private fun voice(client: OkHttpClient, key: String? = "sk-test", otherwise: Voice = Unused) =
        TranscribeVoice(activity, { key }, { listOf("Stachus", "Sendlinger Tor") }, otherwise, client) { said += it }
    /** Held until the microphone has given its clip, then let go. */
    private fun hold(v: Voice) { assertTrue(v.start({ error("no partials on this path") }) { finals += it }); awaitFinal(); v.stop() }
    private fun tap(v: Voice) { assertTrue(v.start({ error("no partials on this path") }) { finals += it }); v.stop(); awaitFinal() }
    private fun awaitFinal() { repeat(500) { shadowOf(Looper.getMainLooper()).idle(); if (finals.isNotEmpty()) return; Thread.sleep(10) } }

    private object Unused : Voice {
        override fun start(onPartial: (String) -> Unit, onFinal: (String?) -> Unit) = error("not this voice")
        override fun stop() = error("not this voice")
    }

    @Before fun grant() { shadowOf(activity.application).grantPermissions(Manifest.permission.RECORD_AUDIO) }
    @After fun clear() { ShadowAudioRecord.clearSource(); controller.pause().stop().destroy() }

    @Test fun aHeldKeySendsTheClipToGptTranscribeWithTheOwnersNamesAndGivesTheWordsOnce() {
        mic(10) // one second
        val v = voice(client { reply(it, 200, """{"text":" Take me to Stachus "}""") })
        hold(v); v.stop() // a second let-go changes nothing
        repeat(5) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
        assertEquals(listOf<String?>("Take me to Stachus"), finals); assertEquals(emptyList<String>(), said); assertEquals(0f, v.level)

        val r = sent.single()
        assertEquals("https://api.openai.com/v1/audio/transcriptions", r.url.toString())
        assertEquals("Bearer sk-test", r.header("Authorization"))
        val parts = (r.body as MultipartBody).parts.map { p ->
            val name = Regex("name=\"([^\"]+)\"").find(p.headers!!["Content-Disposition"]!!)!!.groupValues[1]
            name to Buffer().also { p.body.writeTo(it) }.readByteArray()
        }
        assertEquals(listOf("file", "model", "prompt", "keywords[]", "keywords[]"), parts.map { it.first })
        val form = parts.drop(1).map { it.first to String(it.second) }
        assertEquals("gpt-transcribe", form[0].second)
        assertEquals("Outdoor conversation. The speaker uses names of people, streets and businesses in their original languages.", form[1].second)
        assertEquals(listOf("Stachus", "Sendlinger Tor"), form.drop(2).map { it.second })
        val wav = ByteBuffer.wrap(parts[0].second).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(parts[0].second, 0, 4)); assertEquals("WAVE", String(parts[0].second, 8, 4))
        assertEquals(1, wav.getShort(20).toInt()); assertEquals(1, wav.getShort(22).toInt()) // PCM, mono
        assertEquals(16_000, wav.getInt(24)); assertEquals(16, wav.getShort(34).toInt())
        assertEquals(32_000, wav.getInt(40)); assertEquals(44 + 32_000, parts[0].second.size) // one second of 16-bit samples
    }

    @Test fun noConnectionSaysMisuraCantReachTheTranscriberNotNothingHeard() {
        mic(10)
        hold(voice(client { throw IOException("offline") }))
        assertEquals(listOf<String?>(null), finals); assertEquals(listOf("Misura can't reach the transcriber (network)."), said)
    }

    @Test fun anHttpErrorIsSaidTheSameWay() {
        mic(10)
        hold(voice(client { reply(it, 500, "{}") }))
        assertEquals(listOf<String?>(null), finals); assertEquals(listOf("Misura can't reach the transcriber (500)."), said)
    }

    @Test fun aTapOrSilenceSendsNothingAndHearsNothing() {
        for ((chunks, loud) in listOf(2 to true, 10 to false)) {
            finals.clear(); mic(chunks, loud)
            voice(client { error("nothing to send") }).let { if (loud) tap(it) else hold(it) }
            assertEquals(listOf<String?>(null), finals)
        }
        assertEquals(emptyList<Request>(), sent); assertEquals(emptyList<String>(), said)
    }

    @Test fun noWordsInTheAnswerIsNothingHeard() {
        mic(10)
        hold(voice(client { reply(it, 200, """{"text":"  "}""") }))
        assertEquals(listOf<String?>(null), finals); assertEquals(emptyList<String>(), said)
    }

    @Test fun noOpenAiKeyUsesTheOtherVoice() {
        var starts = 0; var stops = 0
        val android = object : Voice {
            override fun start(onPartial: (String) -> Unit, onFinal: (String?) -> Unit): Boolean { starts++; onFinal("hi"); return true }
            override fun stop() { stops++ }
            override val level get() = 0.5f
        }
        val v = voice(client { error("no key, no request") }, key = null, otherwise = android)
        assertTrue(v.start({}) { finals += it }); assertEquals(0.5f, v.level); v.stop()
        assertEquals(1, starts); assertEquals(1, stops); assertEquals(listOf<String?>("hi"), finals); assertEquals(emptyList<Request>(), sent)
    }

    @Test fun theFirstHoldAsksForTheMicrophone() {
        shadowOf(activity.application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertFalse(voice(client { error("no") }).start({}) { finals += it })
        assertEquals(Manifest.permission.RECORD_AUDIO, shadowOf(activity).lastRequestedPermission.requestedPermissions.single())
        assertNull(finals.firstOrNull())
    }
}

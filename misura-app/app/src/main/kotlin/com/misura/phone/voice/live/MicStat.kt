package com.misura.phone.voice.live

import kotlin.math.abs
import kotlin.math.log10

/**
 * The headset microphone's numbers for the timing log, never its audio (13 Dec walk: no way to tell "no audio arrived" from "audio arrived,
 * no reply"). [tick] once per frame read; a line goes out once a second for the first minute, then every 5 s.
 */
internal class MicStat(private val from: Long, private val out: (String) -> Unit) {
    var read = 0; var sent = 0; var off = 0; var paused = 0; var unsent = 0
    private var peak = 0
    private var last = from

    fun fed(pcm: ByteArray, n: Int) {
        sent++
        var i = 0
        while (i + 1 < n) { val v = abs(((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()); if (v > peak) peak = v; i += 2 }
    }

    fun tick(now: Long) {
        read++
        val every = if (now - from < 60_000) 1_000 else 5_000
        if (now - last < every) return
        val db = if (peak == 0) "-inf" else "%.0f".format(20 * log10(peak / 32768.0))
        out("mic t=${now - from} read=$read sent=$sent off=$off paused=$paused unsent=$unsent peak=${db}dB")
        read = 0; sent = 0; off = 0; paused = 0; unsent = 0; peak = 0; last = now
    }
}

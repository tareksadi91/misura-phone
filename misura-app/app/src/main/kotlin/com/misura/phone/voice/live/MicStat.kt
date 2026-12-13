package com.misura.phone.voice.live

import kotlin.math.abs
import kotlin.math.log10

/**
 * The headset microphone's numbers for the timing log, never its audio (13 Dec walk: no way to tell "no audio arrived" from "audio arrived,
 * no reply"). [tick] once per frame read; a line goes out once a second for the first minute, then every 5 s.
 */
internal class MicStat(private val from: Long, private val out: (String) -> Unit) {
    /** fed = handed to the link: before "ready" the link holds them (at most 5 s), so fed is not "reached the provider" (Codex P2). */
    var read = 0; var fed = 0; var off = 0; var paused = 0; var unsent = 0
    private var peak = 0
    private var last = from

    /** A headset frame: [fed] to the link, or read while the line was down; either way its level counts (Codex re-check P3). */
    fun frame(pcm: ByteArray, n: Int, fedToLink: Boolean) {
        if (fedToLink) fed++ else unsent++
        var i = 0
        while (i + 1 < n) { val v = abs(((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()); if (v > peak) peak = v; i += 2 }
    }

    /** Before a frame is sorted: a due line covers the frames before this one, each with where it went (Codex P3: no frame split across lines). */
    fun tick(now: Long) {
        val every = if (now - from < 60_000) 1_000 else 5_000
        if (now - last >= every) {
            val db = if (peak == 0) "-inf" else "%.0f".format(20 * log10(peak / 32768.0))
            out("mic t=${now - from} read=$read fed=$fed off=$off paused=$paused unsent=$unsent peak=${db}dB")
            read = 0; fed = 0; off = 0; paused = 0; unsent = 0; peak = 0; last = now
        }
        read++
    }
}

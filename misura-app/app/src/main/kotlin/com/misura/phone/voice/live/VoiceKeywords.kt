package com.misura.phone.voice.live

/**
 * The transcriber's keyword list: names the owner may say, from their own data at runtime (never hard-coded). Groups in priority order,
 * each with its own cap so one source can't crowd out the rest; trimmed, duplicates dropped (case-insensitive), at most [MAX] in all.
 * They go to the voice provider at every conversation start, so the list stays short.
 */
internal fun voiceKeywords(vararg groups: Pair<List<String>, Int>): List<String> {
    val seen = HashSet<String>(); val out = ArrayList<String>()
    for ((names, cap) in groups) {
        var n = 0
        for (raw in names) {
            if (n >= cap || out.size >= MAX) break
            val w = raw.trim().replace(Regex("\\s+"), " ")
            // One keyword the provider refuses fails the whole session (live probe 15 Dec: "<", ">" and line breaks), so only plain name characters.
            if (w.length !in 2..MAX_LEN || !w.all { it.isLetterOrDigit() || it in NAME_PUNCTUATION } || !seen.add(w.lowercase())) continue
            out += w; n++
        }
    }
    return out
}
private const val MAX = 40
private const val MAX_LEN = 40
private const val NAME_PUNCTUATION = " .,'’-&()!?\""

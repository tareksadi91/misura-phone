package com.misura.phone.store

import com.misura.core.agent.TraceEvent
import com.misura.core.agent.TraceSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * The run trace on disk (debug builds; SYSTEM.md 11 Dec). One app-private folder of daily files, one encrypted line per event
 * (`StorageCipher.encryptStrict`: a line that cannot be sealed is dropped, never written in the clear). Written by one coroutine from a
 * bounded channel, so recording never waits and never throws into the work it watches; a full channel drops the oldest event.
 * Files older than [maxAgeMs] go, and the folder never grows past [maxBytes] (oldest files first). Events are metadata only ([TraceEvent]).
 */
class TraceStore(
    private val dir: File, private val cipher: StorageCipher, scope: CoroutineScope, private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = 5L * 1024 * 1024, private val maxAgeMs: Long = 7L * 24 * 3600 * 1000,
) : TraceSink {
    private val events = Channel<TraceEvent>(256, BufferOverflow.DROP_OLDEST)
    private val lock = Any()

    init {
        scope.launch(Dispatchers.IO) {
            runCatching { prune() }
            for (e in events) runCatching { write(e) }
        }
    }

    override fun record(e: TraceEvent) { events.trySend(e) }

    private fun file(at: Long) = File(dir, "trace-${java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneOffset.UTC).toLocalDate()}.jsonl")

    private fun write(e: TraceEvent) {
        val sealed = cipher.encryptStrict(line(e).toString()) ?: return
        synchronized(lock) {
            dir.mkdirs()
            file(e.at).appendText(sealed + "\n")
            prune()
        }
    }

    /** Old files go first; then the oldest until the folder fits [maxBytes]. */
    fun prune() = synchronized(lock) {
        val files = dir.listFiles { f -> f.name.startsWith("trace-") }.orEmpty().sortedBy { it.name }
        files.filter { clock() - it.lastModified() > maxAgeMs }.forEach { it.delete() }
        var left = files.filter { it.exists() }
        while (left.sumOf { it.length() } > maxBytes && left.isNotEmpty()) { left.first().delete(); left = left.drop(1) }
    }

    /** The readable trace, oldest first, optionally for one session. Only sealed lines are read back; anything else is skipped. */
    fun read(session: String? = null): List<String> = synchronized(lock) {
        prune()
        dir.listFiles { f -> f.name.startsWith("trace-") }.orEmpty().sortedBy { it.name }.flatMap { f ->
            f.readLines().filter { it.startsWith(StorageCipher.PREFIX) }.mapNotNull { cipher.decrypt(it) }
        }.filter { session == null || "\"session\":\"$session\"" in it }
    }

    companion object {
        /** One event as a versioned JSON line. Field names only from the event's own metadata. */
        fun line(e: TraceEvent): JsonObject = buildJsonObject {
            put("v", 1); put("at", e.at); e.session?.let { put("session", it) }
            when (e) {
                is TraceEvent.TurnIn -> { put("kind", "turn"); put("turn", e.turn); put("origin", e.origin); put("voice", e.voice); put("chars", e.chars); if (e.steering) put("steering", true) }
                is TraceEvent.Call -> { put("kind", "call"); put("turn", e.turn); put("index", e.index); put("name", e.name); put("outcome", JsonArray(e.outcome.map(::JsonPrimitive))); e.code?.let { put("code", it) } }
                is TraceEvent.TurnEnd -> { put("kind", "end"); put("status", e.status); put("say", e.say); e.why?.let { put("why", it) } }
                is TraceEvent.Hand -> { put("kind", "hand"); put("line", e.line) }
            }
        }
    }
}

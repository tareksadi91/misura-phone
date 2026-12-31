package com.misura.phone.voice.live

import com.misura.core.voice.VoiceDesk
import com.misura.core.voice.VoiceEvent
import com.misura.core.voice.VoiceSpeaker

internal interface VoiceSocket { fun send(text: String): Boolean; fun close() }
/** The owner's ears. [interrupt] drops what is queued and tells how much of each item was heard, in ms. */
internal interface VoiceOut { fun play(itemId: String, pcm: ByteArray); fun interrupt(): Map<String, Long> }

/** One conversation: the provider's socket on one side, the desk and the headset on the other. Safe from any thread. */
internal class VoiceLink(
    private val codec: VoiceCodec, private val out: VoiceOut,
    deskFor: (VoiceSpeaker) -> VoiceDesk,
    /** Ends the conversation, with a word for the log. Called at most once. */
    private val ended: (String) -> Unit,
    private val onStep: (String) -> Unit = {},
    /** A new socket after a lost one in the same conversation: once ready, the voice says it is back before anything else. */
    private val back: Boolean = false,
    /** What the voice says first, once ready, on a first socket (a message the owner clicked to hear). */
    private val opening: String? = null,
) {
    private val lock = Any()
    private var socket: VoiceSocket? = null
    private var ready = false
    private var closed = false
    private val early = ArrayDeque<ByteArray>()
    private val born = System.nanoTime()
    private val voiced = HashSet<String>()
    /** One word-free line per provider event, with ms since this link began (13 Dec walk: 29 s of silence after "ready" left no trace). */
    private fun mark(what: String) = onStep("t=${(System.nanoTime() - born) / 1_000_000} $what")
    /** The desk's calls that put something to say into the conversation (each reply or tell), counted as the desk counts them. */
    private var given = 0
    private val desk = deskFor(object : VoiceSpeaker {
        override fun reply(callId: String, text: String) = send { given++; codec.result(callId, text) }
        override fun tell(text: String) = send { given++; codec.tell(text) }
        override fun settle(callId: String, text: String) = send { codec.quietResult(callId, text) }
        override fun note(text: String) = send { codec.note(text) }
        override val answers get() = codec.answers
        override val reportsSpeech get() = true
    })
    /** When either side last spoke or the voice last handed over. */
    @Volatile var lastActivity = System.currentTimeMillis(); private set

    /** A hand-over is still being worked on: silence is not the end. */
    val busy get() = desk.busy

    fun opened(s: VoiceSocket) { synchronized(lock) { if (!closed) { socket = s; if (!s.send(codec.setup())) end("connection closed"); return } }; s.close() }

    /** 100 ms of headset audio. Held (at most 5 s) until the provider is ready. */
    fun mic(pcm: ByteArray) = synchronized(lock) {
        if (closed) return@synchronized
        if (!ready) { early.addLast(pcm); while (early.size > EARLY) early.removeFirst() } else { if (socket?.send(codec.audio(pcm)) == false) end("connection closed"); due() }
    }

    fun message(text: String) {
        val events = synchronized(lock) { if (closed) return; codec.parse(text).also { due() } }
        for (e in events) timing(e)
        for (e in events) when (e) {
            is VoiceEvent.Ready -> synchronized(lock) { if (!ready && !closed) {
                ready = true; onStep("ready"); early.forEach { socket?.send(codec.audio(it)) }; early.clear()
                if (back) send { codec.tell(BACK) } else opening?.let { send { codec.tell(it) } }
                desk.ready()
            } }
            is VoiceEvent.Audio -> { lastActivity = System.currentTimeMillis(); if (!isClosed()) out.play(e.itemId, e.pcm) }
            is VoiceEvent.Interrupted -> { val cut = out.interrupt(); if (cut.isNotEmpty()) { onStep("talked over"); desk.talkedOver(cut.keys); cut.forEach { (id, ms) -> send { codec.interrupted(id, ms) } } } }
            is VoiceEvent.Failed -> { onStep("provider: ${e.code}"); if (FATAL.containsMatchIn(e.code)) synchronized(lock) { end("service ${e.code}") } }
            // A Status is the log's only: it must not keep a quiet conversation open (Codex P2).
            else -> { if (e !is VoiceEvent.SpeechDone && e !is VoiceEvent.Status) lastActivity = System.currentTimeMillis(); desk.on(e) }
        }
    }
    private fun timing(e: VoiceEvent): Unit = when (e) {
        is VoiceEvent.Ready -> mark("ready")
        is VoiceEvent.SpeechStarted -> mark("speech started")
        is VoiceEvent.SpeechStopped -> mark("speech stopped")
        is VoiceEvent.Heard -> if (e.final) mark("heard ${e.text.length} chars") else Unit
        is VoiceEvent.Said -> mark("said ${e.text.length} chars")
        is VoiceEvent.SpeechDone -> mark("speech done")
        is VoiceEvent.HandOver -> mark("hand-over call words=${if (e.words == null) "transcript" else "model"}")
        is VoiceEvent.Calls -> if (e.calls.isEmpty()) mark("answered by talking") else e.calls.forEach { timing(it) }
        is VoiceEvent.Begun -> Unit
        is VoiceEvent.Cancelled -> mark("cancelled ${e.callIds.size}")
        is VoiceEvent.Answer -> mark("answer")
        is VoiceEvent.Stop -> mark("stop")
        is VoiceEvent.Failed -> mark("failed")
        is VoiceEvent.Status -> mark(e.what)
        // Every speech start is an Interrupted here; only a real cut is news, and that one logs "talked over" below (Codex P3).
        is VoiceEvent.Interrupted -> Unit
        // The first audio of each spoken item: when the owner could first hear something.
        is VoiceEvent.Audio -> if (voiced.add(e.itemId)) mark("first audio") else Unit
    }

    /** The provider took the setup. */
    val isReady get() = synchronized(lock) { ready }
    /** Over, by either side: a socket failure after this is the conversation ending, not a drop. */
    fun isClosed() = synchronized(lock) { closed }
    fun failed(why: String) = synchronized(lock) { end(why) }

    private fun send(make: () -> List<String>) = synchronized(lock) { if (!closed) { lastActivity = System.currentTimeMillis(); out(make()) } }
    /** Under [lock]: what became due (a speech request held behind a response) goes out. */
    private fun due() = out(codec.due())
    /** Under [lock]. A speech request that went out tells the desk which of its items the voice was asked to say (15 Dec: a readback takes
     *  a yes from then on, not from when it was handed over). */
    private fun out(ms: List<String>) {
        for (m in ms) { if (socket?.send(m) == false) { end("connection closed"); return }; if (codec.speaks(m)) desk.spoke(given) }
    }
    private fun end(why: String) { if (!closed) { shut(); ended(why) } }
    private fun shut() { closed = true; early.clear(); desk.close(); runCatching { socket?.close() }; socket = null }
    /** The conversation is over; running work goes on to its card. */
    fun close() = synchronized(lock) { if (!closed) shut() }

    companion object {
        private const val EARLY = 50; private val FATAL = Regex("key|quota|expired|auth|permission|billing")
        const val BACK = "The connection dropped for a moment and is back. Say only: I'm back, I may have missed that."
    }
}

package com.misura.phone.store

import com.misura.core.agent.TraceEvent
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.*
import org.junit.Test
import javax.crypto.KeyGenerator

/** The run trace on disk (11 Dec): every line sealed, nothing written when sealing fails, old and oversized files go, read back per session. */
class TraceStoreTest {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private fun dir() = kotlin.io.path.createTempDirectory("trace").toFile()
    private fun settle(t: TraceStore, n: Int, d: java.io.File) = runBlocking { withTimeout(5_000) { while (d.listFiles().orEmpty().sumOf { it.readLines().size } < n) delay(10) } }

    @Test fun linesAreSealedAndReadBackPerSession() {
        val d = dir(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val t = TraceStore(d, StorageCipher({ key }, {}), scope)
        t.record(TraceEvent.TurnIn("s1", 1_000, 1, "OWNER", false, 12)); t.record(TraceEvent.Hand(null, 1_001, "use_app x #1: tap"))
        t.record(TraceEvent.TurnEnd("s2", 1_002, "idle", "answer"))
        settle(t, 3, d)
        d.listFiles()!!.flatMap { it.readLines() }.all { it.startsWith(StorageCipher.PREFIX) && "\"session\"" !in it } shouldBe true
        t.read("s1").single().contains("\"chars\":12") shouldBe true
        t.read().size shouldBe 3
        scope.cancel()
    }

    @Test fun aLineThatCannotBeSealedIsNeverWritten() {
        val d = dir(); val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val t = TraceStore(d, StorageCipher({ error("no key") }, {}), scope)
        t.record(TraceEvent.TurnIn("s1", 1_000, 1, "OWNER", false, 12))
        runBlocking { delay(300) }
        d.listFiles().orEmpty().sumOf { it.length() } shouldBe 0L
        scope.cancel()
    }

    @Test fun oldAndOversizedFilesGo() {
        val d = dir().also { it.mkdirs() }
        java.io.File(d, "trace-2026-12-01.jsonl").apply { writeText("x\n"); setLastModified(0) }
        java.io.File(d, "trace-2026-12-10.jsonl").writeText("y".repeat(200) + "\n")
        java.io.File(d, "trace-2026-12-11.jsonl").writeText("z".repeat(200) + "\n")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val t = TraceStore(d, StorageCipher({ key }, {}), scope, clock = { 8L * 24 * 3600 * 1000 }, maxBytes = 300)
        t.prune()
        d.list()!!.sorted() shouldBe listOf("trace-2026-12-11.jsonl")
        scope.cancel()
    }
}

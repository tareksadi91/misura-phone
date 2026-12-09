package com.misura.phone.brain

import com.misura.core.agent.*
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.*
import org.junit.Test

/**
 * 9 Dec (walk 7 Dec: three retries, each a silent minute, then "took too long"): a main model call that gets no reply says so with the
 * seconds it waited, and is not repeated. Through the real Agent and a real provider brain over local HTTP (nativePost).
 */
class NoReplyTest {
    private class Store : SessionStore {
        val sessions = mutableMapOf<String, Session>(); val log = mutableMapOf<String, MutableList<Turn>>()
        override suspend fun load(id: String) = synchronized(this) { sessions[id] }
        override suspend fun save(s: Session) = synchronized(this) { sessions[s.id] = s }
        override suspend fun turns(id: String) = synchronized(this) { log[id].orEmpty().toList() }
        override suspend fun append(id: String, t: Turn) { synchronized(this) { log.getOrPut(id) { mutableListOf() } += t } }
        override suspend fun delete(id: String) { synchronized(this) { sessions.remove(id); log.remove(id) } }
        override suspend fun recent(limit: Int) = synchronized(this) { sessions.values.take(limit) }
    }

    private fun problem(readMs: Int, callMs: Long): Pair<String, Int> = runBlocking {
        TinyHttp { null }.use { http -> // never answers
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val store = Store()
                val agent = Agent(store, GeminiBrain("k", "m", readMs, http.base), emptyList(), System::currentTimeMillis, scope,
                    turnTimeoutMs = 30_000, callTimeoutMs = callMs)
                val id = agent.start("fixture question", TurnOrigin.OWNER)
                val line = withTimeout(20_000) { while (store.load(id)?.say !is Say.Problem) delay(50); (store.load(id)!!.say as Say.Problem).line }
                line to synchronized(http.requests) { http.requests.size }
            } finally { scope.cancel() }
        }
    }

    @Test fun theSocketTimingOutIsNotRepeated() {
        val (line, calls) = problem(readMs = 1_000, callMs = 10_000)
        line shouldBe "The model didn't reply in 1 s."
        calls shouldBe 1
    }

    @Test fun theCallsOwnDeadlineSaysHowLongItWaited() {
        val (line, calls) = problem(readMs = 10_000, callMs = 1_000)
        line shouldBe "The model didn't reply in 1 s."
        calls shouldBe 1
    }
}

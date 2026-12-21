package com.misura.phone.voice.live

import com.misura.core.agent.*
import com.misura.core.approval.Approval
import com.misura.core.approval.covers
import com.misura.core.exec.Attempt
import com.misura.core.exec.Controller
import com.misura.core.exec.Hand
import com.misura.core.exec.HandResult
import com.misura.core.exec.OPEN_ATTEMPT
import com.misura.core.exec.TaskStore
import com.misura.core.exec.claimTransition
import com.misura.core.task.Payload
import com.misura.core.task.Task
import com.misura.core.task.TaskState
import com.misura.core.voice.ControllerVoiceSends
import com.misura.core.voice.VoiceDesk
import com.misura.phone.hands.ChatDrafter
import com.misura.phone.notify.Chat
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.*
import org.junit.Test

/**
 * Step 3 (owner, 4 Dec): the voice reads a waiting message back and the owner's yes sends it, whenever it comes. Provider JSON → VoiceLink → VoiceWork →
 * VoiceDesk → Agent (draft_message, declineDraft) → Controller → a hand: the production route; only the socket, the headset and the
 * hand's app are stand-ins.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceGoRouteTest {
    private class Mem : SessionStore {
        val s = LinkedHashMap<String, Session>(); val t = HashMap<String, MutableList<Turn>>()
        override suspend fun load(id: String) = s[id]
        override suspend fun save(x: Session) { s[x.id] = x }
        override suspend fun turns(id: String) = t[id].orEmpty().toList()
        override suspend fun append(id: String, x: Turn) { t.getOrPut(id) { mutableListOf() } += x }
        override suspend fun delete(id: String) { s -= id }
        override suspend fun recent(limit: Int) = s.values.toList()
    }
    private class Tasks : TaskStore {
        val tasks = HashMap<String, Task>(); val approvals = HashMap<String, Approval>(); val attempts = HashMap<String, Attempt>()
        /** The next read waits for this: a session's queued work that reads its messages before anything is written. */
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun load(id: String): Task? { gate?.let { gate = null; it.await() }; return tasks[id] }
        override suspend fun save(t: Task) { tasks[t.id] = t }
        override suspend fun unfinished() = tasks.values.toList()
        override suspend fun unreportedProblems() = emptyList<Task>()
        override suspend fun saveApproval(a: Approval) { approvals[a.taskId] = a }
        override suspend fun approvalFor(taskId: String) = approvals[taskId]
        override suspend fun claimAttempt(taskId: String, attempt: Attempt, now: Long): Attempt? {
            val t = tasks[taskId] ?: return null; val a = approvals[taskId] ?: return null; val p = t.payload ?: return null
            if (t.state != TaskState.NEEDS_APPROVAL || !a.covers(taskId, p, now)) return null
            approvals[taskId] = a.copy(consumedByAttempt = attempt.id); attempts[attempt.id] = attempt; tasks[taskId] = claimTransition(t, attempt, now); return attempt
        }
        override suspend fun updateAttempt(a: Attempt) { attempts[a.id] = a }
        override suspend fun openAttempts() = attempts.values.filter { it.status in OPEN_ATTEMPT }
        override suspend fun attemptsFor(taskId: String) = attempts.values.filter { it.taskId == taskId }
    }
    /** The chat app's hand: counts what went out. */
    private class Hand1(val takesMs: Long = 0) : Hand {
        override val id = "test"; override val channel = "testchat"; override val lock: String? = null
        val sent = mutableListOf<String>()
        override suspend fun prepare(p: Payload) = HandResult.Prepared(p)
        override suspend fun commit(attemptId: String, p: Payload): HandResult { kotlinx.coroutines.delay(takesMs); sent += p["content"]!!; return HandResult.Ok("sent") }
        override suspend fun check(attemptId: String, p: Payload, dispatchedAt: Long) = HandResult.Ok("seen")
        override suspend fun cancel(attemptId: String) = HandResult.Unavailable("no")
    }
    private fun model(p: JsonObjectBuilder.() -> Unit) = buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject(p) } }
    private fun draft(to: String, text: String): BrainReply { val a = buildJsonObject { put("to", to); put("text", text) }
        return BrainReply.Calls(model { putJsonObject("functionCall") { put("name", DRAFT_MESSAGE); put("args", a) } }, listOf(ToolCall(null, DRAFT_MESSAGE, a))) }
    private fun says(t: String) = BrainReply.Text(model { put("text", t) }, t)
    /** Misura's own question to the owner (the Agent's ask tool): it ends the turn and waits for their answer. */
    private fun asks(line: String): BrainReply { val a = buildJsonObject { put("line", line) }
        return BrainReply.Calls(model { putJsonObject("functionCall") { put("name", "ask"); put("args", a) } }, listOf(ToolCall(null, "ask", a))) }

    private val rigs = mutableListOf<Rig>()
    /** Every test ends its conversations, so no desk loop outlives it. */
    private fun go(body: suspend TestScope.() -> Unit): kotlinx.coroutines.test.TestResult = runTest { try { body() } finally { rigs.forEach { it.link.close() }; rigs.clear(); advanceUntilIdle() } }
    /** [carriesOn]: a confirmed send tells the Agent, as MisuraGraph wires it (then the model is asked what is left). */
    private inner class Rig(val scope: TestScope, vararg replies: BrainReply, handMs: Long = 0, codec: VoiceCodec = OpenAiVoice("k", { scope.testScheduler.currentTime }), carriesOn: Boolean = false) {
        init { rigs += this }
        val store = Mem(); val tasks = Tasks(); val hand = Hand1(handMs)
        val controller = Controller(tasks, listOf(hand), { scope.testScheduler.currentTime }, scope)
        val drafter = ChatDrafter({ listOf(Chat("k1", "FriendA", "com.misura.testapp", 100)) }, { "Test chat" }, tasks, controller, { scope.testScheduler.currentTime }, { emptyList() })
        private val queue = ArrayDeque(replies.toList()); var brainCalls = 0
        /** What the Agent was told, owner words only. */
        val told = mutableListOf<String>()
        /** Each model call's last turn as sent (the owner's words with the call's background). */
        val asks = mutableListOf<String>()
        private val brain = object : Brain { override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
            brainCalls++; told += ownerUtterances(turns).lastOrNull().orEmpty(); asks += turns.last().content.toString()
            if (brainCalls == holdAt) hold.await()
            return queue.removeFirst() } }
        /** The model call number [holdAt] waits for [hold]: work still running after a yes. */
        var holdAt = -1; val hold = kotlinx.coroutines.CompletableDeferred<Unit>()
        lateinit var agent: Agent
        val work = VoiceWork(scope, { agent }, store::load, store::turns, { scope.testScheduler.currentTime },
            sends = { ControllerVoiceSends(tasks, controller, { scope.testScheduler.currentTime }) })
        init { agent = Agent(store, brain, emptyList(), { scope.testScheduler.currentTime }, scope, drafter = drafter, onSettled = work.joined {})
            if (carriesOn) controller.onSent = { t -> scope.launch { agent.taskSent(t.id) } } }
        val sent = mutableListOf<String>()
        /** The desk's word-free steps (floor push/give/pop, owner turns), for a failing case's message. */
        val steps = mutableListOf<String>()
        /** Off: the voice never finishes a response by itself (a test drives it). */
        var autoVoice = true
        private fun open(c: VoiceCodec, back: Boolean) = VoiceLink(c, object : VoiceOut {
            override fun play(itemId: String, pcm: ByteArray) {}
            override fun interrupt() = emptyMap<String, Long>()
        }, { speaker -> work.open(speaker) { steps += it } }, {}, back = back).also { l -> l.opened(object : VoiceSocket { override fun send(text: String): Boolean { sent += text
            // The server answers every speech request with a response of its own, which ends (the voice said it): later requests can go.
            if (autoVoice && text == """{"type":"response.create"}""") scope.launch { l.message("""{"type":"response.created"}"""); l.message("""{"type":"response.done","response":{"status":"completed","output":[]}}""") }
            return true }; override fun close() {} }) }
        var link = open(codec, false)
        init { if (codec is OpenAiVoice) link.message("""{"type":"session.updated"}""") }
        /** The line dropped: VoiceService closes the link and opens a new socket in the same conversation, which becomes ready. */
        fun reconnect() { link.close(); link = open(OpenAiVoice("k", { 0L }), true); link.message("""{"type":"session.updated"}""") }
        /** The owner speaks one item: start, stop, committed, transcript. */
        fun owner(item: String, words: String) { starts(item); ends(item, words) }
        fun starts(item: String) = link.message("""{"type":"input_audio_buffer.speech_started","item_id":"$item"}""")
        fun ends(item: String, words: String) {
            link.message("""{"type":"input_audio_buffer.speech_stopped"}"""); link.message("""{"type":"input_audio_buffer.committed","item_id":"$item"}""")
            link.message(buildJsonObject { put("type", "conversation.item.input_audio_transcription.completed"); put("item_id", item); put("transcript", words) }.toString())
        }
        /** One completed response of the voice with these tool calls: the server says it began first, as it does. */
        fun responds(vararg calls: JsonObject) { link.message("""{"type":"response.created"}""")
            link.message(buildJsonObject { put("type", "response.done"); putJsonObject("response") { put("status", "completed"); putJsonArray("output") { calls.forEach { add(it) } } } }.toString()) }
        fun doWork(id: String, thread: Int? = null, words: String? = null) = buildJsonObject {
            put("type", "function_call"); put("name", "do_work"); put("call_id", id); put("arguments", buildJsonObject { thread?.let { put("thread", it) }; words?.let { put("words", it) } }.toString()) }
        fun answerSend(id: String, send: Boolean, words: String? = null) = buildJsonObject {
            put("type", "function_call"); put("name", "answer_send"); put("call_id", id); put("arguments", buildJsonObject { put("send", send); words?.let { put("words", it) } }.toString()) }
        fun call(id: String, thread: Int? = null, words: String? = null) = responds(doWork(id, thread, words))
        /** The voice heard an answer and called answer_send. */
        fun answers(id: String, send: Boolean) = responds(answerSend(id, send))
        /** The voice answered the owner itself, no tool (small talk, a filler). */
        fun voiceAnswers() = responds()
        /** The voice is in the middle of a response of its own: a speech request asked for now waits until it is done. */
        fun voiceBusy() = link.message("""{"type":"response.created"}""")
        /** The owner stops; the item exists but its words come later. */
        fun stops(item: String) { link.message("""{"type":"input_audio_buffer.speech_stopped"}"""); link.message("""{"type":"input_audio_buffer.committed","item_id":"$item"}""") }
        /** The owner's transcript arrives only now, after the voice already called a tool on that item (15 Dec walk). */
        fun late(item: String, words: String) = link.message(buildJsonObject { put("type", "conversation.item.input_audio_transcription.completed"); put("item_id", item); put("transcript", words) }.toString())
        /** Speech requests that went out on this line. */
        fun speechRequests() = sent.count { it == """{"type":"response.create"}""" }
        fun results() = sent.filter { "function_call_output" in it }.map { Json.parseToJsonElement(it).jsonObject["item"]!!.jsonObject.let { i -> i["call_id"]!!.jsonPrimitive.content to untag(i["output"]!!.jsonPrimitive.content) } }
        fun task() = tasks.tasks.values.single()
    }
    private val readback = "Message to FriendA on Test chat: \"Dinner at 8\". Send it?"

    /** Asks for the message: the voice is handed the readback, in code's words. */
    private fun TestScope.offered(r: Rig) {
        r.owner("u1", "tell FriendA dinner at 8"); r.call("c1"); advanceUntilIdle()
        r.results().single() shouldBe ("c1" to VoiceDesk.READ + readback)
    }

    /** The phone, 4 Dec: the owner said "send" over the end of "Send it?". Talking over the question is an answer like any other. */
    @Test fun aYesSaidOverTheEndOfTheQuestionSendsOnce() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8")); offered(r)
        val calls = r.brainCalls
        r.starts("u2"); r.stops("u2") // while the readback still plays; its words come after the tool call
        r.answers("a1", true); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8"); r.task().state shouldBe TaskState.DONE
        r.results().last() shouldBe ("a1" to "Sent.")
        r.brainCalls shouldBe calls // nothing prepared again
    }

    /** 12 Dec walk: the line can drop while a yes is sending. The message goes once, never again, and the new line says where it stands. */
    @Test fun aLineLostWhileAYesSendsSendsOnceAndTheNewLineSaysWhereItStands() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), handMs = 5_000); offered(r)
        r.owner("u2", "send it"); r.answers("a1", true); runCurrent()
        val before = r.sent.size
        r.reconnect(); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8")
        r.task().state shouldBe TaskState.DONE
        val after = r.sent.drop(before)
        after.any { VoiceLink.BACK in it } shouldBe true
        after.any { VoiceDesk.EARLIER in it } shouldBe true // where the message stands, said on the new line
    }

    /** Phone, 11 Dec: one thread with a message and more after it. What Misura does once the yes sent the message is said too. */
    @Test fun whatComesAfterASpokenYesIsSaid() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("Found 3 cafés."), carriesOn = true); offered(r)
        r.owner("u2", "send it"); r.answers("a1", true); advanceUntilIdle()
        r.results().last() shouldBe ("a1" to "Sent.")
        r.sent.any { "Found 3 cafés." in it } shouldBe true
    }

    /** Nothing left after the yes: the model ends quietly and the voice adds nothing to its "Sent." (no "No result"). */
    @Test fun aQuietEndAfterAYesSaysNothingMore() = go {
        val quiet = buildJsonObject { put("quiet", true) }
        val r = Rig(this, draft("FriendA", "Dinner at 8"), BrainReply.Calls(model { putJsonObject("functionCall") { put("name", "answer"); put("args", quiet) } }, listOf(ToolCall(null, "answer", quiet))), carriesOn = true); offered(r)
        r.owner("u2", "send it"); val before = r.sent.size
        r.answers("a1", true); advanceUntilIdle()
        r.results().last() shouldBe ("a1" to "Sent.")
        r.sent.drop(before).filterNot { "function_call_output" in it || "response.create" in it }.filter { "\"text\"" in it || "input_text" in it } shouldBe emptyList()
    }

    /** Codex P2 (11 Dec review): what is left after the yes is another message: said to wait on the phone, and what comes after its send is said too. */
    @Test fun aNextMessageAfterTheYesIsFollowedToTheEnd() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), draft("FriendA", "Bring wine"), says("Found 3 cafés."), carriesOn = true); offered(r)
        r.owner("u2", "send it"); r.answers("a1", true); advanceUntilIdle()
        r.sent.any { VoiceDesk.NEEDS_OK in it } shouldBe true
        val second = r.tasks.tasks.values.single { it.state == TaskState.NEEDS_APPROVAL }
        r.controller.approve(second.id, second.payload!!.digest())?.let { r.controller.execute(second.id) }; advanceUntilIdle()
        r.sent.any { "Found 3 cafés." in it } shouldBe true
    }

    /** Codex P2 (11 Dec review): work after a yes keeps the call open (busy) and is carried over if the call ends meanwhile. */
    @Test fun workAfterAYesKeepsTheCallBusyAndIsCarriedOver() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("Found 3 cafés."), carriesOn = true); offered(r)
        r.holdAt = 2
        r.owner("u2", "send it"); r.answers("a1", true); advanceTimeBy(10_000); runCurrent() // the held call stays well inside the turn's limit
        r.brainCalls shouldBe 2
        r.link.busy shouldBe true
        (VoiceWork::class.java.getDeclaredField("desk").apply { isAccessible = true }.get(r.work) as VoiceDesk).unanswered.keys.size shouldBe 1 // a new click carries it
        r.hold.complete(Unit); advanceUntilIdle()
        r.link.busy shouldBe false
    }

    /** Codex P2 (5 Dec): "Send it, and what time is it?" split by the voice into two parts: the "send it" part answers the readback. */
    @Test fun aYesInOneBreathWithAnotherRequestStillAnswersTheReadback() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("It's three.")); offered(r)
        r.owner("u2", "send it and what time is it")
        r.link.message(buildJsonObject { put("type", "response.done"); putJsonObject("response") { put("status", "completed"); putJsonArray("output") {
            listOf(Triple("c2", 1, "send it"), Triple("c3", null, "what time is it")).forEach { (id, thread, words) -> addJsonObject { put("type", "function_call"); put("name", "do_work"); put("call_id", id)
                put("arguments", buildJsonObject { thread?.let { put("thread", it) }; put("words", words) }.toString()) } } } } }.toString()); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8"); r.task().state shouldBe TaskState.DONE
        r.results().toMap()["c2"] shouldBe "Sent."
    }

    /** The phone, 4 Dec: a "send" handed over as a request made Misura prepare the message again, three times. It answers the readback instead. */
    @Test fun aYesHandedOverAsARequestSendsAndIsNeverANewRequest() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8")); offered(r)
        val calls = r.brainCalls
        r.owner("u2", "Send."); r.call("c2"); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8"); r.results().last() shouldBe ("c2" to "Sent.")
        r.brainCalls shouldBe calls
    }

    /** Codex review 4 Dec: a correction with "send" in it is a request, never a yes. */
    @Test fun aCorrectionWithSendInItReachesMisuraAndSendsNothing() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("Okay.")); offered(r)
        r.owner("u2", "send it to FriendB instead"); r.call("c2"); advanceUntilIdle()
        r.told.last() shouldBe "send it to FriendB instead"
        r.hand.sent shouldBe emptyList(); r.task().state shouldBe TaskState.NEEDS_APPROVAL
    }

    /** Astra 16 Dec (1), Codex P1b: the owner starts a correction on Home after the readback; a yes said before it lands sends nothing. */
    @Test fun aYesWhileACorrectionFromHomeRunsSendsNothing() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), asks("Nine tonight or tomorrow?")); offered(r)
        r.holdAt = 2
        val sid = r.store.s.values.first { it.message != null }.id
        r.agent.followUp(sid, "change it to nine"); runCurrent()
        r.owner("u2", "yes"); r.answers("a1", true); advanceTimeBy(5_000)
        r.hand.sent shouldBe emptyList()
        r.hold.complete(Unit); advanceUntilIdle()
        r.hand.sent shouldBe emptyList(); r.task().state shouldBe TaskState.NEEDS_APPROVAL
    }

    /** Codex P1b, round 3: a correction from Home is queued and still reading its messages (nothing written yet) when the yes comes; the yes
     *  waits its turn behind it and then finds the session moved on, so it sends nothing. */
    @Test fun aYesBeforeACorrectionFromHomeStartsSendsNothing() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), asks("Nine tonight or tomorrow?")); offered(r)
        val sid = r.store.s.values.first { it.message != null }.id
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); r.tasks.gate = gate
        r.agent.followUp(sid, "change it to nine"); runCurrent()
        r.store.load(sid)!!.status shouldBe com.misura.core.agent.SessionStatus.IDLE // queued, nothing written yet
        r.owner("u2", "yes"); r.answers("a1", true); runCurrent()
        gate.complete(Unit); advanceUntilIdle()
        r.hand.sent shouldBe emptyList(); r.task().state shouldBe TaskState.NEEDS_APPROVAL
    }

    @Test fun aNoLeavesItAndSaysSo() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8")); offered(r)
        r.owner("u2", "no"); r.answers("a1", false); advanceUntilIdle()
        r.hand.sent shouldBe emptyList(); r.task().state shouldBe TaskState.CANCELLED
        r.results().last() shouldBe ("a1" to LEFT_IT)
    }

    /** A yes belongs to the readback: one the voice made up before the owner spoke gets the readback again; a second yes sends nothing. */
    @Test fun aMadeUpYesIsReadBackAgainAndASecondYesSendsNothing() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8")); offered(r)
        r.answers("a1", true); advanceUntilIdle() // the owner said nothing
        r.hand.sent shouldBe emptyList(); r.results().last() shouldBe ("a1" to VoiceDesk.READ + readback)
        r.owner("u2", "yes"); r.answers("a2", true); advanceUntilIdle()
        r.owner("u3", "yes"); r.answers("a3", true); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8") // once
        r.results().last() shouldBe ("a3" to VoiceDesk.NOTHING_ASKED)
    }

    /** Codex review 4 Dec: small talk the voice answers itself comes between: a later yes gets the readback again, not a send. */
    @Test fun aYesAfterSmallTalkIsReadBackAgainFirst() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8")); offered(r)
        r.owner("u2", "what's your favourite colour") // the voice answers it itself, no tool
        r.owner("u3", "yes"); r.answers("a1", true); advanceUntilIdle()
        r.hand.sent shouldBe emptyList(); r.results().last() shouldBe ("a1" to VoiceDesk.READ + readback)
        r.owner("u4", "yes"); r.answers("a2", true); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8")
    }

    /** Codex re-check 4 Dec: after the readback came again, a "Send." handed over still answers it, though small talk came before. */
    @Test fun aSendHandedOverAfterSmallTalkAndASecondReadbackSends() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8")); offered(r)
        val calls = r.brainCalls
        r.owner("u2", "what is your favourite colour")
        r.owner("u3", "yes"); r.answers("a1", true); advanceUntilIdle()
        r.results().last() shouldBe ("a1" to VoiceDesk.READ + readback)
        r.owner("u4", "Send."); r.call("c2"); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8"); r.brainCalls shouldBe calls
    }

    @Test fun aQuestionAfterTheReadbackEndsItAndALaterYesSendsNothing() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("It is noon.")); offered(r)
        r.owner("u2", "what time is it"); r.call("c2"); advanceUntilIdle()
        r.results().last() shouldBe ("c2" to "It is noon.")
        r.answers("a1", true); advanceUntilIdle()
        r.hand.sent shouldBe emptyList(); r.task().state shouldBe TaskState.NEEDS_APPROVAL
    }

    /** The phone, 4 Dec: café search, Spotify and a message in one conversation all went into one thread and cut each other off.
     *  Each new request is now its own session; every call gets its own result. */
    @Test fun threeRequestsInOneConversationAreThreeThreadsEachAnswered() = go {
        val r = Rig(this, says("Found 3 cafés."), says("Playing."), says("It is noon."))
        r.owner("u1", "find cafés nearby"); r.call("c1")
        r.owner("u2", "play jazz on spotify"); r.call("c2")
        r.owner("u3", "what time is it"); r.call("c3"); advanceUntilIdle()
        r.store.s.size shouldBe 3
        r.results().toMap() shouldBe mapOf("c1" to "Found 3 cafés.", "c2" to "Playing.", "c3" to "It is noon.")
    }

    @Test fun aFollowUpGoesOnInTheSameThread() = go {
        val r = Rig(this, says("Found 3 cafés."), says("The second one is quiet."))
        r.owner("u1", "find cafés nearby"); r.call("c1"); advanceUntilIdle()
        r.owner("u2", "which one is quiet"); r.call("c2", thread = 1); advanceUntilIdle()
        r.store.s.size shouldBe 1; r.results().last() shouldBe ("c2" to "The second one is quiet.")
    }

    /** Codex audit: another thread's result never lands between a readback and its yes, so the yes sends the message read out. */
    @Test fun aReadbackYesIsNotTakenByAnotherThreadsResult() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("It is noon."))
        r.owner("u1", "tell FriendA dinner at 8"); r.call("c1")
        r.owner("u2", "what time is it"); r.call("c2"); advanceTimeBy(10_000) // inside the readback's minute
        r.results() shouldBe listOf("c1" to VoiceDesk.READ + readback) // the time waits for the answer
        r.owner("u3", "yes"); r.answers("a1", true); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8")
        r.results().map { it.first } shouldBe listOf("c1", "a1", "c2")
    }

    /** Codex review: a result ending in a question is waiting for its answer when a message's readback is ready: the readback waits
     *  behind it, so a yes to that question never sends the message unheard, and the yes goes on in the question's thread (floor, 15 Dec). */
    @Test fun aReadbackWaitsUntilTheVoiceHasSaidTheResultBeforeIt() = go {
        val r = Rig(this, says("Found 3 cafés. Want directions?"), draft("FriendA", "Dinner at 8"), says("Directions to the first one."))
        r.owner("u1", "find cafés"); r.call("c1")
        r.owner("u2", "tell FriendA dinner at 8"); r.call("c2"); advanceTimeBy(10_000)
        r.results() shouldBe listOf("c1" to "Found 3 cafés. Want directions?") // waits for its answer
        r.owner("u3", "yes"); r.answers("a1", true); advanceTimeBy(10_000) // to the directions
        r.hand.sent shouldBe emptyList()
        r.told.last() shouldBe "yes"; r.store.s.size shouldBe 2
        r.results().last { it.first == "c2" }.second shouldBe VoiceDesk.READ + readback // read out afterwards
    }

    /** Codex review: Don't on Home while a readback waits frees the conversation; the next result is said. */
    @Test fun aReadbackHandledOnHomeNoLongerHoldsOtherResults() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("It is noon."))
        r.owner("u1", "tell FriendA dinner at 8"); r.call("c1")
        r.owner("u2", "what time is it"); r.call("c2"); advanceTimeBy(8_000)
        r.results().map { it.first } shouldBe listOf("c1")
        val sid = r.store.s.values.first { it.message != null }.id
        val w = ControllerVoiceSends(r.tasks, r.controller).waiting(listOf(r.task().id)).single()
        r.agent.declineDraft(sid, listOf(w.taskId to w.digest)).await() shouldBe true; advanceTimeBy(4_000) // a few seconds later
        r.results().last() shouldBe ("c2" to "It is noon.")
        r.hand.sent shouldBe emptyList()
    }

    /** The phone, 4 Dec: "message Instinct" then "find cafés": the café thread drafted the message too and asked "which app?" again.
     *  A new thread's background leaves out what was said for other requests. */
    @Test fun aNewThreadDoesNotSeeAnotherRequestsWords() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("Found 3 cafés."))
        r.owner("u1", "tell FriendA dinner at 8"); r.call("c1"); advanceUntilIdle()
        r.owner("u2", "find cafés nearby"); r.call("c2"); advanceUntilIdle()
        val cafe = r.asks.single { "find cafés nearby" in it }
        ("FriendA" in cafe) shouldBe false
    }

    /** Gemini has no answer tool: the old way, the message waits for the OK on the phone. */
    @Test fun geminiKeepsTheOldWaitingLine() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), codec = GeminiVoice({ "fixture-token" }, "fixture-project"))
        r.link.message("""{"setupComplete":{}}""")
        r.link.message("""{"serverContent":{"inputTranscription":{"text":"tell FriendA dinner at 8"}}}"""); r.link.message("""{"serverContent":{"turnComplete":true}}""")
        r.link.message("""{"toolCall":{"functionCalls":[{"id":"c1","name":"do_work"}]}}"""); advanceUntilIdle()
        r.sent.last { "toolResponse" in it } shouldContain VoiceDesk.NEEDS_OK
        r.sent.none { VoiceDesk.READ in it } shouldBe true
        r.sent.first() shouldContain WAITS_OK.trim()
    }

    // ---- 15 Dec: one floor queue for everything Misura says; one owner turn = one decision (plan voice-floor-2026-12-15). ----

    /** 15 Dec walk (a): Misura asked a question; the voice heard "yes" and called answer_send before the transcript came. The yes goes on
     *  in that thread as the owner's own words, not dropped as "nothing was read out". */
    @Test fun aYesToMisurasQuestionReachesItsThread() = go {
        val r = Rig(this, asks("Shall I book it for 8?"), says("Booked for 8."))
        r.owner("u1", "book a table at the corner place"); r.call("c1"); advanceUntilIdle()
        r.results().single() shouldBe ("c1" to "Shall I book it for 8?")
        r.starts("u2"); r.stops("u2"); r.answers("a1", true); r.late("u2", "yes"); advanceUntilIdle()
        r.store.s.size shouldBe 1
        r.told.last() shouldBe "yes"
        r.results().last() shouldBe ("a1" to "Booked for 8.")
    }

    /** Astra P1: "Want me to take you there?" at the end of an answer is a question like any other (what is spoken decides): the yes goes
     *  to its thread, and a readback waiting behind it cannot take that yes. */
    @Test fun aYesToATrailingTakeYouThereReachesItsThreadAndNeverSendsTheDraftBehindIt() = go {
        val r = Rig(this, says("Café Aën is 5 minutes away. Want me to take you there?"), draft("FriendA", "Dinner at 8"), says("Navigating, walking to Café Aën."))
        r.owner("u1", "where is café aen"); r.call("c1")
        r.owner("u2", "tell FriendA dinner at 8"); r.call("c2"); advanceTimeBy(10_000)
        r.results().map { it.first } shouldBe listOf("c1")
        r.starts("u3"); r.stops("u3"); r.answers("a1", true); r.late("u3", "yes"); advanceTimeBy(10_000)
        r.hand.sent shouldBe emptyList(); r.task().state shouldBe TaskState.NEEDS_APPROVAL
        r.told.last() shouldBe "yes"; r.store.s.size shouldBe 2
        r.results().toMap()["c2"] shouldBe VoiceDesk.READ + readback // next in the queue
        advanceTimeBy(65_000) // nobody answers the readback: its minute ends, the answer's result is said
        r.results().toMap()["a1"] shouldBe "Navigating, walking to Café Aën."
        r.hand.sent shouldBe emptyList()
    }

    /** Codex P1 (15 Dec): a filler the voice answered itself leaves Misura's question open; a readback behind it never takes the next yes. */
    @Test fun aFillerKeepsTheQuestionAndAYesNeverSendsAnUnreadMessage() = go {
        val r = Rig(this, asks("Shall I book it for 8?"), draft("FriendA", "Dinner at 8"), says("Booked for 8."))
        r.owner("u1", "book a table at the corner place"); r.call("c1")
        r.owner("u2", "tell FriendA dinner at 8"); r.call("c2"); advanceTimeBy(10_000)
        r.results() shouldBe listOf("c1" to "Shall I book it for 8?")
        r.owner("u3", "uh"); r.voiceAnswers(); advanceTimeBy(10_000)
        r.results().map { it.first } shouldBe listOf("c1") // still waits
        r.owner("u4", "yes"); r.answers("a1", true); advanceTimeBy(10_000)
        r.hand.sent shouldBe emptyList()
        r.told.last().endsWith("yes") shouldBe true // to the question's thread (the filler before it is the owner's words too, as ever)
        r.store.s.size shouldBe 2
    }

    /** Owner rule (4 Dec, 15 Dec): a readback can take a yes once its speech request went out, even a yes over it. Before that, a yes sends nothing. */
    @Test fun aYesBeforeTheReadbacksSpeechRequestWentOutSendsNothing() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"))
        r.owner("u1", "tell FriendA dinner at 8"); r.call("c1"); r.voiceBusy(); advanceUntilIdle() // the voice is still saying "on it"
        r.results().single() shouldBe ("c1" to VoiceDesk.READ + readback)
        val asked = r.speechRequests()
        r.owner("u2", "yes"); r.answers("a1", true); advanceUntilIdle()
        r.hand.sent shouldBe emptyList(); r.task().state shouldBe TaskState.NEEDS_APPROVAL
        (r.speechRequests() > asked) shouldBe true // now it went out
        r.owner("u3", "yes"); r.answers("a2", true); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8")
    }

    /** One breath, both orders, transcript early or late, to a question or a readback: the answer goes where it belongs, the rest is new. */
    private fun TestScope.oneBreath(answerFirst: Boolean, late: Boolean, readbackAsked: Boolean) {
        val r = if (readbackAsked) Rig(this, draft("FriendA", "Dinner at 8"), says("It is noon."), says("Okay."))
                else Rig(this, asks("Shall I book it for 8?"), says("Booked for 8."), says("It is noon."), says("Okay."))
        if (readbackAsked) offered(r) else { r.owner("u1", "book a table at the corner place"); r.call("c1"); advanceUntilIdle() }
        val yes = if (readbackAsked) "send it" else "yes"
        val whole = if (answerFirst) "$yes, and what time is it" else "what time is it, and $yes"
        val parts = listOf(r.answerSend("a1", true, yes), r.doWork("c2", words = "what time is it")).let { if (answerFirst) it else it.reversed() }
        if (late) { r.starts("u2"); r.stops("u2"); r.responds(*parts.toTypedArray()); r.late("u2", whole) }
        else { r.owner("u2", whole); r.responds(*parts.toTypedArray()) }
        advanceUntilIdle()
        if (readbackAsked) { r.hand.sent shouldBe listOf("Dinner at 8"); r.results().toMap()["a1"] shouldBe "Sent." }
        else { r.told.contains("yes") shouldBe true; r.results().toMap()["a1"] shouldBe "Booked for 8." }
        r.told.count { it == "what time is it" } shouldBe 1
        r.results().toMap()["c2"] shouldBe "It is noon."
        r.store.s.size shouldBe 2
        // Words are used once: the next request is only its own words.
        r.owner("u3", "thanks"); r.call("c3"); advanceUntilIdle()
        r.told.last() shouldBe "thanks"
    }
    @Test fun yesAndARequestEarlyToAQuestion() = go { oneBreath(answerFirst = true, late = false, readbackAsked = false) }
    @Test fun yesAndARequestLateToAQuestion() = go { oneBreath(answerFirst = true, late = true, readbackAsked = false) }
    @Test fun aRequestAndYesEarlyToAQuestion() = go { oneBreath(answerFirst = false, late = false, readbackAsked = false) }
    @Test fun aRequestAndYesLateToAQuestion() = go { oneBreath(answerFirst = false, late = true, readbackAsked = false) }
    @Test fun yesAndARequestEarlyToAReadback() = go { oneBreath(answerFirst = true, late = false, readbackAsked = true) }
    @Test fun yesAndARequestLateToAReadback() = go { oneBreath(answerFirst = true, late = true, readbackAsked = true) }
    @Test fun aRequestAndYesEarlyToAReadback() = go { oneBreath(answerFirst = false, late = false, readbackAsked = true) }
    @Test fun aRequestAndYesLateToAReadback() = go { oneBreath(answerFirst = false, late = true, readbackAsked = true) }

    /** 15 Dec walk (b): the answer to a readback whose transcript comes after the tool call never rides along with the next request. */
    @Test fun aReadbackAnswersLateTranscriptNeverJoinsTheNextRequest() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), says("It is noon.")); offered(r)
        r.starts("u2"); r.stops("u2"); r.answers("a1", true); r.late("u2", "yes"); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8")
        r.owner("u3", "what time is it"); r.call("c2"); advanceUntilIdle()
        r.told.last() shouldBe "what time is it"
    }

    /** A yes when nothing was asked: nothing sent, nothing handed over, and the yes never joins the next request. */
    @Test fun aYesWhenNothingWasAskedSendsAndLeaksNothing() = go {
        val r = Rig(this, says("It is noon."))
        r.starts("u1"); r.stops("u1"); r.answers("a1", true); r.late("u1", "yes"); advanceUntilIdle()
        r.results().single() shouldBe ("a1" to VoiceDesk.NOTHING_ASKED)
        r.brainCalls shouldBe 0; r.tasks.tasks shouldBe emptyMap()
        r.owner("u2", "what time is it"); r.call("c1"); advanceUntilIdle()
        r.told.single() shouldBe "what time is it"
    }

    /** 15 Dec walk (c): thread 2's result came right after thread 1's question and buried it. Now it waits until the question is
     *  answered, and a reply without a thread goes to the question at the front. */
    @Test fun aWaitingQuestionIsNotTalkedOverAndTheReplyGoesToIt() = go {
        val r = Rig(this, asks("Shall I book it for 8?"), says("It is noon."), says("Booked for 8."))
        r.owner("u1", "book a table at the corner place"); r.call("c1")
        r.owner("u2", "what time is it"); r.call("c2"); advanceTimeBy(10_000)
        r.results() shouldBe listOf("c1" to "Shall I book it for 8?") // the time waits
        r.owner("u3", "yes please"); r.call("c3"); advanceUntilIdle()
        r.store.s.size shouldBe 2 // no new thread for the reply
        r.told.last() shouldBe "yes please"
        r.results().toMap() shouldBe mapOf("c1" to "Shall I book it for 8?", "c2" to "It is noon.", "c3" to "Booked for 8.")
    }

    /** Codex P2 (15 Dec): "Should I add that she brings wine?" said beside a waiting draft is a question: its yes goes to that thread and sends nothing. */
    @Test fun aQuestionBesideADraftGetsItsAnswer() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), asks("Should I add that she brings wine?"), draft("FriendA", "Dinner at 8, bring wine")); offered(r)
        r.owner("u2", "also about wine"); r.call("c2", thread = 1); advanceTimeBy(10_000) // the readback waits behind the question
        r.results().last() shouldBe ("c2" to "Should I add that she brings wine?")
        r.owner("u3", "yes"); r.answers("a1", true); advanceTimeBy(10_000)
        r.hand.sent shouldBe emptyList()
        r.told.last() shouldBe "yes"; r.store.s.size shouldBe 1
    }

    /** Codex P2 (15 Dec): a question Misura asks after a spoken yes sent the message (the after-send path) waits for its answer like any other. */
    @Test fun aQuestionAfterASendGetsItsAnswer() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), asks("Shall I book a table too?"), says("Booked."), carriesOn = true); offered(r)
        r.owner("u2", "send it"); r.answers("a1", true); advanceUntilIdle()
        r.sent.any { "Shall I book a table too?" in it } shouldBe true
        r.owner("u3", "yes"); r.answers("a2", true); advanceUntilIdle()
        r.told.last() shouldBe "yes"
        r.results().last() shouldBe ("a2" to "Booked.")
    }

    /** Codex P2 (15 Dec): the line drops (Wi-Fi to mobile) while Misura's question waits: the new line asks it again and the yes reaches it. */
    @Test fun aQuestionWaitingWhenTheLineDropsIsAskedAgainAndAnswered() = go {
        val r = Rig(this, asks("Shall I book it for 8?"), says("Booked for 8."))
        r.owner("u1", "book a table at the corner place"); r.call("c1"); advanceUntilIdle()
        val before = r.sent.size
        r.reconnect(); advanceUntilIdle()
        r.sent.drop(before).any { "Shall I book it for 8?" in it } shouldBe true
        r.owner("u2", "yes"); r.answers("a1", true); advanceUntilIdle()
        r.told.last() shouldBe "yes"
        r.store.s.size shouldBe 1
    }

    /** Owner rule: a reconnect never carries a readback's approval. The new line reads it again; a yes begun before that went out sends nothing. */
    @Test fun aReadbackIsReadAgainAfterTheLineDropsAndItsOldApprovalIsGone() = go {
        val r = Rig(this, draft("FriendA", "Dinner at 8")); offered(r)
        val before = r.sent.size
        r.autoVoice = false // the new line's "I'm back" is still being said
        r.reconnect(); advanceUntilIdle()
        r.sent.drop(before).any { "Dinner at 8" in it && VoiceDesk.READ in it } shouldBe true // read again on the new line
        r.owner("u2", "yes"); r.answers("a1", true); advanceUntilIdle()
        r.hand.sent shouldBe emptyList()
        r.owner("u3", "yes"); r.answers("a2", true); advanceUntilIdle()
        r.hand.sent shouldBe listOf("Dinner at 8")
    }

    /** Codex P2 (15 Dec): a question nobody answers stops holding other results once its minute is up; a filler on the way doesn't restart it. */
    @Test fun anUnansweredQuestionStopsHoldingResultsAfterAMinute() = go {
        val r = Rig(this, asks("Shall I book it for 8?"), says("It is noon."))
        r.owner("u1", "book a table at the corner place"); r.call("c1")
        r.owner("u2", "what time is it"); r.call("c2"); advanceTimeBy(10_000)
        r.results().map { it.first } shouldBe listOf("c1")
        r.link.busy shouldBe true // a result still to say keeps the line open (VoiceService closes a quiet one)
        advanceTimeBy(30_000); r.owner("u3", "uh"); r.voiceAnswers(); advanceTimeBy(15_000)
        r.results().map { it.first } shouldBe listOf("c1")
        advanceTimeBy(20_000)
        r.results().map { it.first } shouldBe listOf("c1", "c2")
        r.link.busy shouldBe false
    }

    /** Codex P2 (15 Dec): the deadline survives a dropped line; the replayed question does not hold results for a new minute. */
    @Test fun theQuestionsMinuteSurvivesAReconnect() = go {
        val r = Rig(this, asks("Shall I book it for 8?"), says("It is noon."))
        r.owner("u1", "book a table at the corner place"); r.call("c1")
        r.owner("u2", "what time is it"); r.call("c2"); advanceTimeBy(40_000)
        r.results().map { it.first } shouldBe listOf("c1")
        val before = r.sent.size
        r.reconnect(); advanceTimeBy(5_000)
        r.sent.drop(before).any { "Shall I book it for 8?" in it } shouldBe true // asked again first
        r.sent.drop(before).none { "It is noon." in it } shouldBe true // still waits behind it
        advanceTimeBy(20_000) // 65 s after the question was first asked
        r.sent.drop(before).any { "It is noon." in it } shouldBe true
    }

    /** Astra P2: Home's dismissal of the asking thread moves the queue on at once. */
    @Test fun aQuestionDismissedOnHomeMovesTheQueueOn() = go {
        val r = Rig(this, asks("Shall I book it for 8?"), says("It is noon."))
        r.owner("u1", "book a table at the corner place"); r.call("c1")
        r.owner("u2", "what time is it"); r.call("c2"); advanceTimeBy(10_000)
        r.results().map { it.first } shouldBe listOf("c1")
        r.agent.dismiss(r.store.s.values.first { it.say is Say.Question }.id).await(); runCurrent()
        r.results().map { it.first } shouldBe listOf("c1", "c2")
    }

    /** Plan item 7: an answer belongs to what was at the front when the owner began. Words begun before the question was said never answer it. */
    @Test fun aLateTranscriptNeverAnswersANewerQuestion() = go {
        val r = Rig(this, asks("Shall I book it for 8?"))
        r.holdAt = 1
        r.owner("u1", "book a table at the corner place"); r.call("c1"); runCurrent()
        r.starts("u2"); r.stops("u2"); r.voiceAnswers() // the owner said something; the voice answered it itself
        r.hold.complete(Unit); advanceUntilIdle()
        r.results().single() shouldBe ("c1" to "Shall I book it for 8?")
        r.answers("a1", true); r.late("u2", "yes"); advanceUntilIdle() // a stray call about those older words
        r.told.none { it == "yes" } shouldBe true
        r.results().last() shouldBe ("a1" to VoiceDesk.NOTHING_ASKED)
    }

    /** A question alone, nothing behind it: it doesn't keep the line open (the question stays on the phone). */
    @Test fun aQuestionAloneDoesNotKeepTheLineBusy() = go {
        val r = Rig(this, asks("Shall I book it for 8?"))
        r.owner("u1", "book a table at the corner place"); r.call("c1"); advanceUntilIdle()
        r.results().single() shouldBe ("c1" to "Shall I book it for 8?")
        r.link.busy shouldBe false
    }

    // ---- Codex review of the floor (16 Dec). ----

    /** Codex P1: after a readback, "change it to nine" then a separate "yes". Both transcripts arrive while the correction's call waits for
     *  its words: the call is the first item's only, so the yes can never send the original draft through it. Both orders of the second
     *  item's commit (before or after the voice's response to the first). */
    private fun TestScope.correctionThenYes(secondCommittedFirst: Boolean) {
        val r = Rig(this, draft("FriendA", "Dinner at 8"), draft("FriendA", "Dinner at 9")); offered(r)
        r.starts("u2"); r.stops("u2"); r.voiceBusy() // the voice's response to "change it to nine" begins
        if (secondCommittedFirst) { r.starts("u3"); r.stops("u3") }
        r.link.message(buildJsonObject { put("type", "response.done"); putJsonObject("response") { put("status", "completed"); putJsonArray("output") { add(r.doWork("c2", thread = 1)) } } }.toString())
        if (!secondCommittedFirst) { r.starts("u3"); r.stops("u3") }
        r.late("u2", "change it to nine"); r.late("u3", "yes"); advanceTimeBy(10_000)
        r.hand.sent shouldBe emptyList()
        r.tasks.tasks.values.first { it.payload!!["content"] == "Dinner at 8" }.state shouldBe TaskState.CANCELLED // replaced, never sent
        r.told.last() shouldBe "change it to nine"
    }
    @Test fun aCorrectionThenAYesNeverSendsTheOriginal() = go { correctionThenYes(secondCommittedFirst = false) }
    @Test fun aCorrectionThenAYesCommittedBeforeTheCallNeverSendsTheOriginal() = go { correctionThenYes(secondCommittedFirst = true) }

    /** Codex P2: the line drops while the provider still holds a result behind the voice's own "I'm on it": its speech request never went
     *  out, so the new line says it. */
    @Test fun aResultHeldBehindTheVoiceWhenTheLineDropsIsSaidOnTheNewLine() = go {
        val r = Rig(this, says("It is noon."))
        r.owner("u1", "what time is it"); r.call("c1"); r.voiceBusy(); r.autoVoice = false; advanceUntilIdle()
        r.results().single() shouldBe ("c1" to "It is noon.") // in the conversation, not yet asked to be said
        val before = r.sent.size
        r.reconnect(); advanceUntilIdle()
        r.sent.drop(before).any { "It is noon." in it && VoiceDesk.EARLIER in it } shouldBe true
    }

    /** OpenAI's prompt and tools: the answer tool, and no "waits for an OK". */
    @Test fun openAiHasTheAnswerTool() = go {
        val r = Rig(this)
        val session = Json.parseToJsonElement(r.sent.first()).jsonObject["session"]!!.jsonObject
        session["instructions"]!!.jsonPrimitive.content.let { it shouldContain ANSWERS.trim(); (WAITS_OK.trim() in it) shouldBe false }
        session["tools"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content } shouldBe listOf(DO_WORK, STOP_WORK, ANSWER)
    }
}

/** The thread number every result starts with; its own cases check it. */
private fun untag(t: String) = t.replace(Regex("^\\[thread \\d+\\] "), "")

package com.misura.core.agent

import com.misura.core.task.Event
import com.misura.core.task.Payload
import com.misura.core.task.Task
import com.misura.core.task.TaskState
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test

class DraftTest {
    private class FakeDrafter(val chats: Map<String, String> = mapOf("frienda" to "FriendA")) : Drafter {
        val drafts = mutableListOf<Pair<String, String>>(); val discarded = mutableListOf<String>()
        override suspend fun discard(taskId: String): com.misura.core.task.Task? { discarded += taskId; return null }
        override suspend fun draft(to: String, text: String): Draft {
            drafts += to to text
            val name = chats[to.lowercase()] ?: return Draft.NoChat(to, chats.values.toList(), listOf("Learned chat" to "chat.learned"))
            return Draft.Ready("task-${drafts.size}", name, "Testchat")
        }
    }
    private fun draftCall(to: String, text: String) = call(DRAFT_MESSAGE, obj("to" to JsonPrimitive(to), "text" to JsonPrimitive(text)))

    private fun TestScope.agent(brain: Brain, drafter: Drafter?) = InMemorySessionStore().let { it to Agent(it, brain, emptyList(), { testScheduler.currentTime }, this, drafter = drafter) }

    /** A drafter whose tasks all still wait; "prep-…" ones were typed in an app by use_app (foundation step 1). */
    private class Waiting(val prepared: Map<String, Draft.Ready>, val chats: Map<String, String> = mapOf("frienda" to "FriendA")) : Drafter {
        val discarded = mutableListOf<String>(); private val made = mutableMapOf<String, Draft.Ready>()
        override suspend fun discard(taskId: String): com.misura.core.task.Task? { discarded += taskId; return null }
        override suspend fun draft(to: String, text: String): Draft {
            val name = chats[to.lowercase()] ?: return Draft.NoChat(to, emptyList())
            return Draft.Ready("task-${made.size + 1}", name, "Testchat").also { made[it.taskId] = it }
        }
        override suspend fun pending(taskId: String) = (made + prepared)[taskId]?.takeIf { taskId !in discarded }
    }
    /** Stands in for use_app stopped before Send with the message made a task: only the task id comes back. */
    private fun preparingApp(taskId: String) = object : Tool {
        override val spec = ToolSpec("use_app", "test", obj())
        override suspend fun run(args: kotlinx.serialization.json.JsonObject) = obj("prepared" to obj("taskId" to JsonPrimitive(taskId)), "name" to JsonPrimitive("Not from here"))
        override fun label(args: kotlinx.serialization.json.JsonObject) = "Working in the app"
        override fun summary(result: kotlinx.serialization.json.JsonObject): String? = null
    }
    private fun moreDraft(to: String, text: String) = call(DRAFT_MESSAGE, obj("to" to JsonPrimitive(to), "text" to JsonPrimitive(text), "more" to JsonPrimitive(true)))

    /** The card comes from the task, never the tool result's words; a quick-reply miss that falls back to the app keeps "more" (Codex P2). */
    @Test fun aMessagePreparedInAnAppAfterNoQuickReplyKeepsTheRequestGoing() = runTest {
        val d = Waiting(mapOf("prep-1" to Draft.Ready("prep-1", "Bob", "WhatsApp", "com.whatsapp")))
        val store = InMemorySessionStore()
        val agent = Agent(store, ScriptedBrain(moreDraft("Bob", "hi"), call("use_app", obj("app" to JsonPrimitive("com.whatsapp"), "goal" to JsonPrimitive("send hi to Bob")))),
            listOf(preparingApp("prep-1")), { testScheduler.currentTime }, this, drafter = d)
        val id = agent.start("tell Bob hi, then find a cafe", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.message shouldBe MessageCard("prep-1", "Bob", "WhatsApp")
    }

    @Test fun draftShowsApproveCardWithAWillStep() = runTest {
        val d = FakeDrafter()
        val (store, agent) = agent(ScriptedBrain(draftCall("FriendA", "There in 5")), d)
        val id = agent.start("tell FriendA we'll be there in 5", TurnOrigin.OWNER); advanceUntilIdle()
        val s = store.load(id)!!
        s.message shouldBe MessageCard("task-1", "FriendA", "Testchat")
        s.status shouldBe SessionStatus.IDLE
        s.steps.single().let { it.state shouldBe StepState.WILL; it.taskId shouldBe "task-1"; it.label shouldBe "Send to FriendA" }
        d.drafts shouldBe listOf("FriendA" to "There in 5")
    }

    @Test fun unknownChatGoesBackToTheModelWithTheChatsItCanUse() = runTest {
        val brain = ScriptedBrain(draftCall("Host", "hi"), call("ask", obj("line" to JsonPrimitive("Who's Host?"))))
        val (store, agent) = agent(brain, FakeDrafter())
        val id = agent.start("text Host", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.say.shouldBeInstanceOf<Say.Question>()
        val response = brain.seen[1].last().content["parts"]!!.jsonArray[0].jsonObject["functionResponse"]!!.jsonObject["response"]!!.jsonObject
        response["error"]!!.jsonPrimitive.content shouldContain "FriendA"
        response["error"]!!.jsonPrimitive.content shouldContain "Learned chat = chat.learned"
    }

    @Test fun anExplicitMessagingAppIsOfferedAndForwardedByPackage() = runTest {
        val drafted = mutableListOf<Triple<String, String, String?>>()
        val drafter = object : Drafter {
            override suspend fun draft(to: String, text: String): Draft = error("explicit app must use the bound overload")
            override suspend fun draft(to: String, text: String, app: String?): Draft {
                drafted += Triple(to, text, app)
                return Draft.Ready("bound", to, "Chat", app)
            }
            override suspend fun discard(taskId: String) = null
        }
        var offered: ToolSpec? = null
        val reply = call(DRAFT_MESSAGE, obj("to" to JsonPrimitive("Friend"), "text" to JsonPrimitive("hi"), "app" to JsonPrimitive("chat.expected")))
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                offered = tools.single { it.name == DRAFT_MESSAGE }
                return reply()
            }
        }
        val (_, agent) = agent(brain, drafter)
        agent.start("message Friend on Chat: hi", TurnOrigin.OWNER); advanceUntilIdle()
        drafted shouldBe listOf(Triple("Friend", "hi", "chat.expected"))
        offered!!.parameters["properties"]!!.jsonObject["app"]!!.jsonObject["type"]!!.jsonPrimitive.content shouldBe "STRING"
        offered!!.parameters["required"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("to", "text")
    }

    @Test fun malformedExplicitAppsNeverBecomeAnUnboundDraft() = runTest {
        for (app in listOf(JsonPrimitive(""), JsonPrimitive("  "), JsonPrimitive(42), JsonNull, obj(), JsonPrimitive("not a package"))) {
            val drafted = mutableListOf<String?>()
            val drafter = object : Drafter {
                override suspend fun draft(to: String, text: String): Draft = error("must use the bound overload")
                override suspend fun draft(to: String, text: String, app: String?): Draft {
                    drafted += app
                    return Draft.Ready("unexpected", to, "Chat", app)
                }
                override suspend fun discard(taskId: String) = null
            }
            val brain = ScriptedBrain(call(DRAFT_MESSAGE, obj("to" to JsonPrimitive("Friend"), "text" to JsonPrimitive("hi"), "app" to app)), text("Which app?"))
            val (store, agent) = agent(brain, drafter)
            val id = agent.start("message Friend on Chat: hi", TurnOrigin.OWNER); advanceUntilIdle()
            drafted shouldBe emptyList()
            store.load(id)!!.say shouldBe Say.Answer("Which app?")
        }
    }

    @Test fun severalDraftsInOneReplyShareOneCardAndARedraftRetiresAllOfThem() = runTest {
        val d = FakeDrafter(mapOf("neighborb" to "NeighborB", "guest" to "Guest"))
        fun two(a: String, b: String) = Calls(listOf(Triple(DRAFT_MESSAGE, obj("to" to JsonPrimitive("NeighborB"), "text" to JsonPrimitive(a)), "c1"), Triple(DRAFT_MESSAGE, obj("to" to JsonPrimitive("Guest"), "text" to JsonPrimitive(b)), "c2")))
        val brain = ScriptedBrain(two("Dinner at 8", "Dinner at 8"), two("Dinner at 9", "Dinner at 9"), text("Done."))
        val (store, agent) = agent(brain, d)
        val id = agent.start("tell NeighborB and Guest dinner is at 8", TurnOrigin.OWNER); advanceUntilIdle()
        // One card, both messages, each its own send task.
        store.load(id)!!.message shouldBe MessageCard("task-1", "NeighborB", "Testchat", also = listOf(MessageCard.Also("task-2", "Guest")))
        store.load(id)!!.message!!.all shouldBe listOf("task-1", "task-2")
        agent.followUp(id, "make it 9"); advanceUntilIdle()
        // The new pair replaces the old one whole: both old tasks are retired, none can still be tapped.
        store.load(id)!!.message shouldBe MessageCard("task-3", "NeighborB", "Testchat", also = listOf(MessageCard.Also("task-4", "Guest")))
        d.discarded shouldBe listOf("task-1", "task-2")
        // Some went out, one did not: the model hears which by their place on the card, never a name.
        agent.retrySend(id, store.load(id)!!.message!!.all, went = listOf(0), failed = listOf(1)); advanceUntilIdle()
        val told = brain.seen.last().last().content.toString()
        told shouldContain "number 1 went out"; told shouldContain "number 2 did not"; told.contains("Guest") shouldBe false
    }

    /** A reply's messages land on the card in one write: a screen that reads between saves never shows a part of the group (16 Dec). */
    @Test fun aThreeMessageReplyIsNeverSavedHalfBuilt() = runTest {
        val d = FakeDrafter(mapOf("neighborb" to "NeighborB", "guest" to "Guest", "frienda" to "FriendA"))
        val brain = ScriptedBrain(Calls(listOf("NeighborB", "Guest", "FriendA").mapIndexed { i, to -> Triple(DRAFT_MESSAGE, obj("to" to JsonPrimitive(to), "text" to JsonPrimitive("Dinner at 8")), "c$i") }))
        val inner = InMemorySessionStore(); val saved = mutableListOf<Session>()
        val store = object : SessionStore by inner { override suspend fun save(s: Session) { saved += s; inner.save(s) } }
        val agent = Agent(store, brain, emptyList(), { testScheduler.currentTime }, this, drafter = d)
        val id = agent.start("tell NeighborB, Guest and FriendA dinner is at 8", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.message!!.all shouldBe listOf("task-1", "task-2", "task-3")
        // Every save shows either no card or the whole group with all its send steps.
        saved.mapNotNull { s -> s.message?.let { it.all.size to s.steps.count { st -> st.taskId != null } } }.distinct() shouldBe listOf(3 to 3)
    }

    /** Codex P2 on step 1: after a send, a reply that drafts, ends quietly and drafts again leaves a new card that still carries on once sent. */
    @Test fun aQuietEndInTheReplyThatDraftsANewCardNeverFinishesThatCard() = runTest {
        val d = FakeDrafter(mapOf("frienda" to "FriendA", "neighborb" to "NeighborB", "guest" to "Guest"))
        fun drafting(to: String) = Triple(DRAFT_MESSAGE, obj("to" to JsonPrimitive(to), "text" to JsonPrimitive("Dinner at 8")), null as String?)
        val brain = ScriptedBrain(draftCall("FriendA", "hi"),
            Calls(listOf(drafting("NeighborB"), Triple("answer", obj("quiet" to JsonPrimitive(true)), null), drafting("Guest"))), text("All done."))
        val (store, agent) = agent(brain, d)
        val id = agent.start("tell FriendA hi, then NeighborB and Guest dinner is at 8", TurnOrigin.OWNER); advanceUntilIdle()
        agent.taskSent("task-1"); advanceUntilIdle()
        store.load(id)!!.message!!.let { it.all shouldBe listOf("task-2", "task-3"); it.told shouldBe false }
        agent.taskSent("task-3") { true }; advanceUntilIdle()
        brain.seen.size shouldBe 3 // the new card went out: the model hears so and goes on
        store.load(id)!!.say shouldBe Say.Answer("All done.")
    }

    /** Messages that wait for their tap until sent or retired, with a digest each (as the controller's tasks). */
    private class Tracked : Drafter {
        val waiting = mutableSetOf<String>(); val discarded = mutableListOf<String>(); private var n = 0
        override suspend fun draft(to: String, text: String): Draft = Draft.Ready("task-${++n}", to, "Testchat").also { waiting += it.taskId }
        override suspend fun discard(taskId: String): Task? { discarded += taskId; val was = waiting.remove(taskId)
            return Task(taskId, "message", if (was) TaskState.CANCELLED else TaskState.DONE, Payload(mapOf("name" to "FriendA")), emptyList(), 0, null) }
        /** The next look at a message waits for this. */
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        override suspend fun pending(taskId: String): Draft.Ready? { gate?.let { gate = null; it.await() }
            return if (taskId in waiting) Draft.Ready(taskId, "FriendA", "Testchat", digest = "d-$taskId") else null }
    }
    private val quietEnd = call("answer", obj("quiet" to JsonPrimitive(true)))

    /** Codex P2 on step 2: a send confirmed while another request runs is carried on after that request's answer, which stays. */
    @Test fun aSendConfirmedWhileAnotherRequestRunsCarriesOnAfterItsAnswer() = runTest {
        val d = Tracked(); val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val brain = ScriptedBrain(draftCall("FriendA", "hi"), { gate.await(); text("Found two.")() }, quietEnd)
        val (store, agent) = agent(brain, d)
        val id = agent.start("tell FriendA hi", TurnOrigin.OWNER); advanceUntilIdle()
        agent.followUp(id, "check Vinted"); runCurrent()
        d.waiting.clear(); agent.taskSent("task-1"); runCurrent() // tapped and confirmed while Vinted works
        gate.complete(Unit); advanceUntilIdle()
        brain.seen.size shouldBe 3; brain.seen.last().last().content.toString() shouldContain SENT_GO // the carry-on, after Vinted's answer
        store.load(id)!!.say shouldBe Say.Answer("Found two.") // a quiet end keeps the other answer (Astra 5)
        store.load(id)!!.message!!.told shouldBe true
    }

    /** Codex P2 on step 2: a reply that drafts the next message and ends quietly never reports the new card as all sent. */
    @Test fun aQuietEndBesideANewCardNeverSaysAllSent() = runTest {
        val d = Tracked(); var allSent = 0
        val brain = ScriptedBrain(draftCall("FriendA", "hi"), Calls(listOf(Triple(DRAFT_MESSAGE, obj("to" to JsonPrimitive("Guest"), "text" to JsonPrimitive("hi")), null), Triple("answer", obj("quiet" to JsonPrimitive(true)), null))))
        val store = InMemorySessionStore()
        val agent = Agent(store, brain, emptyList(), { testScheduler.currentTime }, this, drafter = d, onAllSent = { allSent++ })
        val id = agent.start("tell FriendA hi, then Guest", TurnOrigin.OWNER); advanceUntilIdle()
        d.waiting -= "task-1"; agent.taskSent("task-1"); advanceUntilIdle()
        store.load(id)!!.message!!.let { it.taskId shouldBe "task-2"; it.told shouldBe false }
        allSent shouldBe 0
    }

    /** Codex P2 on step 2: a question left beside a card that finished keeps the task the owner's, never filed as done. */
    @Test fun aQuestionLeftBesideAFinishedCardKeepsTheTaskYours() = runTest {
        val d = Tracked()
        val brain = ScriptedBrain(draftCall("FriendA", "hi"), call("ask", obj("line" to JsonPrimitive("Pay by card?"))), quietEnd)
        val (store, agent) = agent(brain, d)
        val id = agent.start("tell FriendA hi", TurnOrigin.OWNER); advanceUntilIdle()
        agent.followUp(id, "and pay for it"); advanceUntilIdle()
        d.waiting.clear(); agent.taskSent("task-1"); advanceUntilIdle()
        val s = store.load(id)!!
        s.say shouldBe Say.Question("Pay by card?")
        homeKind(s, com.misura.core.task.TaskState.DONE) shouldBe HomeKind.YOURS
        taskDone(s) { true } shouldBe false
    }

    /** Owner, 16 Dec: a card whose send failed stays across later answers until resolved; Try again is for that card only; a swipe dismisses it. */
    @Test fun aFailedCardStaysUntilItIsResolved() = runTest {
        val d = Tracked()
        val brain = ScriptedBrain(draftCall("FriendA", "hi"), text("Found two."), text("unused"))
        val (store, agent) = agent(brain, d)
        val id = agent.start("tell FriendA hi", TurnOrigin.OWNER); advanceUntilIdle()
        val card = store.load(id)!!.message!!
        d.waiting.clear() // the send failed: nothing waits for a tap any more
        agent.followUp(id, "check Vinted"); advanceUntilIdle()
        store.load(id)!!.message shouldBe card; store.load(id)!!.say shouldBe Say.Answer("Found two.")
        agent.retrySend(id, listOf("another"), emptyList(), listOf(0)); advanceUntilIdle()
        brain.seen.size shouldBe 2 // a Try again for a card no longer in front does nothing
        agent.dismissCard(id, card.all).await()
        store.load(id)!!.message shouldBe null; store.load(id)!!.say shouldBe Say.Answer("Found two.")
    }

    /** Astra 16 Dec (2): Don't retires the messages at once, ahead of a request running in the session, so a later Send cannot win. */
    @Test fun dontRetiresTheMessagesAtOnceWhileARequestRuns() = runTest {
        val d = Tracked(); val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val brain = ScriptedBrain(draftCall("FriendA", "hi"), { gate.await(); text("Found two.")() })
        val (store, agent) = agent(brain, d)
        val id = agent.start("tell FriendA hi", TurnOrigin.OWNER); advanceUntilIdle()
        agent.followUp(id, "check Vinted"); runCurrent()
        val left = agent.declineDraft(id, listOf("task-1" to "d-task-1")); runCurrent()
        d.discarded shouldBe listOf("task-1") // retired while Vinted still works
        gate.complete(Unit); advanceUntilIdle()
        left.await() shouldBe true
        // The card leaves; the running request's answer is not overwritten by the decline (Codex P2 on 0ae34ac).
        store.load(id)!!.message shouldBe null; store.load(id)!!.say shouldBe Say.Answer("Found two.")
    }

    /** Codex P2 on step 3: the process died after "Sent. Go on…" went in with the told card and before the model answered: at start the
     *  turn simply runs, the card is kept, and the carry-on is never said twice. */
    @Test fun aTurnTheProcessDiedInBeforeAnyModelReplyRunsAtStart() = runTest {
        val d = Tracked(); val store = InMemorySessionStore()
        val id = Agent(store, ScriptedBrain(draftCall("FriendA", "hi")), emptyList(), { testScheduler.currentTime }, this, drafter = d)
            .start("tell FriendA hi", TurnOrigin.OWNER); advanceUntilIdle()
        d.waiting.clear()
        val s = store.load(id)!!
        val words = kotlinx.serialization.json.buildJsonObject { put("role", JsonPrimitive("user")); put("parts", kotlinx.serialization.json.JsonArray(listOf(
            obj("text" to JsonPrimitive(SENT_GO)), obj("text" to JsonPrimitive(SENT_NOTE))))) }
        store.begin(s.copy(status = SessionStatus.THINKING, message = s.message!!.copy(told = true)), Turn("user", words, TurnOrigin.APP))
        val brain = ScriptedBrain(quietEnd)
        Agent(store, brain, emptyList(), { testScheduler.currentTime }, this, drafter = d).recover(); advanceUntilIdle()
        brain.seen.size shouldBe 1
        store.load(id)!!.let { it.status shouldBe SessionStatus.IDLE; it.message!!.told shouldBe true; it.say shouldBe null }
        store.turns(id).count { SENT_GO in turnTexts(it) } shouldBe 1
    }

    /** Codex P2 on 895be5b: words that arrive while start is checking an interrupted turn come after that turn runs again, never before it. */
    @Test fun wordsSaidWhileStartChecksAnInterruptedTurnComeAfterIt() = runTest {
        val d = Tracked(); val store = InMemorySessionStore()
        val id = Agent(store, ScriptedBrain(draftCall("FriendA", "hi")), emptyList(), { testScheduler.currentTime }, this, drafter = d)
            .start("tell FriendA hi", TurnOrigin.OWNER); advanceUntilIdle()
        d.waiting.clear()
        val s = store.load(id)!!
        val words = kotlinx.serialization.json.buildJsonObject { put("role", JsonPrimitive("user")); put("parts", kotlinx.serialization.json.JsonArray(listOf(
            obj("text" to JsonPrimitive(SENT_GO)), obj("text" to JsonPrimitive(SENT_NOTE))))) }
        store.begin(s.copy(status = SessionStatus.THINKING, message = s.message!!.copy(told = true)), Turn("user", words, TurnOrigin.APP))
        val brain = ScriptedBrain(quietEnd, text("Found two."))
        val agent = Agent(store, brain, emptyList(), { testScheduler.currentTime }, this, drafter = d)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>(); d.gate = gate
        val started = backgroundScope.launch { agent.recover() }; runCurrent() // start is checking the session
        agent.followUp(id, "check Vinted"); runCurrent()
        gate.complete(Unit); advanceUntilIdle(); started.join(); advanceUntilIdle()
        brain.seen.size shouldBe 2
        turnTexts(brain.seen[0].last()) shouldContain SENT_GO // the interrupted turn first, with its own history
        store.load(id)!!.say shouldBe Say.Answer("Found two.")
    }

    /** 13 Dec, hand task 56 (ported from the earlier branch): Send on a card never waits for a request running in its conversation. */
    @Test fun sendOnACardDoesNotWaitForARequestRunningInTheSameConversation() = runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val brain = ScriptedBrain(draftCall("NeighborB", "hi"), { gate.await(); text("Found two.")() })
        val store = InMemorySessionStore()
        val agent = Agent(store, brain, emptyList(), { testScheduler.currentTime }, this, drafter = FakeDrafter(mapOf("neighborb" to "NeighborB")))
        val id = agent.start("say hi to NeighborB", TurnOrigin.OWNER); advanceUntilIdle()
        val card = store.load(id)!!.message!!
        agent.followUp(id, "check Vinted for a Nothing Ear 3"); runCurrent()
        store.load(id)!!.status shouldBe SessionStatus.THINKING
        val resumed = agent.resumeDraft(id, card.taskId); runCurrent()
        resumed.isCompleted shouldBe true // the tap goes on to send now, not when Vinted is done
        gate.complete(Unit); advanceUntilIdle()
    }

    @Test fun withoutADrafterTheToolIsNotOffered() = runTest {
        var offered: List<String> = emptyList()
        val brain = object : Brain { override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply { offered = tools.map { it.name }; return text("ok")() } }
        val (_, agent) = agent(brain, null); agent.start("hi", TurnOrigin.OWNER); advanceUntilIdle()
        offered.contains(DRAFT_MESSAGE) shouldBe false
        val (_, agent2) = agent(brain, FakeDrafter()); agent2.start("hi", TurnOrigin.OWNER); advanceUntilIdle()
        offered shouldContain DRAFT_MESSAGE
    }

    @Test fun redraftDiscardsTheReplacedDraft() = runTest {
        val d = FakeDrafter()
        val (store, agent) = agent(ScriptedBrain(draftCall("FriendA", "There in 5"), draftCall("FriendA", "Running late")), d)
        val id = agent.start("tell FriendA", TurnOrigin.OWNER); advanceUntilIdle()
        agent.followUp(id, "say I'm late"); advanceUntilIdle()
        d.discarded shouldBe listOf("task-1")
        store.load(id)!!.message!!.taskId shouldBe "task-2"
    }

    private fun task(state: TaskState) = Task("t", "message", state, Payload(mapOf("name" to "FriendA", "content" to "There in 5")), emptyList(), 0, null)
    private val will = Step("s", 1, "Send to FriendA", StepState.WILL, null, 0, taskId = "t")

    @Test fun sendStepFollowsItsTask() {
        will.live(task(TaskState.NEEDS_APPROVAL), false).state shouldBe StepState.WILL
        will.live(task(TaskState.EXECUTING), false).let { it.state shouldBe StepState.RUNNING; it.label shouldBe "Sending to FriendA" }
        will.live(task(TaskState.OUTCOME_UNKNOWN), true).state shouldBe StepState.RUNNING
        will.live(task(TaskState.OUTCOME_UNKNOWN), false).let { it.state shouldBe StepState.FAILED; it.result shouldBe "not confirmed" }
        will.live(task(TaskState.DONE), false).let { it.state shouldBe StepState.DONE; it.result shouldBe "To FriendA: “There in 5”" }
        will.live(task(TaskState.FAILED), false).state shouldBe StepState.FAILED
    }

    @Test fun sendingClockStartsAtTheTapNotTheDraft() {
        val tapped = task(TaskState.EXECUTING).copy(history = listOf(Event(66_000, TaskState.NEEDS_APPROVAL, TaskState.EXECUTING, "approved")))
        will.live(tapped, false).startedAt shouldBe 66_000
    }

    @Test fun replacedDraftLeavesNoLineButASentOneKeepsItsTick() {
        val old = will.copy(id = "o", taskId = "old"); val sent = will.copy(id = "x", taskId = "sent"); val now = will.copy(id = "n", taskId = "new")
        val gone = will.copy(id = "g", taskId = "gone")
        val tasks = mapOf("old" to task(TaskState.NEEDS_APPROVAL), "sent" to task(TaskState.DONE), "new" to task(TaskState.NEEDS_APPROVAL), "gone" to task(TaskState.CANCELLED))
        val shown = shownSteps(listOf(sent, old, gone, now), MessageCard("new", "FriendA", "Testchat"), { tasks[it] }, { false })
        shown.map { it.id to it.state } shouldBe listOf("x" to StepState.DONE) // the one will line repeats the card, so it hides
    }

    private fun draftMore(to: String, text: String) = call(DRAFT_MESSAGE, obj("to" to JsonPrimitive(to), "text" to JsonPrimitive(text), "more" to JsonPrimitive(true)))

    @Test fun aListCarriesOnAfterEachSendInTheSameTurn() = runTest {
        val d = FakeDrafter(mapOf("neighborb" to "NeighborB", "guest" to "Guest"))
        val brain = ScriptedBrain(draftMore("NeighborB", "hi"), draftCall("Guest", "hi"))
        val (store, agent) = agent(brain, d)
        val id = agent.start("say hi to NeighborB and Guest", TurnOrigin.OWNER); advanceUntilIdle()
        store.load(id)!!.message shouldBe MessageCard("task-1", "NeighborB", "Testchat")

        agent.sent(id, "nope"); advanceUntilIdle() // not the draft on the card: nothing happens
        brain.seen.size shouldBe 1
        agent.sent(id, "task-1"); advanceUntilIdle()
        val s = store.load(id)!!
        s.message shouldBe MessageCard("task-2", "Guest", "Testchat")
        s.steps.map { it.turn } shouldBe listOf(1, 1) // one request, one turn: NeighborB's tick stays on screen next to Guest's card
        turnNumber(store.turns(id)) shouldBe 1
        d.discarded shouldBe listOf("task-1") // asked to retire the old draft; the controller leaves a sent one alone

        agent.sent(id, "task-2"); advanceUntilIdle() // the last one went out too: the model is asked once more what is left (11 Dec), never twice for one send
        brain.seen.size shouldBe 3
        agent.sent(id, "task-2"); advanceUntilIdle()
        brain.seen.size shouldBe 3
    }

    @Test fun aProblemFurtherDownAListNeverSaysNothingWasSent() = runTest {
        val brain = ScriptedBrain(draftMore("NeighborB", "hi"), { throw BrainError("x", code = "400") })
        val (store, agent) = agent(brain, FakeDrafter(mapOf("neighborb" to "NeighborB")))
        val id = agent.start("say hi to NeighborB and Guest", TurnOrigin.OWNER); advanceUntilIdle()
        agent.sent(id, "task-1"); advanceUntilIdle()
        (store.load(id)!!.say as Say.Problem).line shouldBe "Misura can't reach the model (400). The rest is still to do."
    }

    @Test fun tryAgainAfterAFailedSendDownAListSaysItDidNotGoOut() = runTest {
        val brain = ScriptedBrain(draftMore("NeighborB", "hi"), draftCall("Guest", "hi"), draftCall("Guest", "hi"))
        val (store, agent) = agent(brain, FakeDrafter(mapOf("neighborb" to "NeighborB", "guest" to "Guest")))
        val id = agent.start("say hi to NeighborB and Guest", TurnOrigin.OWNER); advanceUntilIdle()
        agent.sent(id, "task-1"); advanceUntilIdle()
        agent.retrySend(id, store.load(id)!!.message!!.all, emptyList(), listOf(0)); advanceUntilIdle() // Guest's send failed; the card's Try again
        val heard = store.turns(id).last { it.role == "user" && it.content["parts"]!!.jsonArray[0].jsonObject.containsKey("text") }
        heard.content["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content shouldContain "did not go out"
        store.load(id)!!.message shouldBe MessageCard("task-3", "Guest", "Testchat")
    }

    @Test fun aConfirmedSendMovesItsListOnWithoutTheScreen() = runTest {
        val brain = ScriptedBrain(draftMore("NeighborB", "hi"), draftCall("Guest", "hi"))
        val (store, agent) = agent(brain, FakeDrafter(mapOf("neighborb" to "NeighborB", "guest" to "Guest")))
        val id = agent.start("say hi to NeighborB and Guest", TurnOrigin.OWNER); advanceUntilIdle()
        agent.taskSent("someone-else"); advanceUntilIdle()
        brain.seen.size shouldBe 1
        agent.taskSent("task-1"); advanceUntilIdle()
        store.load(id)!!.message shouldBe MessageCard("task-2", "Guest", "Testchat")
    }

    @Test fun wordsSaidWhileItWorksStopThatWorkAndGoNext() = runTest {
        val slow = FakeTool(ToolSpec("slow", "slow", obj()), label = { "Looking" }) { kotlinx.coroutines.delay(60_000); obj("ok" to JsonPrimitive(true)) }
        val brain = ScriptedBrain(call("slow"), text("Stopped."))
        val store = InMemorySessionStore()
        val agent = Agent(store, brain, listOf(slow), { testScheduler.currentTime }, this)
        val id = agent.start("look it up", TurnOrigin.OWNER); testScheduler.advanceTimeBy(1_000); testScheduler.runCurrent()
        store.load(id)!!.steps.single().state shouldBe StepState.RUNNING
        agent.followUp(id, "stop"); advanceUntilIdle()
        val s = store.load(id)!!
        s.status shouldBe SessionStatus.IDLE
        s.say shouldBe Say.Answer("Stopped.")
        s.steps.first().let { it.state shouldBe StepState.FAILED; it.result shouldBe "stopped" }
        testScheduler.currentTime shouldBe 1_000 // the slow tool was dropped, not waited for
        // The model saw its own call answered as interrupted, then the new words.
        val last = brain.seen.last()
        last[last.size - 2].content.toString() shouldContain "interrupted by the user"
        last.last().content.toString() shouldContain "stop"
    }

    @Test fun aSendIsReportedOnceEvenWhenTheCarryOnWasStopped() = runTest {
        var stopped = 0
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val brain = ScriptedBrain(draftMore("NeighborB", "hi"), { gate.await(); text("never")() }, text("Stopped."))
        val store = InMemorySessionStore()
        val agent = Agent(store, brain, emptyList(), { testScheduler.currentTime }, this, drafter = FakeDrafter(mapOf("neighborb" to "NeighborB")), onStopped = { stopped++ })
        val id = agent.start("say hi to NeighborB and Guest", TurnOrigin.OWNER); advanceUntilIdle()
        agent.taskSent("task-1"); agent.sent(id, "task-1"); testScheduler.runCurrent() // controller and screen both report it
        agent.followUp(id, "stop"); advanceUntilIdle()
        brain.seen.size shouldBe 3 // draft, the one carry-on (stopped), then "stop": the second report never ran
        store.load(id)!!.say shouldBe Say.Answer("Stopped.")
        stopped shouldBe 1
    }
}

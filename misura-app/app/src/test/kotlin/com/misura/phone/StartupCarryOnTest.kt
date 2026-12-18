package com.misura.phone

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.misura.core.agent.*
import com.misura.core.exec.Controller
import com.misura.core.exec.Hand
import com.misura.core.exec.HandResult
import com.misura.core.task.Payload
import com.misura.core.task.TaskState
import com.misura.phone.hands.ChatDrafter
import com.misura.phone.notify.Chat
import com.misura.phone.store.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator

/**
 * The app's start, in production's order (MisuraApp): a row stored before the card left `say`, a send whose confirm the process died after,
 * then `Controller.recover()` and `Agent.recover()`. The message went out, so Misura is told once and carries on (Codex review of step 2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StartupCarryOnTest {
    @Test fun aSendConfirmedOnlyAtStartupCarriesOnOnceFromALegacyRowThatWasWorking() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(app, MisuraDb::class.java).build()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val cipher = StorageCipher({ key }, {})
        val tasks = RoomTaskStore(db, cipher); val sessions = RoomSessionStore(db, cipher = cipher)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val hand = object : Hand {
            override val id = "fixture"; override val channel = "reply"; override val lock: String? = null
            override suspend fun prepare(p: Payload) = HandResult.Prepared(p)
            override suspend fun commit(attemptId: String, p: Payload): HandResult = HandResult.Ok("posted")
            override suspend fun check(attemptId: String, p: Payload, dispatchedAt: Long): HandResult = HandResult.Ok("seen")
            override suspend fun cancel(attemptId: String): HandResult = HandResult.Unavailable("no")
        }
        val told = java.util.concurrent.CopyOnWriteArrayList<String>()
        val brain = object : Brain {
            override suspend fun next(system: String, turns: List<Turn>, tools: List<ToolSpec>): BrainReply {
                val last = turns.last().content.toString()
                if (SENT_GO in last) { told += SENT_GO; val q = buildJsonObject { put("quiet", true) }
                    return BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { putJsonObject("functionCall") { put("name", "answer"); put("args", q) } } } }, listOf(ToolCall(null, "answer", q))) }
                val a = buildJsonObject { put("to", "Recipient"); put("text", "Test message") }
                return BrainReply.Calls(buildJsonObject { put("role", "model"); putJsonArray("parts") { addJsonObject { putJsonObject("functionCall") { put("name", DRAFT_MESSAGE); put("args", a) } } } }, listOf(ToolCall(null, DRAFT_MESSAGE, a)))
            }
        }
        fun parts(controller: Controller) = ChatDrafter({ listOf(Chat("fixture-chat", "Recipient", "example.chat", 100)) }, { "Test chat" }, tasks,
            controller, System::currentTimeMillis, { listOf("example.chat") }).let { d -> d to Agent(sessions, brain, emptyList(), System::currentTimeMillis, scope, drafter = d) }
        try {
            // Before the crash: a message drafted and sent, its attempt confirmed.
            val before = Controller(tasks, listOf(hand), System::currentTimeMillis, scope)
            val (_, agent) = parts(before)
            val id = agent.start("message Recipient", TurnOrigin.OWNER)
            withTimeout(10_000) { while (sessions.load(id)?.status != SessionStatus.IDLE) delay(10) }
            val taskId = sessions.load(id)!!.message!!.taskId
            before.approve(taskId, tasks.load(taskId)!!.payload!!.digest())!!; before.execute(taskId)
            withTimeout(10_000) { while (tasks.load(taskId)?.state != TaskState.DONE) delay(10) }
            // The process died after the attempt was confirmed, before the task moved and before anyone was told, while a turn was working;
            // the row is as the version before 16 Dec stored it (the card in "say", more = true).
            tasks.save(tasks.load(taskId)!!.copy(state = TaskState.EXECUTING))
            val s = sessions.load(id)!!
            val row = codec.encodeToJsonElement(Session.serializer(), s.copy(status = SessionStatus.THINKING, message = null)).jsonObject +
                ("say" to buildJsonObject { put("type", "approve"); put("taskId", taskId); put("name", "Recipient"); put("app", "Test chat"); put("more", true) })
            db.dao().upsertSession(SessionRow(id, s.createdAt, JsonObject(row).toString()))
            // The start, as MisuraApp does it.
            val controller = Controller(tasks, listOf(hand), System::currentTimeMillis, scope)
            val (_, fresh) = parts(controller)
            controller.recover()
            assertEquals(TaskState.DONE, tasks.load(taskId)!!.state)
            fresh.recover { t -> tasks.load(t)?.state.let { it == TaskState.DONE || it == TaskState.WAITING } }
            withTimeout(10_000) { while (sessions.load(id)?.message?.told != true || sessions.load(id)?.status == SessionStatus.THINKING) delay(10) }
            assertEquals(listOf(SENT_GO), told.toList()) // told once
            assertTrue(sessions.load(id)!!.message!!.told)
            fresh.recover { true }; delay(500)
            assertEquals(listOf(SENT_GO), told.toList()) // a second start never says it again
        } finally { scope.cancel(); db.close() }
    }
}

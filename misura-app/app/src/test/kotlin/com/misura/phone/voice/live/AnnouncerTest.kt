package com.misura.phone.voice.live

import com.misura.core.inbox.Expectation
import com.misura.core.inbox.InboxStore
import com.misura.core.inbox.Msg
import com.misura.core.inbox.Route
import com.misura.core.inbox.Router
import com.misura.core.inbox.Teaser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Announcing new messages on headphones (31 Dec): what is announced, when, and the click window that opens the conversation with it. */
class AnnouncerTest {
    private class Rig {
        var on = true; var busy = false; var loud = true; var now = 1_000_000L; var heardToEnd = true
        var teaser: Teaser = Teaser.Say("Sender A asks about dinner")
        val said = mutableListOf<String>()
        val a = Announcer({ on }, { busy }, { loud }, { "Chat" }, { _, _ -> teaser }, CoroutineScope(Dispatchers.Unconfined),
            { line, done -> said += line; done(heardToEnd) }, { now })
    }
    private fun msg(conv: String = "c1", sender: String = "Sender A", text: String = "TEXT-1") = Msg("$conv|$text", "app.chat", conv, sender, false, false, text, 0)

    @Test fun aClickInTheWindowReadsThatMessageOnce() {
        val r = Rig()
        r.a.heard("k", msg())
        assertEquals(listOf("Sender A asks about dinner. Press to hear it."), r.said) // the model's line, never the words
        r.now += Announcer.WINDOW_MS
        assertTrue(r.a.readPending())
        assertEquals("Sender A wrote: TEXT-1", r.said.last()) // by speech alone, never put to a model that acts
        assertFalse(r.a.readPending()) // taken once: a later click is a plain conversation
    }

    @Test fun aClickAfterTheWindowIsAPlainConversation() {
        val r = Rig()
        r.a.heard("k", msg()); r.now += Announcer.WINDOW_MS + 1
        assertFalse(r.a.readPending()); assertEquals(1, r.said.size)
    }

    @Test fun aLineNotHeardToItsEndArmsNothing() {
        val r = Rig().apply { heardToEnd = false }
        r.a.heard("k", msg())
        assertFalse(r.a.readPending())
    }

    @Test fun aMessageTheModelJudgesNotWorthItIsNotAnnounced() {
        val r = Rig().apply { teaser = Teaser.Skip }
        r.a.heard("k", msg())
        assertTrue(r.said.isEmpty()); assertFalse(r.a.readPending())
    }

    @Test fun aLongMessageIsCutWithAPointerToThePhone() {
        val r = Rig()
        r.a.heard("k", msg(text = "word ".repeat(200))); r.a.readPending()
        assertTrue(r.said.last().endsWith("The rest is on your phone.")); assertTrue(r.said.last().length < 460)
    }

    @Test fun offBusySilentAndTooSoonAnnounceNothing() {
        Rig().apply { on = false }.also { it.a.heard("k", msg()); assertTrue(it.said.isEmpty()) }
        Rig().apply { busy = true }.also { it.a.heard("k", msg()); assertTrue(it.said.isEmpty()) }
        Rig().apply { loud = false }.also { it.a.heard("k", msg()); assertTrue(it.said.isEmpty()) }
        val r = Rig()
        r.a.heard("k", msg("c1")); r.now += Announcer.QUIET_MS - 1
        r.a.heard("k", msg("c2", text = "TEXT-2")); assertEquals(1, r.said.size) // too soon after any announcement
        r.now += 1; r.a.heard("k", msg("c2", text = "TEXT-3")); assertEquals(2, r.said.size)
        r.now += Announcer.QUIET_MS; r.a.heard("k", msg("c2", text = "TEXT-4")); assertEquals(3, r.said.size) // a follow-up in the same chat (31 Dec)
    }

    /** Through the real router, as the graph wires it: only a first sight of someone else's one-to-one message is announced. */
    @Test fun onlyNewOneToOneMessagesFromOthersAreHeard() = runTest {
        val router = Router(MemStore(), isPerson = { true }, asksSomething = { false })
        val m = msg()
        assertTrue(Announce.worthHearing(router.route(m, 10), m))
        assertFalse(Announce.worthHearing(router.route(m, 10), m)) // the same message again (an update in place)
        val mine = msg(conv = "c2").copy(id = "own", senderIsSelf = true)
        assertFalse(Announce.worthHearing(router.route(mine, 10), mine))
        val group = msg(conv = "c3").copy(id = "grp", isGroup = true)
        assertFalse(Announce.worthHearing(router.route(group, 10), group))
        val code = msg(conv = "c4", text = "Your code is 123456").copy(id = "otp")
        assertEquals(Route.PassThrough, router.route(code, 10).also { assertFalse(Announce.worthHearing(it, code)) })
    }

    private class MemStore : InboxStore {
        private val seen = HashSet<String>()
        override suspend fun addExpectation(e: Expectation) = true
        override suspend fun openExpectations(now: Long) = emptyList<Expectation>()
        override suspend fun closeExpectation(requestId: String) {}
        override suspend fun markSeen(msgId: String) = seen.add(msgId)
        override suspend fun appendAnswer(requestId: String, m: Msg) {}
        override suspend fun answer(requestId: String) = emptyList<Msg>()
    }
}

package com.misura.phone.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class HoldToTalkTest {
    private class FakeVoice(var canListen: Boolean = true) : Voice {
        var final: ((String?) -> Unit)? = null; var partial: ((String) -> Unit)? = null; var starts = 0; var stops = 0
        override fun start(onPartial: (String) -> Unit, onFinal: (String?) -> Unit): Boolean { if (!canListen) return false; starts++; partial = onPartial; final = onFinal; return true }
        override fun stop() { stops++ }
    }
    private val v = FakeVoice(); private val asked = mutableListOf<String>(); private var field = ""; private var listening = false
    private val bound = mutableListOf<Any?>()
    private val talk = HoldToTalk(v, { field = it }, { listening = it }) { t, b -> asked += t; bound += b }

    @Test fun asksOnReleaseNotWhenTheRecogniserStopsAtAPause() {
        talk.down(); v.partial!!("set an"); assertEquals("set an", field)
        v.final!!("set an alarm")                       // recogniser gave up at a pause, finger still down
        assertEquals(emptyList<String>(), asked); assertEquals(2, v.starts); assertEquals(true, listening)
        v.partial!!("for seven"); assertEquals("set an alarm for seven", field)
        talk.up(); assertEquals(1, v.stops)
        v.final!!("for seven")
        assertEquals(listOf("set an alarm for seven"), asked); assertEquals("", field); assertEquals(false, listening)
    }

    @Test fun silenceAsksNothingAndDoesNotRestartForever() {
        talk.down(); v.final!!(null)
        assertEquals(1, v.starts); assertEquals(false, listening)
        talk.up(); assertEquals(emptyList<String>(), asked)
    }

    @Test fun wordsHeardBeforeAnErrorStillGoOutOnRelease() {
        talk.down(); v.final!!("timer two minutes"); v.final!!(null); talk.up()
        assertEquals(listOf("timer two minutes"), asked)
    }

    @Test fun noPermissionYetDoesNothing() {
        v.canListen = false; talk.down(); talk.up()
        assertEquals(emptyList<String>(), asked); assertEquals(false, listening)
    }

    @Test fun leavingMidHoldDropsWhatWasHeard() {
        talk.down(); v.final!!("go"); talk.cancel(); assertEquals(1, v.stops) // heard "go", still listening, screen goes away
        v.final!!("now")
        assertEquals(emptyList<String>(), asked); assertEquals("", field); assertEquals(false, listening)
        talk.down(); talk.up(); v.final!!("timer"); assertEquals(listOf("timer"), asked) // the next hold works as usual
    }

    @Test fun cancelWithoutAHoldLeavesTypedWordsAlone() {
        field = "typed, not sent"; talk.cancel()
        assertEquals("typed, not sent", field); assertEquals(emptyList<String>(), asked)
    }
    @Test fun lockingThePhoneAfterLettingGoStillAsks() {
        talk.down(); talk.up(); talk.cancel() // released, the transcriber still working, then the screen goes off
        v.final!!("directions to Stachus")
        assertEquals(listOf("directions to Stachus"), asked)
    }

    @Test fun pressingAgainBeforeTheLastAnswerArrivesStartsNoExtraRecorder() {
        talk.down(); talk.up(); val first = v.final!!      // first press still being transcribed
        talk.down(); assertEquals(2, v.starts)            // second press listening
        first("directions to Stachus")                    // the first answer arrives late
        assertEquals(2, v.starts)                          // no third recorder left running
        assertEquals(listOf("directions to Stachus"), asked)
        talk.up(); v.final!!("and Sendlinger Tor")
        assertEquals(listOf("directions to Stachus", "and Sendlinger Tor"), asked); assertEquals(false, listening)
    }
    @Test fun aCancelledPressAnsweringAfterANewOneBeganAsksNothing() {
        talk.down(); val first = v.final!!; talk.cancel()   // slid off: this press is dropped, its answer still on the way
        talk.down()                                          // quick retry
        first("go")
        assertEquals(emptyList<String>(), asked)
        talk.up(); v.final!!("timer"); assertEquals(listOf("timer"), asked)
    }
    /** Codex P2 on 0ae34ac: a late "go" from an earlier press is never dropped; it arrives with that press's own binding, never the new one's. */
    @Test fun aLateGoFromAnEarlierPressArrivesWithItsOwnPress() {
        talk.down("card A"); talk.up(); val first = v.final!!   // "go" said on one card, still being transcribed
        talk.down("card B")                                      // a new hold, maybe on another card
        first("go")
        assertEquals(listOf("go"), asked); assertEquals(listOf<Any?>("card A"), bound)
    }

    @Test fun twoCancelledPressesBothAskNothing() {
        talk.down(); val first = v.final!!; talk.cancel()
        talk.down(); val second = v.final!!; talk.cancel()
        talk.down(); first("call the bank"); second("call mum")
        assertEquals(emptyList<String>(), asked)
    }
}

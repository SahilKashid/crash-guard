package dev.sahilkashid.crashguard.alert

import dev.sahilkashid.crashguard.data.EmergencyContact
import dev.sahilkashid.crashguard.data.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallChainTest {
    private val mum = CallTarget("Mum", "+91 90000 00001")
    private val dad = CallTarget("Dad", "+91 90000 00002")
    private val sos = CallTarget("Emergency 112", "112", emergency = true)
    private val cfg = ChainConfig(rounds = 3, startTimeoutS = 15, ringTimeoutS = 30, shortDropS = 10, stayConnectedS = 20, gapS = 3)

    private fun Long.s() = this * 1000

    /** Runs one attempt that goes off-hook at [start] and ends after [offhookS], with [log] talk time. */
    private fun CallChain.call(start: Long, offhookS: Long, log: Int?): ChainAction? {
        onOffhook(start)
        return onIdle(start + offhookS.s(), log)
    }

    @Test
    fun planIsContactsInOrderPerRoundThenTheFinalNumber() {
        val c = CallChain(listOf(mum, dad), sos, cfg)
        assertEquals(
            listOf("Mum" to 1, "Dad" to 1, "Mum" to 2, "Dad" to 2, "Mum" to 3, "Dad" to 3, "Emergency 112" to 0),
            c.plan().map { it.first.name to it.second },
        )
    }

    @Test
    fun startsWithTheFirstContactImmediately() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        assertEquals(ChainAction.Dial(mum, 1, 0), c.start(0))
        assertEquals(mum, c.current!!.target)
    }

    @Test
    fun answeredCallThatStaysUpEndsTheChain() {
        val c = CallChain(listOf(mum, dad), sos, cfg)
        c.start(0)
        val a = c.call(1_000, 60, log = 35)
        assertEquals(ChainAction.Finish(ChainEnd.CONNECTED), a)
        assertEquals(CallOutcome.CONNECTED, c.attempts.single().outcome)
        assertEquals(35, c.attempts.single().connectedS)
    }

    @Test
    fun unansweredMovesToTheNextContactAfterAGap() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        val a = c.call(1_000, 40, log = 0)
        assertEquals(ChainAction.Dial(dad, 1, 3), a)
        assertEquals(CallOutcome.NO_ANSWER, c.attempts[0].outcome)
    }

    @Test
    fun quickDropMovesOn() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        assertEquals(ChainAction.Dial(dad, 1, 3), c.call(1_000, 12, log = 4))
        assertEquals(CallOutcome.DROPPED, c.attempts[0].outcome)
    }

    @Test
    fun briefConnectionIsNotEnough() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        assertEquals(ChainAction.Dial(dad, 1, 3), c.call(1_000, 30, log = 14))
        assertEquals(CallOutcome.BRIEF, c.attempts[0].outcome)
    }

    @Test
    fun loopsRoundsThenCallsTheFinalNumberThenStops() {
        val c = CallChain(listOf(mum, dad), sos, cfg)
        var next: ChainAction? = c.start(0)
        var t = 0L
        val dialed = mutableListOf<Pair<String, Int>>()
        while (next is ChainAction.Dial) {
            dialed += next.target.name to next.round
            t += 60_000
            next = if (next.target.emergency) c.onHandedToDialer() else c.call(t, 35, log = 0)
        }
        assertEquals(7, dialed.size)
        assertEquals("Emergency 112" to 0, dialed.last())
        assertEquals(ChainAction.Finish(ChainEnd.HANDED_TO_DIALER), next)
        assertEquals(CallOutcome.DIALER, c.attempts.last().outcome)
    }

    @Test
    fun exhaustsWithoutAFinalNumber() {
        val c = CallChain(listOf(mum), null, cfg.copy(rounds = 2))
        c.start(0)
        assertEquals(ChainAction.Dial(mum, 2, 3), c.call(1_000, 40, 0))
        assertEquals(ChainAction.Finish(ChainEnd.EXHAUSTED), c.call(60_000, 40, 0))
        assertTrue(c.finished)
    }

    @Test
    fun withoutTheCallLogALongCallIsTakenAsAnswered() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        assertEquals(ChainAction.Finish(ChainEnd.CONNECTED), c.call(1_000, 55, log = null))
    }

    @Test
    fun withoutTheCallLogAMiddlingCallIsNotTrustedAndMovesOn() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        assertEquals(ChainAction.Dial(dad, 1, 3), c.call(1_000, 35, log = null))
        assertEquals(CallOutcome.UNCONFIRMED, c.attempts[0].outcome)
    }

    @Test
    fun stillOffHookPastRingPlusStayEndsTheChainLive() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        c.onOffhook(1_000)
        assertNull(c.onTick(1_000 + 49_000))
        assertEquals(ChainAction.Finish(ChainEnd.CONNECTED), c.onTick(1_000 + 50_000))
        assertNull("a later hang-up changes nothing", c.onIdle(200_000, 120))
    }

    @Test
    fun callThatNeverStartsTimesOut() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        assertNull(c.onTick(14_000))
        assertEquals(ChainAction.Dial(dad, 1, 3), c.onTick(15_000))
        assertEquals(CallOutcome.NOT_STARTED, c.attempts[0].outcome)
    }

    @Test
    fun startTimeoutCountsFromAfterTheGap() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        c.call(1_000, 40, 0) // dad dialled at 41 s + 3 s gap
        assertNull(c.onTick(41_000 + 3_000 + 14_000))
        assertTrue(c.onTick(41_000 + 3_000 + 15_000) is ChainAction.Dial)
    }

    @Test
    fun dialFailureMovesOn() {
        val c = CallChain(listOf(mum, dad), null, cfg)
        c.start(0)
        assertEquals(ChainAction.Dial(dad, 1, 3), c.onDialFailed(500))
    }

    @Test
    fun stopEndsTheChainAndMarksTheCurrentCall() {
        val c = CallChain(listOf(mum, dad), sos, cfg)
        c.start(0)
        c.onOffhook(1_000)
        assertEquals(ChainAction.Finish(ChainEnd.STOPPED), c.stop())
        assertEquals(CallOutcome.STOPPED, c.attempts.single().outcome)
        assertNull(c.stop())
        assertNull(c.onTick(500_000))
    }

    @Test
    fun staleEventsAreIgnored() {
        val c = CallChain(listOf(mum), null, cfg)
        c.start(0)
        assertNull("idle before off-hook", c.onIdle(500, 0))
        assertTrue(c.attempts.single().outcome == null)
    }

    @Test
    fun nothingToCall() {
        assertEquals(ChainAction.Finish(ChainEnd.NOTHING_TO_CALL), CallChain(emptyList(), null, cfg).start(0))
        val onlyFinal = CallChain(emptyList(), sos, cfg)
        assertEquals(ChainAction.Dial(sos, 0, 0), onlyFinal.start(0))
    }

    @Test
    fun liveThresholdIsRingPlusStay() {
        assertEquals(50, cfg.liveConnectedS)
        assertEquals(1, ChainConfig.clampRounds(0))
        assertEquals(5, ChainConfig.clampRounds(9))
    }

    @Test
    fun chainIsBuiltFromSettingsInOrder() {
        val s = Settings(
            contacts = listOf(EmergencyContact("Dad", "+91 90000 00002"), EmergencyContact("Mum", "+91 90000 00001")),
            callNumber = "112", callRounds = 2, finalCall = true,
        )
        val plan = Dispatcher.buildChain(s).plan()
        assertEquals(listOf("Dad", "Mum", "Dad", "Mum", "Emergency 112"), plan.map { it.first.name })
        assertTrue(plan.last().first.emergency)
        assertEquals(4, Dispatcher.buildChain(s.copy(finalCall = false)).plan().size)
    }
}

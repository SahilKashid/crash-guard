package dev.sahilkashid.crashguard.alert

/** Every call-chain timing in one place. Seconds. */
data class ChainConfig(
    val rounds: Int = 3,
    /** No sign of the call starting (never off-hook) within this long: skip it. */
    val startTimeoutS: Int = 15,
    /** Roughly how long an unanswered call rings out. */
    val ringTimeoutS: Int = 30,
    /** Connected for less than this: treat as dropped / rejected. */
    val shortDropS: Int = 10,
    /** Connected at least this long: someone has been told. Stop the chain. */
    val stayConnectedS: Int = 20,
    /** Pause between calls. */
    val gapS: Int = 3,
) {
    /** Off-hook this long with no hang-up means it must have been answered. */
    val liveConnectedS: Int get() = ringTimeoutS + stayConnectedS

    companion object {
        const val ROUNDS_MIN = 1
        const val ROUNDS_MAX = 5
        fun clampRounds(r: Int) = r.coerceIn(ROUNDS_MIN, ROUNDS_MAX)
    }
}

data class CallTarget(val name: String, val number: String, val emergency: Boolean = false)

enum class CallOutcome(val label: String) {
    CONNECTED("connected"),
    BRIEF("connected briefly"),
    DROPPED("dropped / rejected"),
    NO_ANSWER("no answer"),
    UNCONFIRMED("not confirmed"),
    NOT_STARTED("didn't start"),
    DIALER("dialer opened"),
    STOPPED("stopped"),
}

data class Attempt(
    val target: CallTarget,
    val round: Int,
    val outcome: CallOutcome? = null,
    val connectedS: Int? = null,
)

enum class ChainEnd { CONNECTED, EXHAUSTED, STOPPED, HANDED_TO_DIALER, NOTHING_TO_CALL }

sealed interface ChainAction {
    data class Dial(val target: CallTarget, val round: Int, val afterS: Int) : ChainAction
    data class Finish(val end: ChainEnd) : ChainAction
}

/**
 * Pure state machine for the escalating call chain: each contact in priority order,
 * up to [ChainConfig.rounds] rounds, then an optional final number (e.g. 112).
 *
 * Normal apps cannot see when an outgoing call is answered (off-hook starts at
 * dialling), so an attempt is judged when it ends: by the call log's connected
 * duration when available, else by how long it was off-hook. A call that stays
 * off-hook past ring timeout + stay time is taken as answered and ends the chain.
 */
class CallChain(
    contacts: List<CallTarget>,
    private val finalTarget: CallTarget?,
    val config: ChainConfig = ChainConfig(),
) {
    private val contacts = contacts.filter { it.number.isNotBlank() }

    private enum class Phase { READY, DIALING, IN_CALL, DONE }

    private var phase = Phase.READY
    private var dialedAt = 0L
    private var offhookAt = 0L
    private var position = 0 // index into plan()
    private val plan: List<Pair<CallTarget, Int>> = buildList {
        for (r in 1..config.rounds) contacts.forEach { add(it to r) }
        finalTarget?.takeIf { it.number.isNotBlank() }?.let { add(it to 0) } // round 0 = final step
    }

    private val _attempts = mutableListOf<Attempt>()
    val attempts: List<Attempt> get() = _attempts.toList()
    var end: ChainEnd? = null
        private set

    /** The whole planned sequence, for the dry run and the progress list. */
    fun plan(): List<Pair<CallTarget, Int>> = plan

    val current: Attempt? get() = if (phase == Phase.DIALING || phase == Phase.IN_CALL) _attempts.lastOrNull() else null

    fun start(nowMs: Long): ChainAction {
        check(phase == Phase.READY)
        if (plan.isEmpty()) return finish(ChainEnd.NOTHING_TO_CALL)
        return dial(nowMs, afterS = 0)
    }

    /** The dial request itself failed (no permission, no SIM, exception). */
    fun onDialFailed(nowMs: Long): ChainAction = close(CallOutcome.NOT_STARTED, null, nowMs)

    /** The system took the call but only as a pre-filled dialer (emergency numbers). */
    fun onHandedToDialer(): ChainAction {
        record(CallOutcome.DIALER, null)
        return finish(ChainEnd.HANDED_TO_DIALER)
    }

    fun onOffhook(nowMs: Long): ChainAction? {
        if (phase != Phase.DIALING) return null
        phase = Phase.IN_CALL
        offhookAt = nowMs
        return null
    }

    /**
     * The call ended. [connectedS] is the call log's talk time for this attempt if
     * readable, else null.
     */
    fun onIdle(nowMs: Long, connectedS: Int?): ChainAction? {
        if (phase != Phase.IN_CALL) return null
        val offhookS = ((nowMs - offhookAt) / 1000).toInt()
        val outcome = if (connectedS != null) {
            when {
                connectedS >= config.stayConnectedS -> CallOutcome.CONNECTED
                connectedS <= 0 -> CallOutcome.NO_ANSWER
                connectedS < config.shortDropS -> CallOutcome.DROPPED
                else -> CallOutcome.BRIEF
            }
        } else {
            when {
                offhookS >= config.liveConnectedS -> CallOutcome.CONNECTED
                offhookS < config.shortDropS -> CallOutcome.DROPPED
                else -> CallOutcome.UNCONFIRMED
            }
        }
        return close(outcome, connectedS ?: offhookS.takeIf { outcome == CallOutcome.CONNECTED }, nowMs)
    }

    /** Call about once a second. */
    fun onTick(nowMs: Long): ChainAction? = when (phase) {
        Phase.DIALING -> if (nowMs - dialedAt >= config.startTimeoutS * 1000L) close(CallOutcome.NOT_STARTED, null, nowMs) else null
        Phase.IN_CALL -> if (nowMs - offhookAt >= config.liveConnectedS * 1000L) {
            // Still up long after any ring-out: someone answered. Leave the call running.
            record(CallOutcome.CONNECTED, ((nowMs - offhookAt) / 1000).toInt())
            finish(ChainEnd.CONNECTED)
        } else {
            null
        }
        else -> null
    }

    /** Stop / I'm OK. */
    fun stop(): ChainAction? {
        if (phase == Phase.DONE) return null
        if (phase == Phase.DIALING || phase == Phase.IN_CALL) record(CallOutcome.STOPPED, null)
        return finish(ChainEnd.STOPPED)
    }

    val finished: Boolean get() = phase == Phase.DONE

    private fun close(outcome: CallOutcome, connectedS: Int?, nowMs: Long): ChainAction {
        record(outcome, connectedS)
        if (outcome == CallOutcome.CONNECTED) return finish(ChainEnd.CONNECTED)
        position++
        if (position >= plan.size) return finish(ChainEnd.EXHAUSTED)
        return dial(nowMs, afterS = config.gapS)
    }

    private fun dial(nowMs: Long, afterS: Int): ChainAction {
        val (target, round) = plan[position]
        _attempts += Attempt(target, round)
        phase = Phase.DIALING
        dialedAt = nowMs + afterS * 1000L
        return ChainAction.Dial(target, round, afterS)
    }

    private fun record(outcome: CallOutcome, connectedS: Int?) {
        val last = _attempts.lastOrNull() ?: return
        if (last.outcome == null) _attempts[_attempts.size - 1] = last.copy(outcome = outcome, connectedS = connectedS)
    }

    private fun finish(e: ChainEnd): ChainAction {
        phase = Phase.DONE
        end = e
        return ChainAction.Finish(e)
    }
}

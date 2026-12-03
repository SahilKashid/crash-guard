package dev.sahilkashid.crashguard.alert

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

data class ChainProgress(
    val plan: List<Pair<CallTarget, Int>>,
    val attempts: List<Attempt>,
    val calling: Attempt?,
    val rounds: Int,
    val end: ChainEnd?,
)

/** Drives [CallChain] with real calls and the phone's call state. */
object CallChainRunner {
    private sealed interface Event {
        data object Offhook : Event
        data class Idle(val atMs: Long) : Event
        data object Tick : Event
        data object Stop : Event
    }

    private val _progress = MutableStateFlow<ChainProgress?>(null)
    val progress: StateFlow<ChainProgress?> = _progress
    private var events: Channel<Event>? = null

    fun stop() { events?.trySend(Event.Stop) }

    fun clear() { if (_progress.value?.end != null) _progress.value = null }

    val running: Boolean get() = _progress.value?.let { it.end == null } == true

    suspend fun run(app: Context, chain: CallChain) = coroutineScope {
        val ch = Channel<Event>(Channel.UNLIMITED)
        events = ch
        fun publish() {
            _progress.value = ChainProgress(chain.plan(), chain.attempts, chain.current, chain.config.rounds, chain.end)
            ChainNotice.update(app, _progress.value!!)
        }
        val unregister = listenCallState(app) { state ->
            when (state) {
                TelephonyManager.CALL_STATE_OFFHOOK -> ch.trySend(Event.Offhook)
                TelephonyManager.CALL_STATE_IDLE -> ch.trySend(Event.Idle(System.currentTimeMillis()))
            }
        }
        val ticker = launch { while (isActive) { delay(1_000); ch.trySend(Event.Tick) } }
        var attemptStartMs = 0L
        try {
            var next: ChainAction? = chain.start(System.currentTimeMillis())
            publish()
            while (true) {
                while (next is ChainAction.Dial) {
                    val dial: ChainAction.Dial = next
                    if (dial.afterS > 0) delay(dial.afterS * 1000L)
                    // A Stop that arrived during the gap wins.
                    // Drain stale call-state events from the previous call; a Stop wins.
                    while (true) {
                        val ev = ch.tryReceive().getOrNull() ?: break
                        if (ev is Event.Stop) chain.stop()
                    }
                    if (chain.finished) break
                    attemptStartMs = System.currentTimeMillis()
                    publish()
                    next = when (withContext(Dispatchers.Main) { Dispatcher.dial(app, dial.target) }) {
                        DialResult.STARTED -> null
                        DialResult.DIALER -> chain.onHandedToDialer()
                        DialResult.FAILED -> chain.onDialFailed(System.currentTimeMillis())
                    }
                    publish()
                }
                if (chain.finished) break
                next = when (val ev = ch.receive()) {
                    Event.Offhook -> chain.onOffhook(System.currentTimeMillis()).also { Dispatcher.nudgeSpeaker(app) }
                    is Event.Idle -> {
                        val target = chain.current?.target
                        // The call log entry lands a moment after the hang-up.
                        val connected = if (target != null) {
                            delay(1_500)
                            withContext(Dispatchers.IO) { Dispatcher.connectedSeconds(app, target.number, attemptStartMs) }
                        } else {
                            null
                        }
                        chain.onIdle(ev.atMs, connected)
                    }
                    Event.Tick -> chain.onTick(System.currentTimeMillis())
                    Event.Stop -> chain.stop()
                }
                publish()
            }
        } finally {
            if (!chain.finished) chain.stop()
            ticker.cancel()
            unregister()
            events = null
            publish()
        }
    }

    private fun listenCallState(app: Context, onState: (Int) -> Unit): () -> Unit {
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return {} // without call state, attempts time out and the chain moves on
        }
        val tm = app.getSystemService(TelephonyManager::class.java) ?: return {}
        return try {
            if (Build.VERSION.SDK_INT >= 31) {
                val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                    override fun onCallStateChanged(state: Int) = onState(state)
                }
                val exec = Executors.newSingleThreadExecutor()
                tm.registerTelephonyCallback(exec, cb)
                ({ tm.unregisterTelephonyCallback(cb); exec.shutdown() })
            } else {
                @Suppress("DEPRECATION")
                val l = object : PhoneStateListener() {
                    @Deprecated("Deprecated in Java")
                    override fun onCallStateChanged(state: Int, phoneNumber: String?) = onState(state)
                }
                @Suppress("DEPRECATION")
                tm.listen(l, PhoneStateListener.LISTEN_CALL_STATE)
                @Suppress("DEPRECATION")
                ({ tm.listen(l, PhoneStateListener.LISTEN_NONE) })
            }
        } catch (_: SecurityException) {
            {}
        }
    }
}

/** The chain's progress in the result notification, with a Stop action. */
object ChainNotice {
    fun text(p: ChainProgress): Pair<String, String> {
        val c = p.calling
        val title = when (p.end) {
            null -> if (c != null) "Calling ${c.target.name.ifBlank { c.target.number }}" else "Call chain running"
            ChainEnd.CONNECTED -> "Call connected"
            ChainEnd.STOPPED -> "Calls stopped"
            ChainEnd.HANDED_TO_DIALER -> "Dialer opened for emergency call"
            ChainEnd.EXHAUSTED -> "Nobody answered"
            ChainEnd.NOTHING_TO_CALL -> "No one to call"
        }
        val round = c?.round?.let { if (it == 0) "final step" else "round $it of ${p.rounds}" }
        val done = p.attempts.count { it.outcome != null }
        val body = listOfNotNull(round, "$done of ${p.plan.size} calls tried").joinToString(" · ")
        return title to body
    }

    fun update(context: Context, p: ChainProgress) {
        val (title, body) = text(p)
        Notifications.post(context, Notifications.ID_RESULT, Notifications.chain(context, title, body, running = p.end == null))
    }
}

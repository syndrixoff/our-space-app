package app.pocketcalc.call

import android.content.Context
import app.pocketcalc.background.Alerts
import app.pocketcalc.data.Session
import app.pocketcalc.transport.TorTransport
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

sealed interface CallState {
    data object Idle : CallState
    data object Calling : CallState
    data object Ringing : CallState
    data object Connecting : CallState
    /** [direct]: the voice goes straight between the phones (fast), not over Tor. */
    data class Active(val since: Long, val muted: Boolean = false, val speaker: Boolean = false, val rttMs: Int = 0, val direct: Boolean = false) : CallState
    data class Ended(val reason: String) : CallState
}

/** Signals about a call, carried end-to-end encrypted like messages. */
sealed interface CallSignal {
    data class Offer(val id: String, val key: ByteArray, val at: Long) : CallSignal
    data class End(val id: String, val reason: String) : CallSignal
}

/**
 * The one call this phone can be in. The caller sends an offer (with a fresh key) inside Signal;
 * if the partner accepts, their phone opens a Tor stream to the caller's onion service and the
 * call runs over it. Either side can end it; an unanswered call stops ringing after a minute.
 */
object Calls {
    private const val RING_MS = 60_000L
    private const val ENDED_SHOWN_MS = 2_000L

    private val _state = MutableStateFlow<CallState>(CallState.Idle)
    val state: StateFlow<CallState> = _state

    private val worker = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private var timeout: ScheduledFuture<*>? = null
    private var id: String? = null
    private var key: ByteArray? = null
    @Volatile private var session: CallSession? = null
    private lateinit var app: Context

    private val busy: Boolean get() = _state.value !is CallState.Idle && _state.value !is CallState.Ended

    @Synchronized
    fun start(context: Context) {
        if (busy) return
        app = context.applicationContext
        val callId = UUID.randomUUID().toString()
        val callKey = ByteArray(32).also { SecureRandom().nextBytes(it) }
        id = callId
        key = callKey
        _state.value = CallState.Calling
        CallService.start(app)
        worker.execute {
            val sent = runCatching { Session.running()!!.sendCallOffer(callId, callKey) }.isSuccess
            if (!sent) finish(callId, "Couldn't reach your partner")
        }
        ringFor(callId, "No answer")
    }

    /** From the partner, via the encrypted message path. */
    @Synchronized
    fun onSignal(context: Context, signal: CallSignal) {
        app = context.applicationContext
        when (signal) {
            is CallSignal.Offer -> if (busy) {
                worker.execute { runCatching { Session.running()?.sendCallEnd(signal.id, "busy") } }
            } else {
                id = signal.id
                key = signal.key
                _state.value = CallState.Ringing
                Alerts.incomingCall(app)
                ringFor(signal.id, "Missed call")
            }
            is CallSignal.End -> finish(signal.id, when (signal.reason) {
                "busy" -> "Your partner is on another call"
                "declined" -> "Your partner can't talk right now"
                "timeout" -> "No answer"
                else -> "Call ended"
            })
        }
    }

    @Synchronized
    fun accept() {
        val callId = id ?: return
        val callKey = key ?: return
        if (_state.value != CallState.Ringing) return
        timeout?.cancel(false)
        Alerts.cancelCall(app)
        _state.value = CallState.Connecting
        CallService.start(app)
        worker.execute {
            val stream = runCatching { Session.running()!!.openCallStream(callId) }.getOrNull()
            if (stream == null) {
                finish(callId, "Couldn't connect")
                worker.execute { runCatching { Session.running()?.sendCallEnd(callId, "failed") } }
            } else {
                run(callId, callKey, stream, caller = false)
            }
        }
    }

    fun decline() = end("declined", "Declined")

    fun hangUp() = end("hangup", "Call ended")

    private fun end(reason: String, shown: String) {
        val callId = synchronized(this) { id } ?: return
        worker.execute { runCatching { Session.running()?.sendCallEnd(callId, reason) } }
        finish(callId, shown)
    }

    /** The partner accepted: their phone opened a stream to ours. Runs the call on this (network) thread. */
    fun onStream(callId: String, stream: TorTransport.Stream): Boolean {
        val callKey = synchronized(this) {
            if (callId != id || _state.value != CallState.Calling) return false
            timeout?.cancel(false)
            _state.value = CallState.Connecting
            key ?: return false
        }
        run(callId, callKey, stream, caller = true)
        return true
    }

    fun setMuted(muted: Boolean) {
        session?.muted = muted
        (_state.value as? CallState.Active)?.let { _state.value = it.copy(muted = muted) }
    }

    fun setSpeaker(on: Boolean) {
        CallService.speaker(app, on)
        (_state.value as? CallState.Active)?.let { _state.value = it.copy(speaker = on) }
    }

    private fun run(callId: String, callKey: ByteArray, stream: TorTransport.Stream, caller: Boolean) {
        val direct = runCatching { Session.running()?.directCalls() }.getOrNull() ?: true
        val call = CallSession(
            stream, callKey, caller, direct,
            onPath = { on -> (_state.value as? CallState.Active)?.let { _state.value = it.copy(direct = on) } },
        ) { rtt ->
            (_state.value as? CallState.Active)?.let { _state.value = it.copy(rttMs = rtt) }
        }
        synchronized(this) {
            if (id != callId) {
                stream.close()
                return
            }
            session = call
            _state.value = CallState.Active(since = System.currentTimeMillis())
        }
        CallService.inCall(app)
        call.run()
        finish(callId, "Call ended")
    }

    private fun ringFor(callId: String, reason: String) {
        timeout?.cancel(false)
        timeout = timer.schedule({
            worker.execute { runCatching { Session.running()?.sendCallEnd(callId, "timeout") } }
            finish(callId, reason)
        }, RING_MS, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun finish(callId: String, reason: String) {
        if (callId != id) return
        id = null
        key?.fill(0)
        key = null
        timeout?.cancel(false)
        session?.close()
        session = null
        if (::app.isInitialized) {
            Alerts.cancelCall(app)
            CallService.stop(app)
        }
        _state.value = CallState.Ended(reason)
        timer.schedule({
            if (_state.value is CallState.Ended) _state.value = CallState.Idle
        }, ENDED_SHOWN_MS, TimeUnit.MILLISECONDS)
    }
}

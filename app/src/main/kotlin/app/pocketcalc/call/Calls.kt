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
    /** Ringing the partner; [reached] once their phone has the call (it's ringing there), until then still trying. */
    data class Calling(val reached: Boolean = false) : CallState
    data object Ringing : CallState
    data object Connecting : CallState
    /** [direct]: the voice goes straight between the phones (fast), not over Tor. */
    data class Active(
        val since: Long,
        val muted: Boolean = false,
        val speaker: Boolean = false,
        val rttMs: Int = 0,
        val direct: Boolean = false,
        val health: CallHealth = CallHealth(),
        val recording: RecordingState = RecordingState.NONE,
        val route: RouteState = RouteState.SETTLED,
        /** Their version can show pictures. */
        val canVideo: Boolean = false,
        val myCamera: Boolean = false,
        val theirCamera: Boolean = false,
        /** Width by height of their picture; 0 until the first one. */
        val theirShape: Float = 0f,
    ) : CallState
    data class Ended(val reason: String) : CallState
}

/** What's wrong with a live call's sound right now; all true when nothing is. */
data class CallHealth(
    val myMic: Boolean = true,
    val mySpeaker: Boolean = true,
    val theirMic: Boolean = true,
    val theirSpeaker: Boolean = true,
    /** Their voice is arriving; false after a few seconds of nothing at all (the connection is stuck). */
    val hearing: Boolean = true,
)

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
    /** Trying to get the call to the partner's phone at all (Tor can be slow to reach a phone that slept). */
    private const val REACH_MS = 60_000L
    /** The caller waits this much past the partner's ring, for an answer at the last second to connect. */
    private const val CONNECT_GRACE_MS = 20_000L
    /** No answer to being asked by then means no. */
    private const val ANSWER_MS = 30_000L
    private const val ENDED_SHOWN_MS = 2_000L
    /** How long an answered call may take to find a line, and how long the caller may take to agree to use its own. */
    private const val LINE_MS = 75_000L
    private const val CLAIM_MS = 6_000

    private val _state = MutableStateFlow<CallState>(CallState.Idle)
    val state: StateFlow<CallState> = _state

    private val worker = Executors.newCachedThreadPool()
    private val timer = Executors.newSingleThreadScheduledExecutor()
    private var timeout: ScheduledFuture<*>? = null
    private var id: String? = null
    private var key: ByteArray? = null
    @Volatile private var session: CallSession? = null
    @Volatile private var deal: RecordingDeal? = null
    @Volatile private var track: OwnTrack? = null
    private var unanswered: ScheduledFuture<*>? = null
    /** On the phone being called: the lines the call could use. */
    private var lines: CallLines<TorTransport.Stream>? = null
    /** On the caller's phone: the line it opened while ringing, until the other phone wants it. */
    private var offered: TorTransport.Stream? = null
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
        _state.value = CallState.Calling()
        CallService.start(app)
        worker.execute {
            val sent = runCatching { Session.running()!!.sendCallOffer(callId, callKey) }.isSuccess
            if (!sent) finish(callId, "Couldn't reach your partner")
        }
        ringFor(callId, REACH_MS, "Couldn't reach their phone")
    }

    /** The call reached the partner's phone (it's ringing there now). */
    @Synchronized
    fun onReached(callId: String) {
        if (callId != id || _state.value != CallState.Calling(reached = false)) return
        _state.value = CallState.Calling(reached = true)
        ringFor(callId, RING_MS + CONNECT_GRACE_MS, "No answer")
        worker.execute { offerLine(callId) }
    }

    /**
     * We just reached their phone, but it may not be able to reach ours: open the call's line from here as well, for them
     * to use once they accept (an older version refuses it).
     */
    private fun offerLine(callId: String) {
        val stream = runCatching { Session.running()!!.openCallStream(callId) }.getOrNull() ?: return
        val callKey = synchronized(this) {
            if (callId != id || _state.value !is CallState.Calling) {
                stream.close()
                return
            }
            offered = stream
            key ?: return
        }
        // It took over the open connection: have another for what else there is to send, such as hanging up.
        runCatching { Session.running()?.warmForCall() }
        stream.timeoutMs = 0
        val used = CallLines.wanted(stream.input) && synchronized(this) {
            (callId == id && _state.value is CallState.Calling).also {
                if (it) {
                    timeout?.cancel(false)
                    _state.value = CallState.Connecting
                    offered = null
                }
            }
        }
        if (!used) return stream.close()
        if (runCatching { CallLines.agree(stream.output) }.isFailure) {
            stream.close()
            return finish(callId, "Couldn't connect")
        }
        run(callId, callKey, stream, caller = true)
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
                lines = CallLines { line ->
                    line.timeoutMs = CLAIM_MS
                    CallLines.ask(line.input, line.output)
                }
                _state.value = CallState.Ringing
                Alerts.incomingCall(app)
                ringFor(signal.id, RING_MS, "Missed call")
                // While it rings, make sure the connection to them works, so answering connects at once.
                runCatching { Session.running()?.warmForCall() }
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
        val from = lines ?: return
        worker.execute { from.ours(runCatching { Session.running()!!.openCallStream(callId) }.getOrNull()) }
        worker.execute {
            val stream = from.first(LINE_MS)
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

    /**
     * Their phone opened a stream to ours. If they are the one calling, it's for us to use once we accept. Otherwise they
     * accepted, and the call runs on this (network) thread.
     */
    fun onStream(callId: String, stream: TorTransport.Stream): Boolean {
        val spare = synchronized(this) { lines.takeIf { callId == id && (_state.value == CallState.Ringing || _state.value == CallState.Connecting) } }
        if (spare != null) {
            // The line lives as long as this thread stays: until the call is over, or it's closed unused.
            if (spare.theirs(stream)) while (synchronized(this) { callId == id } && !stream.closed) Thread.sleep(250)
            return true
        }
        val callKey = synchronized(this) {
            if (callId != id || _state.value !is CallState.Calling) return false
            timeout?.cancel(false)
            _state.value = CallState.Connecting
            key ?: return false
        }
        run(callId, callKey, stream, caller = true)
        return true
    }

    fun setMuted(muted: Boolean) {
        session?.muted = muted
        change { it.copy(muted = muted) }
    }

    /** Your answer when their calls go direct and yours use Tor, for this call only. */
    fun goDirect(yes: Boolean) = worker.execute { session?.goDirect(yes) }

    /** Turns this phone's camera on or off for them. The screen opens the camera itself, and hands over its pictures. */
    fun setCamera(on: Boolean) {
        val call = session ?: return
        if ((_state.value as? CallState.Active)?.myCamera == on) return
        change { it.copy(myCamera = on) }
        // As it stands by then: two quick taps may run in either order.
        worker.execute { call.setCamera((_state.value as? CallState.Active)?.myCamera == true) }
        handsFree()
    }

    val video: CallVideo? get() = session?.video

    /** With pictures nobody holds the phone to an ear: the speaker, unless a headset is on. */
    private fun handsFree() {
        val now = _state.value as? CallState.Active ?: return
        if ((now.myCamera || now.theirCamera) && !now.speaker && !CallService.headset(app)) setSpeaker(true)
    }

    // The state is changed from the network's, the camera's and the screen's threads.
    @Synchronized
    private fun change(to: (CallState.Active) -> CallState.Active) {
        (_state.value as? CallState.Active)?.let { _state.value = to(it) }
    }

    fun setSpeaker(on: Boolean) {
        CallService.speaker(app, on)
        change { it.copy(speaker = on) }
    }

    /** Asks the partner to record this call. */
    fun askToRecord() = worker.execute { deal?.ask() }

    fun answerRecording(yes: Boolean) = worker.execute { deal?.answer(yes) }

    fun stopRecording() = worker.execute { deal?.stop() }

    /** Recording was asked for, agreed, refused or stopped. Only a yes from both gets here with ON. */
    private fun onRecording(now: RecordingState, recordingId: String?) {
        unanswered?.cancel(false)
        if (now == RecordingState.ASKING) unanswered = timer.schedule({ stopRecording() }, ANSWER_MS, TimeUnit.MILLISECONDS)
        val ended = track
        track = null
        val messenger = Session.running()
        if (ended != null) worker.execute { ended.take().let { (voice, ms) -> runCatching { messenger?.recordings?.end(ended.id, voice, ms) } } }
        if (now == RecordingState.ON && recordingId != null) {
            runCatching { messenger!!.recordings.begin(recordingId, System.currentTimeMillis()) }
                .onSuccess { track = OwnTrack(recordingId) }
                // This phone can't keep it, so it isn't recorded, and neither phone says it is.
                .onFailure { stopRecording() }
        }
        change { it.copy(recording = now) }
    }

    private fun run(callId: String, callKey: ByteArray, stream: TorTransport.Stream, caller: Boolean) {
        // What can't be read counts as Tor: an address is never given away by mistake.
        val direct = runCatching { Session.running()?.directCalls() }.getOrNull() ?: false
        // Said before the call counts as active; shown as soon as it does.
        var route = RouteState.SETTLED
        var canVideo = false
        val call = CallSession(
            stream, callKey, caller, direct,
            onRoute = { now ->
                route = now
                change { it.copy(route = now) }
            },
            onCanVideo = {
                canVideo = true
                change { it.copy(canVideo = true) }
            },
            onTheirCamera = { on, width, height ->
                change { it.copy(theirCamera = on, theirShape = if (height > 0) width / height.toFloat() else 0f) }
                handsFree()
            },
            onPath = { on -> change { it.copy(direct = on) } },
            onHealth = { health -> change { it.copy(health = health) } },
            onRecording = { deal?.received(it) },
            onOwnVoice = { track?.add(it) },
        ) { rtt ->
            change { it.copy(rttMs = rtt) }
        }
        synchronized(this) {
            if (id != callId) {
                stream.close()
                return
            }
            session = call
            deal = RecordingDeal(call::sendRecording, ::onRecording)
            _state.value = CallState.Active(since = System.currentTimeMillis(), route = route, canVideo = canVideo)
        }
        CallService.inCall(app)
        call.run()
        finish(callId, "Call ended")
    }

    private fun ringFor(callId: String, ms: Long, reason: String) {
        timeout?.cancel(false)
        timeout = timer.schedule({
            worker.execute { runCatching { Session.running()?.sendCallEnd(callId, "timeout") } }
            finish(callId, reason)
        }, ms, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun finish(callId: String, reason: String) {
        if (callId != id) return
        id = null
        key?.fill(0)
        key = null
        timeout?.cancel(false)
        lines?.end()
        lines = null
        offered?.close()
        offered = null
        // What was recorded until now is kept, however the call ended.
        deal?.over()
        deal = null
        session?.close()
        session = null
        if (::app.isInitialized) {
            Alerts.cancelCall(app)
            CallService.callOver(app)
            CallService.stop(app)
        }
        _state.value = CallState.Ended(reason)
        timer.schedule({
            if (_state.value is CallState.Ended) _state.value = CallState.Idle
        }, ENDED_SHOWN_MS, TimeUnit.MILLISECONDS)
    }
}

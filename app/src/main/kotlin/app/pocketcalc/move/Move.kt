package app.pocketcalc.move

import android.content.Context
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.data.MessageStore
import app.pocketcalc.data.Session
import java.io.Closeable
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What a move is doing, for the screens. */
sealed interface MoveState {
    data object Starting : MoveState
    /** The new phone shows [code]. Null: there is no Wi-Fi and no Bluetooth to be reached by. */
    data class Showing(val code: String?) : MoveState
    data class Looking(val way: MoveWay) : MoveState
    data class Going(val way: MoveWay, val part: Float) : MoveState
    /** It has all arrived, and the new phone is making sure of it. */
    data object Checking : MoveState
    data object Done : MoveState
    data object Unsure : MoveState
    data class Failed(val why: Why) : MoveState

    enum class Why { NOT_FOUND, BROKE, OLDER_APP, NO_SPACE, NOT_EMPTY }
}

/** Something of a move is under way: the app doesn't lock for lying still meanwhile. */
object Moving {
    @Volatile var now = false
        internal set
}

/** Closes a line on which nothing has come or gone for a while, whatever carries it. */
internal class Watched(private val link: MoveLink, quietMs: Long, untilTrustedMs: Long? = null) : Closeable {
    @Volatile private var heard = System.nanoTime()
    @Volatile private var trusted = untilTrustedMs == null
    private val opened = System.nanoTime()
    private val watch = Executors.newSingleThreadScheduledExecutor { Thread(it).apply { isDaemon = true } }.also {
        it.scheduleWithFixedDelay({
            val now = System.nanoTime()
            // A stranger can't hold a line open by sending a byte now and then: before it has shown it knows the code, its time runs out.
            val late = !trusted && now - opened > (untilTrustedMs ?: 0) * 1_000_000
            if (late || now - heard > quietMs * 1_000_000) link.close()
        }, 500, 500, TimeUnit.MILLISECONDS)
    }

    val input: InputStream = object : FilterInputStream(link.input) {
        override fun read(): Int = super.read().also { heard = System.nanoTime() }
        override fun read(b: ByteArray, off: Int, len: Int): Int = `in`.read(b, off, len).also { heard = System.nanoTime() }
    }
    val output: OutputStream = object : FilterOutputStream(link.output) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len).also { heard = System.nanoTime() }
    }

    fun trust() {
        trusted = true
    }

    override fun close() {
        watch.shutdownNow()
        link.close()
    }
}

private const val QUIET_MS = 45_000L

/** The new phone: shows a code, and takes in what the phone that scanned it sends. */
class MoveIn(context: Context) : Closeable {
    private val app = context.applicationContext
    private val now = MutableStateFlow<MoveState>(MoveState.Starting)
    val state: StateFlow<MoveState> = now

    private val key = MoveKey()
    private val secret = Crypto.random(MoveCode.SECRET)
    private val closed = AtomicBoolean(false)
    private val open = java.util.Collections.synchronizedSet(HashSet<Closeable>())
    private val taking = AtomicBoolean(false)
    private var server: ServerSocket? = null
    private var beacon: MoveLinks.Beacon? = null

    /** Off the main thread. Also after Wi-Fi or Bluetooth was turned on: the code is then a new one. */
    @Synchronized
    fun start() {
        if (closed.get() || taking.get()) return
        stopListening()
        val addresses = MoveLinks.addresses()
        val listening = if (addresses.isEmpty()) null else runCatching { MoveLinks.listen() }.getOrNull()
        val calling = MoveLinks.beacon(app)
        server = listening
        beacon = calling
        if (listening == null && calling == null) {
            now.value = MoveState.Showing(null)
            return
        }
        listening?.let { socket -> thread(name = "move-wifi") { runCatching { while (true) take(MoveLinks.wifi(socket.accept())) } } }
        calling?.let { thread(name = "move-bt") { runCatching { while (true) take(it.accept()) } } }
        now.value = MoveState.Showing(MoveCode(key.public, secret, listening?.localPort ?: 0, addresses, calling?.code).text())
    }

    private fun take(link: MoveLink) {
        if (open.size >= MOST) return link.close()
        val line = Watched(link, QUIET_MS, untilTrustedMs = 10_000)
        open += line
        thread(name = "move-in") {
            var mine = false
            try {
                val channel = MoveChannel.answer(line.input, line.output, key, secret)
                // Only the phone that scanned the screen gets here. One at a time.
                if (closed.get() || !taking.compareAndSet(false, true)) return@thread
                mine = true
                line.trust()
                Moving.now = true
                now.value = MoveState.Going(link.way, 0f)
                val dir = app.noBackupFilesDir
                MoveDeal.receive(
                    channel, MessageStore.incoming(dir), MessageStore.SCHEMA_VERSION, empty = !MessageStore.exists(dir),
                    check = { file, theirs ->
                        now.value = MoveState.Checking
                        Session.withDataKey { MessageStore.adopt(file, theirs, it) }
                    },
                    use = { MessageStore.install(dir) },
                    progress = { now.value = MoveState.Going(link.way, it) },
                )
                now.value = MoveState.Done
                stopListening()
            } catch (failed: Exception) {
                // Strangers who never knew the code change nothing on the screen.
                if (mine) now.value = MoveState.Failed(why(failed))
            } finally {
                if (mine) {
                    Moving.now = false
                    if (now.value != MoveState.Done) taking.set(false)
                }
                open -= line
                line.close()
            }
        }
    }

    private fun stopListening() {
        runCatching { server?.close() }
        runCatching { beacon?.close() }
        server = null
        beacon = null
    }

    override fun close() {
        closed.set(true)
        stopListening()
        // Once it is Done there is nothing left to cut off but the goodbye.
        for (line in open.toList()) runCatching { line.close() }
    }

    private companion object {
        const val MOST = 4
    }
}

/** The old phone: finds the one whose [code] it scanned, sends everything, and stops being you. */
class MoveOut(context: Context, private val code: MoveCode) : Closeable {
    private val app = context.applicationContext
    private val now = MutableStateFlow<MoveState>(MoveState.Looking(MoveWay.WIFI))
    val state: StateFlow<MoveState> = now
    @Volatile private var line: Closeable? = null
    @Volatile private var closed = false

    fun start() {
        thread(name = "move-out") {
            var paused = false
            try {
                Moving.now = true
                val link = find()
                if (link == null) {
                    now.value = MoveState.Failed(MoveState.Why.NOT_FOUND)
                    return@thread
                }
                Watched(link, QUIET_MS).use { watched ->
                    line = watched
                    check(!closed) { "left" }
                    val channel = MoveChannel.join(watched.input, watched.output, code)
                    now.value = MoveState.Going(link.way, 0f)
                    // Only now does the chat stop here: the other phone is there and is the right one.
                    paused = true
                    val key = Session.beginMove(app)
                    try {
                        val file = MessageStore.whole(app.noBackupFilesDir)
                        val sent = MoveDeal.send(channel, file, key, MessageStore.SCHEMA_VERSION, stop = { Session.retire(app, sure = false) }) {
                            now.value = if (it >= 1f) MoveState.Checking else MoveState.Going(link.way, it)
                        }
                        if (sent == MoveDeal.Sent.DONE) Session.retire(app, sure = true)
                        now.value = if (sent == MoveDeal.Sent.DONE) MoveState.Done else MoveState.Unsure
                    } finally {
                        Crypto.wipe(key)
                    }
                }
            } catch (failed: Exception) {
                now.value = MoveState.Failed(why(failed))
            } finally {
                Moving.now = false
                // Not moved: the chat goes on here as before.
                if (paused) Session.endMove(app)
            }
        }
    }

    /** The network both are on first, as it's quickest; then Bluetooth. */
    private fun find(): MoveLink? {
        MoveLinks.overWifi(app, code)?.let { return it }
        if (closed || code.bluetooth == null) return null
        now.value = MoveState.Looking(MoveWay.BLUETOOTH)
        return MoveLinks.overBluetooth(app, code)
    }

    override fun close() {
        closed = true
        runCatching { line?.close() }
    }
}

private fun why(failed: Exception): MoveState.Why = when ((failed as? MoveDeal.Refused)?.why) {
    MoveDeal.Refusal.OLDER_APP -> MoveState.Why.OLDER_APP
    MoveDeal.Refusal.NO_SPACE -> MoveState.Why.NO_SPACE
    MoveDeal.Refusal.NOT_EMPTY -> MoveState.Why.NOT_EMPTY
    null -> MoveState.Why.BROKE
}

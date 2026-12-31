package app.pocketcalc.transport

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.os.SystemClock
import app.pocketcalc.BuildConfig
import android.util.Log
import app.pocketcalc.pairing.PairRequest
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * The app's own Tor, as in Crypto Pigeon: an app-owned `libtor` process controlled over a
 * cookie-authenticated control port, a persistent v3 onion service for receiving, and SOCKS
 * (with the onion name sent as a domain, never through system DNS) for sending.
 *
 * None of it listens on the network, not even loopback: the SOCKS and control ports and the onion service's inbox
 * are Unix sockets in Tor's own folder (private to this app), so no other app on the phone can find them, connect
 * to them, or learn from them that Tor runs here.
 *
 * Incoming requests must be signed by the pinned partner's device key ([PeerAuth]), fall inside the
 * clock window, carry a nonce never seen before ([NonceJournal]) and stay under rate limits;
 * everything else is refused before the app looks at it. The one exception is a request to pair
 * ([PeerAuth.PAIR_PATH]) while the Pair screen is open: signed by the key in the invite it carries.
 */
class TorTransport(
    context: Context,
    private val dir: File,
    private val deviceId: String,
    authSeed: ByteArray,
    private val savedOnionKey: String?,
    private val nonces: NonceJournal,
    private val host: Host,
) : Closeable {
    interface Host {
        /** Tor created this phone's onion identity: persist [key] so the address never changes. */
        fun onNewIdentity(key: String, onion: String)

        /** An authenticated request from the partner. Returns the response body, or null to refuse. */
        fun onRequest(sender: String, path: String, body: ByteArray): ByteArray?

        /** Bootstrapped, circuits built and the onion service published: messages can flow both ways. */
        fun onReady()

        /**
         * An authenticated partner opened a live stream ([PeerAuth.CALL_PATH]). Runs on the connection's
         * thread for as long as the stream is used; return false to refuse it.
         */
        fun onStream(sender: String, body: ByteArray, stream: Stream): Boolean = false

        /** Whether a phone that isn't pinned may ask to pair right now (the Pair screen is open, nobody paired yet). */
        fun openToPairing(): Boolean = false

        /**
         * The device key that must have signed [body], a pairing request from [sender], a phone that isn't pinned:
         * the key inside the invite it carries, if it's a valid request to this phone. Null refuses it.
         */
        fun pairingKey(sender: String, body: ByteArray): ByteArray? = null
    }

    /** A raw two-way connection to or from the partner's onion service, for a call. */
    class Stream(private val socket: LocalSocket, val input: InputStream, val output: OutputStream) : Closeable {
        /** A read that waits longer than this fails (0: forever). */
        var timeoutMs: Int
            get() = socket.soTimeout
            set(value) {
                socket.soTimeout = value
            }

        /** Keeps little queued on the way to Tor, so a call's audio doesn't fall behind. */
        fun sendBuffer(bytes: Int) {
            socket.sendBufferSize = bytes
        }

        @Volatile var closed = false
            private set

        override fun close() {
            closed = true
            runCatching { socket.close() }
        }
    }

    private class Pinned(val key: ByteArray) {
        val limit = RateBucket(System::currentTimeMillis, burst = 64, perSecond = 32)
    }

    private val authSeed = authSeed.copyOf()
    private val binary = File(context.applicationInfo.nativeLibraryDir, "libtor.so")
    private val pinned = ConcurrentHashMap<String, Pinned>()
    private val globalLimit = RateBucket(System::currentTimeMillis, burst = 192, perSecond = 128)
    // Pairing requests from phones that aren't pinned: a handful, slowly.
    private val strangerLimit = RateBucket(System::currentTimeMillis, burst = 4, perSecond = 1)
    // Kept-open connections each hold a thread, so a full pool refuses new ones instead of queueing them forever.
    private val inbound = ThreadPoolExecutor(1, MAX_INBOUND, 60, TimeUnit.SECONDS, SynchronousQueue())
    private val monitor = Executors.newSingleThreadScheduledExecutor()
    // The Unix sockets, in Tor's folder (0700, this app's alone).
    private val socksPath = File(dir, "socks")
    private val controlPath = File(dir, "control")
    private val inboxPath = File(dir, "inbox")
    private var binder: LocalSocket? = null
    private var server: LocalServerSocket? = null

    @Volatile private var closed = false
    @Volatile private var process: java.lang.Process? = null
    private var control: LocalSocket? = null
    private var controlIn: BufferedReader? = null
    private var controlOut: BufferedWriter? = null

    @Volatile var bootstrap = 0
        private set
    @Volatile var onion = ""
        private set
    @Volatile private var circuit = false
    @Volatile private var published = false
    private var wasReady = false
    private var loggedBootstrap = -1
    private var loggedCircuit = false

    val ready: Boolean get() = !closed && bootstrap == 100 && circuit && published && onion.isNotEmpty()

    fun start() {
        openInbox()
        Thread(::acceptLoop, "onion-accept").apply { isDaemon = true }.start()
        monitor.execute {
            try {
                launch()
                monitor.scheduleWithFixedDelay(::check, 0, 3, TimeUnit.SECONDS)
            } catch (failure: Exception) {
                if (!closed) Log.w(TAG, "tor start failed: ${failure.javaClass.simpleName}")
                close()
            }
        }
    }

    /** Accepts requests from this partner only, signed by [authKey] from their invite. */
    fun pin(partnerDeviceId: String, authKey: ByteArray) {
        pinned[partnerDeviceId] = Pinned(authKey.copyOf())
    }

    /** Stops accepting requests from a partner forgotten by unpairing. */
    fun unpin(partnerDeviceId: String) {
        pinned.remove(partnerDeviceId)
    }

    /** The onion service's inbox: a Unix socket bound in Tor's folder, which only this app (and its Tor) can reach. */
    private fun openInbox() {
        dir.mkdirs()
        inboxPath.delete()
        val socket = LocalSocket(LocalSocket.SOCKET_STREAM)
        socket.bind(LocalSocketAddress(inboxPath.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
        binder = socket
        server = LocalServerSocket(socket.fileDescriptor)
    }

    private fun connectTo(path: File): LocalSocket {
        val socket = LocalSocket(LocalSocket.SOCKET_STREAM)
        try {
            socket.connect(LocalSocketAddress(path.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            return socket
        } catch (failed: IOException) {
            runCatching { socket.close() }
            throw failed
        }
    }

    private fun launch() {
        check(binary.canExecute()) { "tor executable missing" }
        dir.mkdirs()
        // Left over from a Tor that didn't exit cleanly: Tor won't bind over them.
        socksPath.delete()
        controlPath.delete()
        val cookie = File(dir, "control.cookie")
        val args = listOf(
            binary.absolutePath,
            "--DataDirectory", dir.absolutePath,
            "--SocksPort", "unix:${socksPath.absolutePath}",
            "--ControlPort", "unix:${controlPath.absolutePath}",
            "--CookieAuthentication", "1",
            "--CookieAuthFile", cookie.absolutePath,
            // Tor exits by itself if the app's process dies, so it never lingers unattended.
            "--__OwningControllerProcess", Process.myPid().toString(),
            // Speed without giving anything away: a keep-alive every minute, so a mobile network can't silently drop
            // Tor's connections (which makes the next message slow), and a spare circuit kept ready all day.
            "--KeepalivePeriod", "60",
            "--CircuitsAvailableTimeout", "86400",
            "--Log", "err stdout",
            "--SafeLogging", "1",
        )
        process = ProcessBuilder(args).redirectErrorStream(true).redirectOutput(File("/dev/null")).start()

        var socket: LocalSocket? = null
        for (attempt in 0 until 100) {
            if (closed) return
            try {
                if (!cookie.isFile) throw IOException("no cookie yet")
                socket = connectTo(controlPath)
                break
            } catch (notYet: IOException) {
                socket = null
                Thread.sleep(200)
            }
        }
        val connected = socket ?: throw IOException("tor control unavailable")
        connected.soTimeout = 10_000
        control = connected
        controlIn = BufferedReader(InputStreamReader(connected.getInputStream(), Charsets.US_ASCII))
        controlOut = BufferedWriter(OutputStreamWriter(connected.getOutputStream(), Charsets.US_ASCII))

        val cookieBytes = cookie.readBytes()
        command("AUTHENTICATE " + cookieBytes.joinToString("") { "%02x".format(it) })
        cookieBytes.fill(0)
        command("SETEVENTS STATUS_CLIENT HS_DESC CIRC NETWORK_LIVENESS")
        val answer = command("ADD_ONION ${savedOnionKey ?: "NEW:ED25519-V3"} Port=80,unix:${inboxPath.absolutePath}")
        val address = answer.firstNotNullOfOrNull { it.removePrefix("250-ServiceID=").takeIf { id -> id != it } }?.plus(".onion")
        check(address != null && ONION.matches(address)) { "tor gave no onion address" }
        if (savedOnionKey == null) {
            val key = answer.firstNotNullOfOrNull { it.removePrefix("250-PrivateKey=").takeIf { k -> k != it } }
            check(key != null && key.startsWith("ED25519-V3:")) { "tor gave no onion key" }
            host.onNewIdentity(key, address)
        }
        onion = address
    }

    /**
     * The phone switched networks (Wi-Fi to mobile data, or back) or lost its connection. Tor's connections went with
     * the old network, and it would only notice minutes later: drop them now, and have Tor start afresh on the new one.
     */
    fun networkChanged(connected: Boolean) {
        if (closed) return
        if (BuildConfig.DEBUG) Log.i(TAG, if (connected) "network changed: restarting Tor's connections" else "network lost: Tor paused")
        synchronized(links) {
            links.values.forEach { it.close() }
            links.clear()
        }
        circuit = false
        runCatching {
            monitor.execute {
                runCatching {
                    command("SETCONF DisableNetwork=1")
                    if (connected) command("SETCONF DisableNetwork=0")
                }
            }
        }
    }

    private fun check() {
        try {
            nonces.prune(System.currentTimeMillis())
            if (process?.isAlive != true) throw IOException("tor exited")
            val state = command("GETINFO status/bootstrap-phase status/circuit-established").joinToString(" ")
            bootstrap = Regex("PROGRESS=(\\d+)").find(state)?.groupValues?.get(1)?.toInt()?.coerceAtMost(100) ?: bootstrap
            circuit = state.contains("status/circuit-established=1")
            if (BuildConfig.DEBUG && (bootstrap != loggedBootstrap || circuit != loggedCircuit || ready != wasReady)) {
                Log.i(TAG, "tor: bootstrap $bootstrap%, circuits ${if (circuit) "up" else "down"}, ${if (ready) "ready" else "not ready"}")
                loggedBootstrap = bootstrap
                loggedCircuit = circuit
            }
            if (ready && !wasReady) host.onReady()
            wasReady = ready
        } catch (stopped: Exception) {
            if (!closed) Log.w(TAG, "tor monitor stopped: ${stopped.javaClass.simpleName}")
            close()
        }
    }

    /** Sends a control command; asynchronous events that arrive meanwhile update the state. */
    @Synchronized
    private fun command(text: String): List<String> {
        val out = controlOut ?: throw IOException("tor closed")
        val input = controlIn ?: throw IOException("tor closed")
        out.write(text + "\r\n")
        out.flush()
        val lines = ArrayList<String>()
        while (true) {
            val line = input.readLine() ?: throw EOFException()
            if (line.length > 8192 || lines.size > 100) throw IOException("tor control reply too long")
            if (line.startsWith("650")) {
                if (onion.isNotEmpty() && line.startsWith("650 HS_DESC UPLOADED ${onion.removeSuffix(".onion")}")) published = true
                if (line.startsWith("650 NETWORK_LIVENESS DOWN")) circuit = false
                continue
            }
            lines += line
            if (Regex("[0-9]{3} .*").matches(line)) {
                if (!line.startsWith("250 ")) throw IOException("tor refused: ${line.take(3)}")
                return lines
            }
        }
    }

    /** An open connection to the partner's onion service, reused so a message needs no new circuit or stream. */
    private class Link(val host: String, val socket: LocalSocket) : Closeable {
        val input = BufferedInputStream(socket.inputStream)
        val output: OutputStream = socket.outputStream
        @Volatile var closed = false
            private set

        override fun close() {
            closed = true
            runCatching { socket.close() }
        }
    }

    private val links = HashMap<String, Link>()

    fun hasLink(onionHost: String): Boolean = synchronized(links) { links.containsKey(onionHost) }

    /**
     * POSTs [body] to the partner's onion service, signed with this phone's device key. Uses the open
     * connection when there is one (fast: no Tor circuit or stream to build), otherwise opens one and
     * keeps it. Throws if not delivered.
     */
    fun post(onionHost: String, path: String, body: ByteArray, timeoutMs: Int): ByteArray {
        if (!ready || !ONION.matches(onionHost)) throw IOException("tor not ready")
        val started = SystemClock.elapsedRealtime()
        synchronized(links) { links.remove(onionHost) }?.let { open ->
            try {
                open.socket.soTimeout = REUSED_TIMEOUT_MS
                return exchange(open, path, body).also { keep(open); timing(path, started, warm = true) }
            } catch (stale: IOException) {
                // The circuit went away meanwhile: open a new connection below.
                open.close()
            }
        }
        try {
            val fresh = connect(onionHost, timeoutMs)
            try {
                return exchange(fresh, path, body).also { keep(fresh); timing(path, started, warm = false) }
            } catch (failed: IOException) {
                fresh.close()
                throw failed
            }
        } catch (failed: IOException) {
            if (BuildConfig.DEBUG) Log.i(TAG, "${path.substringAfterLast('/')} failed after ${SystemClock.elapsedRealtime() - started} ms: ${failed.message?.take(40)}")
            throw failed
        }
    }

    /**
     * Opens a stream to the partner for a call: a signed request, then the connection is the call's. Takes over the open
     * connection when there is one (messages and pings keep it warm), so the call connects at once; otherwise opens one.
     */
    fun openStream(onionHost: String, path: String, body: ByteArray, timeoutMs: Int): Stream {
        if (!ready || !ONION.matches(onionHost)) throw IOException("tor not ready")
        synchronized(links) { links.remove(onionHost) }?.let { open ->
            try {
                open.socket.soTimeout = REUSED_TIMEOUT_MS
                return stream(open, path, body)
            } catch (refused: Refused) {
                // Their phone answered and said no: a new connection would hear the same.
                throw refused
            } catch (stale: IOException) {
                // The circuit went away meanwhile: open a new connection below.
            }
        }
        return stream(connect(onionHost, timeoutMs), path, body)
    }

    private fun stream(link: Link, path: String, body: ByteArray): Stream {
        try {
            exchange(link, path, body)
            // (A LocalSocket can't say whether it's closed: the link keeps its own flag.)
            if (link.closed) throw IOException("partner refused the stream")
            return Stream(link.socket, link.input, link.output)
        } catch (failed: IOException) {
            link.close()
            throw failed
        }
    }

    private fun connect(onionHost: String, timeoutMs: Int): Link {
        val socket = connectTo(socksPath)
        try {
            socket.soTimeout = timeoutMs
            return Link(onionHost, socket).also { socks(it.input, it.output, onionHost) }
        } catch (failed: IOException) {
            runCatching { socket.close() }
            lookAgain()
            throw failed
        }
    }

    // When the partner's phone last reached ours, and when Tor was last told to forget the way to theirs.
    @Volatile private var heardAt = Long.MIN_VALUE / 2
    private var forgotAt = Long.MIN_VALUE / 2

    /**
     * Couldn't reach the partner. Tor keeps their address record, and won't ask for it again for many minutes: if their app
     * has started afresh since, that way leads nowhere. So it's told to forget the record and look again: soon if they
     * can reach us, so they are certainly online, and now and then if not.
     */
    private fun lookAgain() {
        val now = SystemClock.elapsedRealtime()
        val wait = if (now - heardAt < HEARD_LATELY_MS) LOOK_AGAIN_MS else LOOK_AGAIN_QUIET_MS
        synchronized(links) {
            if (closed || now - forgotAt < wait) return
            forgotAt = now
        }
        if (BuildConfig.DEBUG) Log.i(TAG, "looking for the partner's address again")
        newPath()
    }

    /** The partner's phone answered but wouldn't take the request. */
    class Refused(status: String) : IOException("partner refused: $status")

    private fun exchange(link: Link, path: String, body: ByteArray): ByteArray {
        val time = System.currentTimeMillis()
        val nonce = PeerAuth.newNonce()
        val signature = synchronized(authSeed) { PeerAuth.sign(authSeed, deviceId, time, nonce, "POST", path, body) }
        val header = "POST $path HTTP/1.1\r\nHost: ${link.host}\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\n" +
            "X-PC-Sender: $deviceId\r\nX-PC-Time: $time\r\nX-PC-Nonce: $nonce\r\nX-PC-Signature: $signature\r\n\r\n"
        // One write, so a small message leaves in as few Tor cells as possible.
        link.output.write(header.toByteArray(Charsets.US_ASCII) + body)
        link.output.flush()

        val status = line(link.input) ?: throw EOFException()
        // Reached them, and they said no to this very request (not "slow down" or "your clock is off").
        if (status.matches(Regex("HTTP/1\\.[01] (403|413) .*"))) throw Refused(status.take(16))
        if (!status.matches(Regex("HTTP/1\\.[01] 200 .*"))) throw IOException("partner refused: ${status.take(16)}")
        val headers = headers(link.input)
        val size = headers["content-length"]?.toIntOrNull() ?: throw IOException("no length")
        if (size !in 0..PeerAuth.MAX_BODY) throw IOException("reply too large")
        val reply = read(link.input, size)
        if (headers["connection"].equals("close", ignoreCase = true)) link.close()
        return reply
    }

    private fun keep(link: Link) {
        if (closed || link.closed) return link.close()
        synchronized(links) { links.put(link.host, link) }?.close()
    }

    private fun timing(path: String, started: Long, warm: Boolean) {
        if (BuildConfig.DEBUG) {
            val how = if (warm) "open connection" else "new connection"
            Log.i(TAG, "${path.substringAfterLast('/')} answered in ${SystemClock.elapsedRealtime() - started} ms ($how)")
        }
    }

    /**
     * HTTPS GET of a public file (map tiles) through Tor. The name goes to Tor, never to system DNS, and
     * the certificate must match [host]. Throws on any failure.
     */
    fun fetch(host: String, path: String, maxBytes: Int, userAgent: String): ByteArray {
        // A new way through Tor takes seconds, so the last one is used again while it's fresh.
        val idle = synchronized(webLines) {
            webLines.removeAll { line -> (SystemClock.elapsedRealtime() - line.usedAt > WEB_LINE_MS).also { if (it) line.close() } }
            webLines.lastOrNull { it.host == host }?.also { webLines.remove(it) }
        }
        if (idle != null) {
            try {
                return ask(idle, path, maxBytes, userAgent)
            } catch (gone: NoFile) {
                throw gone
            } catch (closedByThem: IOException) {
                // The website hung up in the meantime: once more, on a new line.
            }
        }
        return ask(webLine(host), path, maxBytes, userAgent)
    }

    private class NoFile(status: Int) : IOException("fetch refused: $status")

    /** One GET on [line], which is kept for the next one if the answer ended cleanly. */
    private fun ask(line: WebLine, path: String, maxBytes: Int, userAgent: String): ByteArray {
        var keep = false
        try {
            line.output.write("GET $path HTTP/1.1\r\nHost: ${line.host}\r\nUser-Agent: $userAgent\r\nAccept: image/png\r\nConnection: keep-alive\r\n\r\n".toByteArray(Charsets.US_ASCII))
            line.output.flush()
            val status = STATUS.matchEntire(line(line.input) ?: throw EOFException())?.groupValues?.get(1)?.toInt() ?: throw IOException("not http")
            val headers = headers(line.input)
            val length = headers["content-length"]?.toIntOrNull()
            if (status != 200) throw NoFile(status)
            if (length == null || length !in 1..maxBytes) throw IOException("no usable length")
            val body = read(line.input, length)
            keep = !closed && !headers["connection"].equals("close", ignoreCase = true)
            return body
        } finally {
            line.usedAt = SystemClock.elapsedRealtime()
            if (keep) synchronized(webLines) { webLines += line } else line.close()
        }
    }

    /** An open, checked TLS line to a public website. */
    private class WebLine(val host: String, private val socket: LocalSocket, val input: InputStream, val output: OutputStream) : Closeable {
        var usedAt = 0L
        override fun close() {
            runCatching { socket.close() }
        }
    }

    private val webLines = ArrayList<WebLine>()

    /** HTTPS POST of JSON to a public website through Tor, with the same checks as [fetch]. Returns the status and the reply. */
    fun postTo(host: String, path: String, json: ByteArray, maxBytes: Int, userAgent: String): Pair<Int, ByteArray> =
        https(
            host,
            "POST $path HTTP/1.0\r\nHost: $host\r\nUser-Agent: $userAgent\r\nAccept: application/json\r\n" +
                "Content-Type: application/json\r\nContent-Length: ${json.size}\r\n\r\n",
            json,
        ).use { whole(it, 0, maxBytes) }

    /** New connections take a new path through Tor from now on: for when a website turns one exit away. Open ones stay. */
    fun newPath() {
        runCatching { command("SIGNAL NEWNYM") }
    }

    /** The status and the whole body of a small reply; throws above [maxBytes]. */
    private fun whole(reply: Reply, minBytes: Int, maxBytes: Int): Pair<Int, ByteArray> {
        val length = reply.headers["content-length"]?.toIntOrNull()
        if (length != null) {
            // A refusal may well be empty: only a file that was given must have something in it.
            if (length !in (if (reply.status == 200) minBytes else 0)..maxBytes) throw IOException("file too large")
            return reply.status to read(reply.body, length)
        }
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val n = reply.body.read(buffer)
            if (n < 0) break
            body.write(buffer, 0, n)
            if (body.size() > maxBytes) throw IOException("file too large")
        }
        return reply.status to body.toByteArray()
    }

    /** A public server's answer, read as it comes: [status], [headers] (names in lower case), then the [body]. */
    class Reply internal constructor(val status: Int, val headers: Map<String, String>, val body: InputStream, private val socket: LocalSocket) : Closeable {
        override fun close() {
            runCatching { socket.close() }
        }
    }

    /**
     * HTTPS GET of a public file through Tor, streamed, from byte [from] on (a Range request) for a big file that comes
     * in several goes (the pet's brain). As [fetch]: the name goes to Tor, the certificate must match [host]. Any
     * status comes back, redirects too, for the caller to judge; a read that waits 30 s fails. Close it when done.
     */
    fun get(host: String, path: String, userAgent: String, accept: String, from: Long = 0): Reply {
        val range = if (from > 0) "Range: bytes=$from-\r\n" else ""
        return https(host, "GET $path HTTP/1.0\r\nHost: $host\r\nUser-Agent: $userAgent\r\nAccept: $accept\r\n$range\r\n", ByteArray(0))
    }

    private fun webLine(host: String): WebLine {
        if (!ready) throw IOException("tor not ready")
        val raw = connectTo(socksPath)
        try {
            raw.soTimeout = FETCH_TIMEOUT_MS
            val rawIn = BufferedInputStream(raw.inputStream)
            socks(rawIn, raw.outputStream, host, 443)
            val tls = TlsStreams(host, 443, rawIn, raw.outputStream)
            tls.handshake()
            return WebLine(host, raw, BufferedInputStream(tls.input), tls.output)
        } catch (failed: Exception) {
            raw.close()
            throw failed
        }
    }

    private fun https(host: String, header: String, send: ByteArray): Reply {
        if (!ready) throw IOException("tor not ready")
        val raw = connectTo(socksPath)
        try {
            raw.soTimeout = FETCH_TIMEOUT_MS
            val rawIn = BufferedInputStream(raw.inputStream)
            socks(rawIn, raw.outputStream, host, 443)
            // TLS by hand (TlsStreams): no SSLSocket can sit on a Unix socket. Same checks: a trusted chain for [host].
            val tls = TlsStreams(host, 443, rawIn, raw.outputStream)
            tls.handshake()
            // HTTP/1.0: the reply is the plain body (never chunked), ending when the server closes the connection.
            tls.output.apply {
                write(header.toByteArray(Charsets.US_ASCII) + send)
                flush()
            }
            val input = BufferedInputStream(tls.input)
            val status = line(input) ?: throw EOFException()
            val code = STATUS.matchEntire(status)?.groupValues?.get(1)?.toInt() ?: throw IOException("not http: ${status.take(16)}")
            return Reply(code, headers(input), input, raw)
        } catch (failed: Exception) {
            raw.close()
            throw failed
        }
    }

    /** SOCKS5 CONNECT by domain name: the address goes to Tor, never to system DNS. */
    private fun socks(input: InputStream, output: OutputStream, onionHost: String, port: Int = 80) {
        output.write(byteArrayOf(5, 1, 0))
        output.flush()
        if (input.read() != 5 || input.read() != 0) throw IOException("socks auth failed")
        val name = onionHost.toByteArray(Charsets.US_ASCII)
        output.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte()))
        output.flush()
        if (input.read() != 5 || input.read() != 0 || input.read() != 0) throw IOException("partner unreachable")
        val length = when (input.read()) {
            1 -> 4
            4 -> 16
            3 -> input.read()
            else -> throw IOException("socks reply invalid")
        }
        read(input, length + 2)
    }

    private fun acceptLoop() {
        val listening = server ?: return
        while (!closed) {
            val socket = try {
                listening.accept()
            } catch (stopped: IOException) {
                return
            }
            try {
                inbound.execute { serve(socket) }
            } catch (busy: Exception) {
                socket.close()
            }
        }
    }

    private fun serve(socket: LocalSocket) {
        socket.use { client ->
            try {
                val timed = TimedInput(client.inputStream, { client.soTimeout = it })
                timed.within(FIRST_REQUEST_TIMEOUT_MS)
                val input = BufferedInputStream(timed)
                val output = client.outputStream
                // Every request is authenticated on its own; the connection stays open only after one succeeds.
                while (!closed) {
                    val first = line(input) ?: return
                    if (!globalLimit.take()) return reply(output, "429 Too Many Requests")
                    val parts = first.split(' ')
                    if (parts.size != 3 || parts[0] != "POST" || parts[1] !in PATHS || parts[2] != "HTTP/1.1") return reply(output, "404 Not Found")
                    val path = parts[1]
                    val headers = headers(input)
                    if (headers.containsKey("transfer-encoding")) return reply(output, "400 Bad Request")
                    val size = headers["content-length"]?.toIntOrNull() ?: return reply(output, "411 Length Required")
                    if (size !in 1..PeerAuth.MAX_BODY) return reply(output, "413 Content Too Large")
                    val sender = headers["x-pc-sender"].orEmpty()
                    val known = pinned[sender]
                    // A phone that isn't pinned may only ask to pair, with a small body, while this phone is open to it.
                    val stranger = known == null && path == PeerAuth.PAIR_PATH && size <= PairRequest.MAX_BODY && host.openToPairing()
                    if (known == null && !stranger) return reply(output, "403 Forbidden")
                    if (stranger && !strangerLimit.take()) return reply(output, "429 Too Many Requests")
                    val time = headers["x-pc-time"]?.toLongOrNull() ?: return reply(output, "403 Forbidden")
                    val nonce = headers["x-pc-nonce"]
                    timed.within(BODY_TIMEOUT_MS)
                    val body = read(input, size)
                    // A stranger proves itself with the device key in the invite it carries.
                    val key = known?.key ?: host.pairingKey(sender, body) ?: return reply(output, "403 Forbidden")
                    if (!PeerAuth.verify(key, headers["x-pc-signature"], sender, time, nonce, "POST", path, body)) {
                        return reply(output, "403 Forbidden")
                    }
                    if (known != null && !known.limit.take()) return reply(output, "429 Too Many Requests")
                    val now = System.currentTimeMillis()
                    if (!PeerAuth.inWindow(now, time)) return reply(output, "422 Unprocessable Content")
                    if (!nonces.claim(sender, nonce!!, time, now)) return reply(output, "403 Forbidden")
                    if (known != null) heardAt = SystemClock.elapsedRealtime()
                    if (path == PeerAuth.CALL_PATH) {
                        // From here the connection is the call's, until it ends.
                        timed.within(null)
                        reply(output, "200 OK", keepOpen = true)
                        host.onStream(sender, body, Stream(client, input, output))
                        return
                    }
                    val answer = host.onRequest(sender, path, body) ?: return reply(output, "403 Forbidden")
                    // A stranger gets its answer and nothing more: the connection stays open for the partner only.
                    if (stranger) return reply(output, "200 OK", answer)
                    reply(output, "200 OK", answer, keepOpen = true)
                    timed.within(IDLE_TIMEOUT_MS)
                }
            } catch (invalid: Exception) {
                // Malformed, timed out or closed by the partner: drop it without detail.
            }
        }
    }

    private fun reply(output: OutputStream, status: String, body: ByteArray = ByteArray(0), keepOpen: Boolean = false) {
        val connection = if (keepOpen) "keep-alive" else "close"
        val header = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: $connection\r\n\r\n"
        output.write(header.toByteArray(Charsets.US_ASCII) + body)
        output.flush()
    }

    override fun close() {
        if (closed) return
        closed = true
        bootstrap = 0
        onion = ""
        // A blocked accept() doesn't wake on close() alone: shut the listening socket down first.
        binder?.let { b -> runCatching { Os.shutdown(b.fileDescriptor, OsConstants.SHUT_RDWR) } }
        runCatching { server?.close() }
        runCatching { binder?.close() }
        inboxPath.delete()
        runCatching { control?.close() }
        process?.let { tor ->
            tor.destroy()
            if (!tor.waitFor(2, TimeUnit.SECONDS)) tor.destroyForcibly()
        }
        inbound.shutdownNow()
        monitor.shutdownNow()
        synchronized(links) {
            links.values.forEach { it.close() }
            links.clear()
        }
        synchronized(webLines) {
            webLines.forEach { it.close() }
            webLines.clear()
        }
        authSeed.fill(0)
    }

    private companion object {
        const val TAG = "PocketcalcTor"
        val PATHS = setOf(PeerAuth.ENVELOPE_PATH, PeerAuth.PING_PATH, PeerAuth.CALL_PATH, PeerAuth.PAIR_PATH)
        const val MAX_INBOUND = 8
        // A new connection gets 15 s to authenticate; an authenticated one stays open while the partner pings.
        const val FIRST_REQUEST_TIMEOUT_MS = 15_000
        const val IDLE_TIMEOUT_MS = 15 * 60_000
        // The largest request (768 KB) over a slow Tor line. The sender gives up after 90 s anyway.
        const val BODY_TIMEOUT_MS = 120_000
        // On an open connection the answer comes in a second or two, even on mobile data; 10 s means the circuit is
        // gone. Giving up sooner on one that's only slow would cost far more: a new connection takes 20-60 s.
        const val REUSED_TIMEOUT_MS = 10_000
        const val FETCH_TIMEOUT_MS = 30_000
        const val HEARD_LATELY_MS = 3 * 60_000L
        const val LOOK_AGAIN_MS = 45_000L
        const val LOOK_AGAIN_QUIET_MS = 10 * 60_000L
        /** How long an idle line to a website is worth keeping. */
        private const val WEB_LINE_MS = 45_000L
        val ONION = Regex("[a-z2-7]{56}\\.onion")
        val STATUS = Regex("HTTP/1\\.[01] (\\d{3})(?: .*)?")

        fun line(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            var c: Int
            while (true) {
                c = input.read()
                if (c == -1 || c == '\n'.code) break
                if (c != '\r'.code) out.write(c)
                if (out.size() > 8192) throw IOException("line too long")
            }
            return if (c == -1 && out.size() == 0) null else out.toString("US-ASCII")
        }

        fun headers(input: InputStream): Map<String, String> {
            val headers = HashMap<String, String>()
            var total = 0
            while (true) {
                val next = line(input) ?: break
                if (next.isEmpty()) break
                total += next.length
                val colon = next.indexOf(':')
                if (total > 16_384 || colon <= 0) throw IOException("bad headers")
                if (headers.put(next.substring(0, colon).trim().lowercase(), next.substring(colon + 1).trim()) != null) throw IOException("repeated header")
            }
            return headers
        }

        fun read(input: InputStream, length: Int): ByteArray {
            val bytes = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val n = input.read(bytes, offset, length - offset)
                if (n < 0) throw EOFException()
                offset += n
            }
            return bytes
        }
    }
}

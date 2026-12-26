package app.pocketcalc.transport

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status

/**
 * TLS over a plain pair of streams: an SSLEngine driven by hand. Needed because Tor's SOCKS port is a Unix socket
 * in the app's private folder, and no SSLSocket can wrap one. The certificate must chain to a trusted root and match
 * [host] (checked by the engine and again after the handshake). Blocking; one reader and one writer.
 */
internal class TlsStreams(private val host: String, port: Int, private val rawIn: InputStream, private val rawOut: OutputStream) {
    private val engine: SSLEngine = SSLContext.getDefault().createSSLEngine(host, port).apply {
        useClientMode = true
        sslParameters = sslParameters.apply {
            endpointIdentificationAlgorithm = "HTTPS"
            serverNames = listOf(SNIHostName(host))
        }
    }
    // Network bytes waiting to be unwrapped, and unwrapped bytes waiting to be read: both kept in read mode.
    private var netIn: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize).also { it.flip() }
    private var appIn: ByteBuffer = ByteBuffer.allocate(engine.session.applicationBufferSize).also { it.flip() }
    private var netOut: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize)
    private val empty = ByteBuffer.allocate(0)

    /** Runs the handshake; throws unless the server proved it is [host]. */
    fun handshake() {
        engine.beginHandshake()
        while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_WRAP -> wrap(empty)
                HandshakeStatus.NEED_UNWRAP -> if (!unwrap()) throw EOFException("tls closed during handshake")
                HandshakeStatus.NEED_TASK -> runTasks()
                else -> break
            }
        }
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, engine.session)) throw IOException("certificate isn't for $host")
    }

    val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (!appIn.hasRemaining()) if (!unwrap()) return -1
            val n = minOf(len, appIn.remaining())
            appIn.get(b, off, n)
            return n
        }
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) = wrap(ByteBuffer.wrap(b, off, len))
        override fun flush() = rawOut.flush()
    }

    private fun wrap(source: ByteBuffer) {
        do {
            netOut.clear()
            val result = engine.wrap(source, netOut)
            when (result.status) {
                Status.OK -> Unit
                Status.BUFFER_OVERFLOW -> {
                    netOut = ByteBuffer.allocate(netOut.capacity() * 2)
                    continue
                }
                Status.CLOSED -> throw IOException("tls closed")
                else -> throw IOException("tls wrap failed")
            }
            netOut.flip()
            rawOut.write(netOut.array(), netOut.arrayOffset() + netOut.position(), netOut.remaining())
            rawOut.flush()
            if (result.handshakeStatus == HandshakeStatus.NEED_TASK) runTasks()
        } while (source.hasRemaining())
    }

    /** Unwraps one record into [appIn], reading from the network as needed. False at the end of the stream. */
    private fun unwrap(): Boolean {
        while (true) {
            appIn.compact()
            val result = try {
                engine.unwrap(netIn, appIn)
            } finally {
                appIn.flip()
            }
            when (result.status) {
                Status.OK -> {
                    if (result.handshakeStatus == HandshakeStatus.NEED_TASK) runTasks()
                    return true
                }
                Status.BUFFER_UNDERFLOW -> if (!readNetwork()) return false
                Status.BUFFER_OVERFLOW -> {
                    val bigger = ByteBuffer.allocate(appIn.capacity() * 2)
                    bigger.put(appIn)
                    bigger.flip()
                    appIn = bigger
                }
                Status.CLOSED -> return false
                else -> throw IOException("tls unwrap failed")
            }
        }
    }

    private fun readNetwork(): Boolean {
        netIn.compact()
        if (!netIn.hasRemaining()) {
            netIn.flip()
            netIn = ByteBuffer.allocate(netIn.capacity() * 2).put(netIn)
        }
        val n = rawIn.read(netIn.array(), netIn.arrayOffset() + netIn.position(), netIn.remaining())
        if (n > 0) netIn.position(netIn.position() + n)
        netIn.flip()
        return n >= 0
    }

    private fun runTasks() {
        while (true) (engine.delegatedTask ?: return).run()
    }
}

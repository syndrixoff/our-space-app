package app.pocketcalc

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.crypto.Ed25519
import app.pocketcalc.transport.NonceJournal
import app.pocketcalc.transport.PeerAuth
import app.pocketcalc.transport.TorTransport
import java.io.File

/*
 * Debug builds only: the Tor transport end to end on one phone, no partner or vault needed. It starts its own Tor
 * (a throwaway identity in its own folder), waits until it's ready, sends a signed request to its own onion address
 * (out through the SOCKS socket, across Tor, back in through the inbox socket), and fetches one map tile over TLS.
 * Numbers only in logcat ("TorSelfTest"). Start it with:
 *   adb shell am start -n app.pocketcalc.debug/app.pocketcalc.BunnyLabActivity --ez tortest true
 */
internal object TorSelfTest {
    private const val TAG = "TorSelfTest"

    fun run(context: Context) = Thread({
        val dir = File(context.noBackupFilesDir, "tor-selftest").apply { mkdirs() }
        val deviceId = "selftest-" + Crypto.random(4).joinToString("") { "%02x".format(it) }
        val seed = Crypto.random(32)
        var answered = 0
        val transport = TorTransport(
            context, File(dir, "tor"), deviceId, seed, null, NonceJournal(File(dir, "n.bin"), System.currentTimeMillis()),
            object : TorTransport.Host {
                override fun onNewIdentity(key: String, onion: String) = Unit
                override fun onRequest(sender: String, path: String, body: ByteArray): ByteArray {
                    answered++
                    return "{\"ok\":true}".toByteArray()
                }
                override fun onReady() = Unit
            },
        )
        val started = SystemClock.elapsedRealtime()
        try {
            transport.pin(deviceId, Ed25519.publicKey(seed))
            transport.start()
            while (!transport.ready && SystemClock.elapsedRealtime() - started < 240_000) Thread.sleep(500)
            if (!transport.ready) {
                Log.i(TAG, "not ready after 240 s (bootstrap ${transport.bootstrap}%)")
                return@Thread
            }
            Log.i(TAG, "ready in ${SystemClock.elapsedRealtime() - started} ms (Unix sockets)")
            for (i in 1..3) {
                val t = SystemClock.elapsedRealtime()
                val reply = runCatching { transport.post(transport.onion, PeerAuth.PING_PATH, "{\"n\":$i}".toByteArray(), 60_000) }
                Log.i(TAG, "ping $i to own onion: ${if (reply.isSuccess) "answered" else "failed (${reply.exceptionOrNull()?.javaClass?.simpleName})"} in ${SystemClock.elapsedRealtime() - t} ms")
            }
            Log.i(TAG, "inbox served $answered requests")
            val t = SystemClock.elapsedRealtime()
            val tile = runCatching { transport.fetch("tile.openstreetmap.org", "/3/4/2.png", 512 * 1024, "PocketCalc/0.1 (Android)") }
            Log.i(TAG, "map tile over TLS: ${tile.getOrNull()?.size ?: "failed (${tile.exceptionOrNull()?.javaClass?.simpleName}: ${tile.exceptionOrNull()?.message?.take(60)})"} bytes in ${SystemClock.elapsedRealtime() - t} ms")
        } catch (failure: Exception) {
            Log.i(TAG, "failed: ${failure.javaClass.simpleName}")
        } finally {
            transport.close()
            seed.fill(0)
            Log.i(TAG, "done")
        }
    }, "tor-selftest").apply { isDaemon = true }.start()
}

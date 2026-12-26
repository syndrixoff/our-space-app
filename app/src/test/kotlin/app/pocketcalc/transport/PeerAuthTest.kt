package app.pocketcalc.transport

import app.pocketcalc.crypto.Ed25519
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerAuthTest {
    private val seed = Ed25519.generateSeed()
    private val key = Ed25519.publicKey(seed)
    private val sender = "6f1b2c3d-1111-2222-3333-444455556666"
    private val now = 1_766_418_000_000
    private val body = """{"envelopeId":"x","ciphertext":"abc"}""".encodeToByteArray()

    private fun signed(nonce: String = PeerAuth.newNonce(), time: Long = now) =
        Triple(nonce, time, PeerAuth.sign(seed, sender, time, nonce, "POST", PeerAuth.ENVELOPE_PATH, body))

    @Test
    fun aSignedRequestVerifies() {
        val (nonce, time, signature) = signed()
        assertTrue(PeerAuth.verify(key, signature, sender, time, nonce, "POST", PeerAuth.ENVELOPE_PATH, body))
    }

    @Test
    fun anyChangeBreaksTheSignature() {
        val (nonce, time, signature) = signed()
        val path = PeerAuth.ENVELOPE_PATH
        assertFalse(PeerAuth.verify(key, signature, "someone-else", time, nonce, "POST", path, body))
        assertFalse(PeerAuth.verify(key, signature, sender, time + 1, nonce, "POST", path, body))
        assertFalse(PeerAuth.verify(key, signature, sender, time, PeerAuth.newNonce(), "POST", path, body))
        assertFalse(PeerAuth.verify(key, signature, sender, time, nonce, "GET", path, body))
        assertFalse(PeerAuth.verify(key, signature, sender, time, nonce, "POST", "/p2p/v1/other", body))
        assertFalse(PeerAuth.verify(key, signature, sender, time, nonce, "POST", path, body + 1))
        // A different device's key, or a malformed header, is refused outright.
        assertFalse(PeerAuth.verify(Ed25519.publicKey(Ed25519.generateSeed()), signature, sender, time, nonce, "POST", path, body))
        assertFalse(PeerAuth.verify(key, "not-a-signature", sender, time, nonce, "POST", path, body))
        assertFalse(PeerAuth.verify(key, signature, sender, time, "short", "POST", path, body))
    }

    @Test
    fun requestsOutsideTheClockWindowAreRefused() {
        assertTrue(PeerAuth.inWindow(now, now - 599_000))
        assertFalse(PeerAuth.inWindow(now, now - 601_000))
        assertFalse(PeerAuth.inWindow(now, now + 601_000))
    }

    @Test
    fun theJournalRejectsReplaysEvenAfterARestart() {
        val dir = Files.createTempDirectory("nonces").toFile()
        val file = File(dir, "n.bin")
        val nonce = PeerAuth.newNonce()
        val journal = NonceJournal(file, now)
        assertTrue(journal.claim(sender, nonce, now, now))
        assertFalse(journal.claim(sender, nonce, now, now + 1000))
        // Same nonce from a different sender is a different request.
        assertTrue(journal.claim("other-sender", nonce, now, now))
        // The app restarts: the journal is read back from disk and still remembers.
        val reopened = NonceJournal(file, now + 2000)
        assertFalse(reopened.claim(sender, nonce, now, now + 2000))
        // Outside the window it's refused regardless.
        assertFalse(reopened.claim(sender, PeerAuth.newNonce(), now - PeerAuth.CLOCK_WINDOW_MS - 1, now))
    }

    @Test
    fun rateBucketLimitsBursts() {
        var clock = 0L
        val bucket = RateBucket({ clock }, burst = 3, perSecond = 1)
        repeat(3) { assertTrue(bucket.take()) }
        assertFalse(bucket.take())
        clock += 1000
        assertTrue(bucket.take())
    }
}

package app.pocketcalc.move

import app.pocketcalc.crypto.Crypto
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters

/**
 * What the new phone shows as a QR code: a key made for this one move, a secret nobody else sees, and where to reach it,
 * on the network both phones are on or by Bluetooth. It holds nothing about either of you.
 */
class MoveCode(val key: ByteArray, val secret: ByteArray, val port: Int, val addresses: List<InetAddress>, val bluetooth: Bluetooth?) {
    class Bluetooth(val service: UUID, val psm: Int)

    init {
        require(key.size == 32 && secret.size == SECRET && port in 0..65535 && addresses.size <= MAX_ADDRESSES)
        require(bluetooth == null || bluetooth.psm in 1..0xFFFF)
    }

    fun text(): String {
        val out = ByteBuffer.allocate(512).put(VERSION).put(key).put(secret).putShort(port.toShort()).put(addresses.size.toByte())
        for (address in addresses) out.put(address.address.size.toByte()).put(address.address)
        if (bluetooth == null) out.put(0) else out.put(1).putLong(bluetooth.service.mostSignificantBits).putLong(bluetooth.service.leastSignificantBits).putShort(bluetooth.psm.toShort())
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out.array().copyOf(out.position()))
    }

    companion object {
        private const val PREFIX = "PCMOVE:"
        private const val VERSION: Byte = 1
        const val SECRET = 16
        const val MAX_ADDRESSES = 6

        /** Null for anything that isn't one, or that points outside the network the phone is on. */
        fun read(text: String): MoveCode? = runCatching {
            require(text.startsWith(PREFIX) && text.length < 600)
            val from = ByteBuffer.wrap(Base64.getUrlDecoder().decode(text.removePrefix(PREFIX)))
            require(from.get() == VERSION)
            val key = ByteArray(32).also(from::get)
            val secret = ByteArray(SECRET).also(from::get)
            val port = from.short.toInt() and 0xFFFF
            val count = from.get().toInt()
            require(count in 0..MAX_ADDRESSES)
            val addresses = List(count) {
                val size = from.get().toInt()
                require(size == 4 || size == 16)
                InetAddress.getByAddress(ByteArray(size).also(from::get))
            }
            // A code can never send this phone's history to an address on the internet.
            require(addresses.all(::nearby))
            val bluetooth = if (from.get().toInt() == 1) Bluetooth(UUID(from.long, from.long), from.short.toInt() and 0xFFFF) else null
            require(!from.hasRemaining())
            MoveCode(key, secret, port, addresses, bluetooth)
        }.getOrNull()

        /** On the same Wi-Fi or hotspot, never further away. */
        fun nearby(address: InetAddress): Boolean {
            val bytes = address.address
            // fc00::/7 is IPv6's version of a home network's addresses.
            return address.isSiteLocalAddress && bytes.size == 4 || bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
        }
    }
}

/** The new phone's half of the key in the code. Made for one move and forgotten with it. */
class MoveKey {
    private val private = X25519PrivateKeyParameters(Crypto.random(32), 0)
    val public: ByteArray = private.generatePublicKey().encoded

    fun agree(theirs: ByteArray): ByteArray = ByteArray(32).also {
        // Throws for the few keys that would give the same answer whatever ours is.
        X25519Agreement().run { init(private); calculateAgreement(X25519PublicKeyParameters(theirs, 0), it, 0) }
    }
}

/**
 * The two phones' line: whatever carries it (Wi-Fi, a hotspot, Bluetooth) sees only sealed blocks. The old phone knows it
 * talks to the phone whose screen it scanned, by that phone's key; the new one knows the other saw its screen, by the
 * secret. Blocks are numbered, so none can be repeated, dropped or swapped without the line closing.
 */
class MoveChannel private constructor(input: InputStream, output: OutputStream, private val sending: ByteArray, private val receiving: ByteArray) {
    private val from = input as? DataInputStream ?: DataInputStream(input)
    private val to = DataOutputStream(output)
    private var sent = 0L
    private var received = 0L

    /** From any thread: the new phone says it's still working while it checks what it got. */
    @Synchronized
    fun send(type: Int, body: ByteArray = NOTHING, size: Int = body.size) {
        require(size <= BLOCK)
        val cipher = cipher(Cipher.ENCRYPT_MODE, sending, sent++)
        val plain = ByteArray(1 + size)
        plain[0] = type.toByte()
        System.arraycopy(body, 0, plain, 1, size)
        val sealed = cipher.doFinal(plain)
        // One write each: a Bluetooth packet per small write would be far slower.
        to.write(ByteBuffer.allocate(4 + sealed.size).putInt(sealed.size).put(sealed).array())
        to.flush()
    }

    /** The next block: its type and what's in it. Throws if the line broke or someone touched it. */
    fun receive(): Pair<Int, ByteArray> {
        val size = from.readInt()
        if (size !in 17..BLOCK + 17) throw IOException("bad block")
        val sealed = ByteArray(size).also(from::readFully)
        val plain = try {
            cipher(Cipher.DECRYPT_MODE, receiving, received++).doFinal(sealed)
        } catch (changed: java.security.GeneralSecurityException) {
            throw IOException("not from the other phone")
        }
        return plain[0].toInt() to plain.copyOfRange(1, plain.size)
    }

    private fun cipher(mode: Int, key: ByteArray, number: Long) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(number).array()))
    }

    companion object {
        const val BLOCK = 32 * 1024
        private val NOTHING = ByteArray(0)
        private const val HELLO = 0
        private val MAGIC = "PCMV1".encodeToByteArray()

        /** The old phone's side: it scanned [code]. */
        fun join(input: InputStream, output: OutputStream, code: MoveCode): MoveChannel {
            val mine = MoveKey()
            output.write(MAGIC + mine.public)
            output.flush()
            val (toNew, toOld) = keys(mine.agree(code.key), code.key, mine.public, code.secret)
            return MoveChannel(input, output, sending = toNew, receiving = toOld).also {
                it.send(HELLO)
                if (it.receive().first != HELLO) throw IOException("not the phone that was scanned")
            }
        }

        /** The new phone's side: it shows the code made of [key] and [secret]. Throws for anyone who didn't scan it. */
        fun answer(input: InputStream, output: OutputStream, key: MoveKey, secret: ByteArray): MoveChannel {
            val from = DataInputStream(input)
            val start = ByteArray(MAGIC.size + 32).also(from::readFully)
            if (!start.copyOf(MAGIC.size).contentEquals(MAGIC)) throw IOException("something else")
            val theirs = start.copyOfRange(MAGIC.size, start.size)
            val agreed = try {
                key.agree(theirs)
            } catch (weak: IllegalStateException) {
                throw IOException("weak key")
            }
            val (toNew, toOld) = keys(agreed, key.public, theirs, secret)
            return MoveChannel(from, output, sending = toOld, receiving = toNew).also {
                if (it.receive().first != HELLO) throw IOException("didn't scan the code")
                it.send(HELLO)
            }
        }

        private fun keys(agreed: ByteArray, new: ByteArray, old: ByteArray, secret: ByteArray): Pair<ByteArray, ByteArray> {
            val salt = Crypto.sha256(MAGIC, new, old)
            val material = agreed + secret
            try {
                return Crypto.hkdf(material, salt, "pc-move-to-new-v1") to Crypto.hkdf(material, salt, "pc-move-to-old-v1")
            } finally {
                Crypto.wipe(material, agreed)
            }
        }
    }
}

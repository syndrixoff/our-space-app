package app.pocketcalc.data

import app.pocketcalc.pet.PetCue
import app.pocketcalc.pet.SosCalm
import app.pocketcalc.together.Touches
import android.content.Context
import app.pocketcalc.background.Alerts
import app.pocketcalc.background.DeliveryService
import app.pocketcalc.call.Calls
import app.pocketcalc.crypto.Crypto
import app.pocketcalc.location.ShareService
import app.pocketcalc.chat.Messenger
import app.pocketcalc.crypto.DeviceKey
import app.pocketcalc.pet.PetKeeper
import app.pocketcalc.pet.PetVault
import java.io.File

/**
 * What is unlocked right now. Crypto Pigeon's two locks:
 *
 *  - Quick Lock (leaving the app): the data key stays in memory, so the calculator code is enough.
 *  - Full Lock ([lockFully], or the process ending after a restart or swipe-away): the key is wiped
 *    and the passphrase is needed again, or a fingerprint if that is on ([Finger]).
 */
object Session {
    internal const val VAULT_FILE = "v.bin"
    @Volatile private var dataKey: ByteArray? = null
    @Volatile private var store: MessageStore? = null
    @Volatile private var messenger: Messenger? = null
    @Volatile private var pet: PetKeeper? = null
    @Volatile private var mind: app.pocketcalc.mind.Mind? = null

    /**
     * The message being typed, in memory only: a quick lock (the phone put down, a look at another app) keeps it, a
     * full one doesn't.
     */
    @Volatile var draft: String = ""

    val isUnlocked: Boolean get() = dataKey != null

    fun vaultExists(context: Context): Boolean = vault(context).exists

    /** Creates the vault (keeping any messages from before it existed) and unlocks it. Slow: call off the main thread. */
    @Synchronized
    fun create(context: Context, passphrase: String) {
        // A new vault has a new key: a sealed copy of an old one would open nothing.
        Finger.turnOff(context)
        val dir = context.noBackupFilesDir
        val legacy = MessageStore.legacyKey(dir)
        dataKey = if (legacy != null) vault(context).create(passphrase, legacy).also { Crypto.wipe(legacy) } else vault(context).create(passphrase)
        MessageStore.forgetLegacyKey(dir)
    }

    /** False for a wrong passphrase. Slow: call off the main thread. */
    @Synchronized
    fun unlock(context: Context, passphrase: String): Boolean {
        dataKey = vault(context).unlock(passphrase) ?: return false
        return true
    }

    /** Opens it with a copy of the data key, kept by [Finger]. */
    @Synchronized
    fun unlockWith(key: ByteArray) {
        require(key.size == 32) { "data key must be 32 bytes" }
        dataKey = key.copyOf()
    }

    /** For [Finger], which seals a copy. Only while unlocked. */
    @Synchronized
    fun <T> withDataKey(use: (ByteArray) -> T): T = use(checkNotNull(dataKey) { "vault is locked" })

    /** Slow: call off the main thread. */
    fun changePassphrase(context: Context, old: String, new: String): Boolean = vault(context).changePassphrase(old, new)

    /** True if [passphrase] is the vault's. Changes nothing. Slow: call off the main thread. */
    fun checkPassphrase(context: Context, passphrase: String): Boolean =
        vault(context).unlock(passphrase)?.also { Crypto.wipe(it) } != null

    /** The message database. Only while unlocked. */
    @Synchronized
    fun store(context: Context): MessageStore {
        store?.let { return it }
        // A move that was just cut off takes a moment to end; then the chat goes on, or this phone has stopped.
        val until = System.nanoTime() + 15_000_000_000
        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        while (moving && System.nanoTime() < until) (this as java.lang.Object).wait(100)
        check(!moving && !isRetired(context)) { "moved to another phone" }
        val key = checkNotNull(dataKey) { "vault is locked" }
        return MessageStore.open(context.noBackupFilesDir, key).also { store = it }
    }

    /** The secure chat, started (Tor included) on first use. Only while unlocked; call off the main thread. */
    @Synchronized
    fun messenger(context: Context): Messenger =
        messenger ?: Messenger(context.applicationContext, store(context)).also {
            messenger = it
            val app = context.applicationContext
            it.onReceived = { Alerts.messageArrived(app) }
            it.onStoredCare = { event ->
                // A locked vault or a failed memory write must never fail message delivery.
                if (isUnlocked) runCatching { pet(app).log(event) }
            }
            it.onSos = {
                // Mochi stays calm and plain for a while, with no AI (SosCalm).
                SosCalm.raise(PetCue.SOS_RECEIVED)
                Alerts.sos(app)
            }
            it.onTouch = { Touches.arrived(app) }
            it.onCall = { signal -> Calls.onSignal(app, signal) }
            it.onCallStream = { id, stream -> Calls.onStream(id, stream) }
            it.onCallReached = { id -> Calls.onReached(id) }
            it.start()
        }

    /** The chat if it is already running, without starting it. */
    fun running(): Messenger? = messenger

    /**
     * What the pet keeps about you (memory, nicknames, ratings), in the vault. Only while unlocked; throws if the
     * vault is locked or can't be read. Slow the first time: call off the main thread.
     */
    @Synchronized
    fun pet(context: Context): PetKeeper = pet ?: PetKeeper(PetInVault(context.applicationContext)).also { pet = it }

    /** Mochi in conversation, and what she can look up. Only while unlocked; call off the main thread. */
    @Synchronized
    fun mind(context: Context): app.pocketcalc.mind.Mind = mind ?: app.pocketcalc.mind.Mind(context.applicationContext, store(context)) { messenger?.recordings }.also { mind = it }

    /** Drops the pet's memory and nicknames from RAM: on any lock, quick or full. */
    @Synchronized
    fun dropPet() {
        pet = null
        mind = null
    }

    /** The vault's database, looked up on every call, so it throws once the vault locks. */
    private class PetInVault(private val context: Context) : PetVault {
        override fun read(key: String): String? = store(context).meta(key)
        override fun write(key: String, value: String) = store(context).setMeta(key, value)
        override fun delete(key: String) = store(context).deleteMeta(key)
    }

    // Moving everything to another phone (move/Move)

    private const val RETIRED_FILE = "r.bin"
    @Volatile private var moving = false
    private val _retired = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** This phone has handed everything to a new one ([retire]). */
    val retired: kotlinx.coroutines.flow.StateFlow<Boolean> = _retired

    /** Closes the chat and the database, so its file can be sent whole, and gives a copy of its key. The vault stays open. */
    @Synchronized
    fun beginMove(context: Context): ByteArray {
        val key = checkNotNull(dataKey) { "vault is locked" }.copyOf()
        moving = true
        Calls.hangUp()
        ShareService.stop(context)
        DeliveryService.stop(context)
        dropPet()
        messenger?.close()
        messenger = null
        store?.close()
        store = null
        return key
    }

    /** The move is over, one way or the other. If this phone wasn't [retire]d, the chat starts again. */
    fun endMove(context: Context) {
        moving = false
        if (isUnlocked && !isRetired(context)) runCatching { messenger(context) }
    }

    /**
     * This phone has handed everything over and never uses its keys again: two phones that are both you would lose
     * messages. [sure] once the new phone said it has started. The mark is on the disk before this returns.
     */
    fun retire(context: Context, sure: Boolean) {
        java.io.FileOutputStream(File(context.noBackupFilesDir, RETIRED_FILE)).use {
            it.write(if (sure) 1 else 0)
            it.fd.sync()
        }
        _retired.value = true
    }

    fun isRetired(context: Context): Boolean = File(context.noBackupFilesDir, RETIRED_FILE).exists().also { _retired.value = it }

    /** The new phone said that it started. */
    fun isSurelyRetired(context: Context): Boolean = runCatching { File(context.noBackupFilesDir, RETIRED_FILE).readBytes().single() == 1.toByte() }.getOrDefault(false)

    /** Its owner looked: the new phone never got it. */
    fun unretire(context: Context) {
        File(context.noBackupFilesDir, RETIRED_FILE).delete()
        _retired.value = false
    }

    /** Full Lock: background delivery and Tor stop, the database closes and the key is wiped. */
    @Synchronized
    fun lockFully(context: Context) {
        // Without the key nothing can be encrypted, so a call and location sharing end too.
        Calls.hangUp()
        ShareService.stop(context)
        DeliveryService.stop(context)
        dropPet()
        draft = ""
        messenger?.close()
        messenger = null
        store?.close()
        store = null
        dataKey?.let { Crypto.wipe(it) }
        dataKey = null
    }

    private fun vault(context: Context) = Vault(File(context.noBackupFilesDir, VAULT_FILE), DeviceKey("settings-vault"))
}

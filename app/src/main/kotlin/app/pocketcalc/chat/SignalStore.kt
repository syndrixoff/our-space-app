package app.pocketcalc.chat

import android.database.SQLException
import java.security.MessageDigest
import java.util.UUID
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.ReusedBaseKeyException
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord

/**
 * libsignal's records, kept opaque inside the vault's SQLCipher database (as in Crypto Pigeon).
 *
 * Identities are pinned on first use. If the partner's identity key ever changes, the partner is
 * marked unverified and changed, and libsignal refuses to encrypt or decrypt until the user
 * compares the safety number again: a swapped key never slips through silently.
 */
class SignalStore(private val db: SQLiteDatabase) : SignalProtocolStore {
    private fun address(remote: SignalProtocolAddress) = "${remote.name}.${remote.deviceId}"

    private fun blob(sql: String, vararg args: String): ByteArray? =
        db.rawQuery(sql, args).use { if (it.moveToFirst()) it.getBlob(0) else null }

    private fun blobs(sql: String): List<ByteArray> =
        db.rawQuery(sql, arrayOf<String>()).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getBlob(0)) } }

    private fun put(table: String, id: Int, record: ByteArray) =
        db.execSQL("INSERT INTO $table(id, record) VALUES(?, ?) ON CONFLICT(id) DO UPDATE SET record = excluded.record", arrayOf<Any>(id, record))

    // Identity

    override fun getIdentityKeyPair(): IdentityKeyPair =
        IdentityKeyPair(checkNotNull(blob("SELECT identity_key_pair FROM account WHERE singleton = 1")) { "no account" })

    override fun getLocalRegistrationId(): Int =
        db.rawQuery("SELECT registration_id FROM account WHERE singleton = 1", arrayOf<String>()).use { it.moveToFirst(); it.getInt(0) }

    override fun saveIdentity(remote: SignalProtocolAddress, key: IdentityKey): IdentityKeyStore.IdentityChange {
        val current = blob("SELECT identity_key FROM signal_identities WHERE address = ?", address(remote))
        if (current != null && !MessageDigest.isEqual(current, key.serialize())) {
            markChanged()
            throw SecurityException("partner identity changed")
        }
        if (current == null) db.execSQL("INSERT INTO signal_identities(address, identity_key) VALUES(?, ?)", arrayOf<Any>(address(remote), key.serialize()))
        return IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
    }

    override fun isTrustedIdentity(remote: SignalProtocolAddress, key: IdentityKey, direction: IdentityKeyStore.Direction): Boolean {
        val current = blob("SELECT identity_key FROM signal_identities WHERE address = ?", address(remote))
        if (current == null || MessageDigest.isEqual(current, key.serialize())) return true
        markChanged()
        return false
    }

    override fun getIdentity(remote: SignalProtocolAddress): IdentityKey? =
        blob("SELECT identity_key FROM signal_identities WHERE address = ?", address(remote))?.let { IdentityKey(it, 0) }

    /** Written again by the messenger after a refused message: its own transaction takes back what is written here. */
    fun markChanged() = db.execSQL("UPDATE partner SET identity_changed = 1, verified = 0")

    // Sessions

    override fun loadSession(remote: SignalProtocolAddress): SessionRecord =
        blob("SELECT record FROM signal_sessions WHERE address = ?", address(remote))?.let { SessionRecord(it) } ?: SessionRecord()

    override fun loadExistingSessions(addresses: List<SignalProtocolAddress>): List<SessionRecord> = addresses.map {
        blob("SELECT record FROM signal_sessions WHERE address = ?", address(it))?.let { bytes -> SessionRecord(bytes) }
            ?: throw NoSessionException("no session for ${address(it)}")
    }

    override fun getSubDeviceSessions(name: String): List<Int> =
        db.rawQuery("SELECT address FROM signal_sessions WHERE address LIKE ?", arrayOf("$name.%")).use { cursor ->
            buildList {
                while (cursor.moveToNext()) cursor.getString(0).substringAfterLast('.').toIntOrNull()?.takeIf { it != 1 }?.let(::add)
            }
        }

    override fun storeSession(remote: SignalProtocolAddress, record: SessionRecord) = db.execSQL(
        "INSERT INTO signal_sessions(address, record) VALUES(?, ?) ON CONFLICT(address) DO UPDATE SET record = excluded.record",
        arrayOf<Any>(address(remote), record.serialize()),
    )

    override fun containsSession(remote: SignalProtocolAddress): Boolean =
        blob("SELECT record FROM signal_sessions WHERE address = ?", address(remote))?.let { SessionRecord(it).hasSenderChain() } ?: false

    override fun deleteSession(remote: SignalProtocolAddress) = db.execSQL("DELETE FROM signal_sessions WHERE address = ?", arrayOf<Any>(address(remote)))

    override fun deleteAllSessions(name: String) = db.execSQL("DELETE FROM signal_sessions WHERE address LIKE ?", arrayOf<Any>("$name.%"))

    // Prekeys

    override fun loadPreKey(id: Int): PreKeyRecord =
        PreKeyRecord(blob("SELECT record FROM signal_prekeys WHERE id = ?", "$id") ?: throw InvalidKeyIdException("no prekey $id"))

    override fun storePreKey(id: Int, record: PreKeyRecord) = put("signal_prekeys", id, record.serialize())
    override fun containsPreKey(id: Int) = blob("SELECT record FROM signal_prekeys WHERE id = ?", "$id") != null
    override fun removePreKey(id: Int) = db.execSQL("DELETE FROM signal_prekeys WHERE id = ?", arrayOf<Any>(id))

    override fun loadSignedPreKey(id: Int): SignedPreKeyRecord =
        SignedPreKeyRecord(blob("SELECT record FROM signal_signed_prekeys WHERE id = ?", "$id") ?: throw InvalidKeyIdException("no signed prekey $id"))

    override fun loadSignedPreKeys(): List<SignedPreKeyRecord> = blobs("SELECT record FROM signal_signed_prekeys").map { SignedPreKeyRecord(it) }
    override fun storeSignedPreKey(id: Int, record: SignedPreKeyRecord) = put("signal_signed_prekeys", id, record.serialize())
    override fun containsSignedPreKey(id: Int) = blob("SELECT record FROM signal_signed_prekeys WHERE id = ?", "$id") != null
    override fun removeSignedPreKey(id: Int) = db.execSQL("DELETE FROM signal_signed_prekeys WHERE id = ?", arrayOf<Any>(id))

    override fun loadKyberPreKey(id: Int): KyberPreKeyRecord =
        KyberPreKeyRecord(blob("SELECT record FROM signal_kyber_prekeys WHERE id = ?", "$id") ?: throw InvalidKeyIdException("no kyber prekey $id"))

    override fun loadKyberPreKeys(): List<KyberPreKeyRecord> = blobs("SELECT record FROM signal_kyber_prekeys").map { KyberPreKeyRecord(it) }
    override fun storeKyberPreKey(id: Int, record: KyberPreKeyRecord) = put("signal_kyber_prekeys", id, record.serialize())

    /** Both halves of prekey [id], and the note of who used it. */
    fun removePrekeys(id: Int) {
        removeSignedPreKey(id)
        db.execSQL("DELETE FROM signal_kyber_prekeys WHERE id = ?", arrayOf<Any>(id))
        db.execSQL("DELETE FROM signal_kyber_used WHERE prekey_id = ?", arrayOf<Any>(id))
    }

    override fun containsKyberPreKey(id: Int) = blob("SELECT record FROM signal_kyber_prekeys WHERE id = ?", "$id") != null

    /** The invite's Kyber key is a last-resort key, used by every new session: a reused base key with it is a replay. */
    override fun markKyberPreKeyUsed(id: Int, signedId: Int, baseKey: ECPublicKey) {
        try {
            db.execSQL(
                "INSERT INTO signal_kyber_used(prekey_id, signed_prekey_id, base_key) VALUES(?, ?, ?)",
                arrayOf<Any>(id, signedId, baseKey.serialize()),
            )
        } catch (duplicate: SQLException) {
            throw ReusedBaseKeyException("kyber base key reused")
        }
    }

    // Sender keys (group messaging; unused for a couple but part of the interface)

    override fun storeSenderKey(sender: SignalProtocolAddress, distributionId: UUID, record: SenderKeyRecord) = db.execSQL(
        "INSERT INTO signal_sender_keys(sender, distribution_id, record) VALUES(?, ?, ?) " +
            "ON CONFLICT(sender, distribution_id) DO UPDATE SET record = excluded.record",
        arrayOf<Any>(address(sender), distributionId.toString(), record.serialize()),
    )

    override fun loadSenderKey(sender: SignalProtocolAddress, distributionId: UUID): SenderKeyRecord? =
        blob("SELECT record FROM signal_sender_keys WHERE sender = ? AND distribution_id = ?", address(sender), distributionId.toString())
            ?.let { SenderKeyRecord(it) }
}

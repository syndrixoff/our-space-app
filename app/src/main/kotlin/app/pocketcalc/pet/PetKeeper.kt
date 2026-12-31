package app.pocketcalc.pet

import java.time.ZoneId

/**
 * Where the pet keeps what she knows about the two of you: the vault's encrypted database, and nowhere else.
 * Reads throw while the vault is locked or can't be read; null means only "never saved".
 */
interface PetVault {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun delete(key: String)
}

/**
 * The pet's memory, your nicknames and how you rated her lines, all in the vault. Made after unlock and dropped on
 * lock (Session.pet). Nothing here touches a file or a log. Safe to call from any thread, one call at a time.
 */
class PetKeeper(private val vault: PetVault, zone: ZoneId = ZoneId.systemDefault()) {
    // Preserve the cooldown across screen visits only for this unlocked vault.
    val chatWatch = ChatWatch()
    // A vault that can't be read throws right here, rather than starting empty and wiping the memory on the next save.
    private val memory = PetMemory(object : PetMemory.Store {
        override fun load() = vault.read(MEMORY)
        override fun save(text: String) = vault.write(MEMORY, text)
    }, zone)

    /** Runs [block] with the memory, alone. */
    @Synchronized
    fun <T> withMemory(block: (PetMemory) -> T): T = block(memory)

    /** What the pet calls you. Blank clears a nickname. */
    var names: Names
        @Synchronized get() = Names(vault.read(NICK_YOU), vault.read(NICK_PARTNER))
        @Synchronized set(value) {
            keep(NICK_YOU, nickname(value.you))
            keep(NICK_PARTNER, nickname(value.partner))
        }

    /**
     * Puts one shared care event into the memory, from this phone's point of view and at the time it happened, so a
     * partner's event that arrives late still lands when they did it. The same event again (synced twice) counts once.
     */
    @Synchronized
    fun log(event: PetEvent) {
        val type = PetLines.event(event.care) ?: return
        memory.log(type, if (event.byMe) "you" else "partner", event.at)
    }

    /** Whether she's shown in 3D on her screen; 2D unless chosen. A display choice, kept by "Forget everything". */
    var in3d: Boolean
        @Synchronized get() = vault.read(VIEW_3D) == "1"
        @Synchronized set(value) = if (value) vault.write(VIEW_3D, "1") else vault.delete(VIEW_3D)

    /**
     * Only an explicit local opt-in enables analysis. Old versions encoded both default and on by
     * deleting the key, so those installations must choose again. An explicit off remains off.
     */
    var noticesChat: Boolean
        @Synchronized get() = vault.read(NOTICES_CHAT) == "1"
        @Synchronized set(value) {
            if (!value) chatWatch.clear()
            vault.write(NOTICES_CHAT, if (value) "1" else "0")
        }

    /** Mochi may read the chat, listen to voice messages and look at photos in it: only after both partners agreed. Off until then. */
    var readsChat: Boolean
        @Synchronized get() = vault.read(READS_CHAT) == "1"
        @Synchronized set(value) = vault.write(READS_CHAT, if (value) "1" else "0")

    /** "Forget everything": what she learned about you, the words you taught her, your ratings and your nicknames. */
    @Synchronized
    fun forgetEverything() {
        chatWatch.clear()
        memory.wipe()
        for (key in listOf(RATINGS, NICK_YOU, NICK_PARTNER)) vault.delete(key)
    }

    private fun keep(key: String, value: String?) = if (value == null) vault.delete(key) else vault.write(key, value)

    companion object {
        const val MEMORY = "pet_memory"
        /** Liked and disliked lines (step 4). Forgotten with everything else. */
        const val RATINGS = "pet_ratings"
        const val NICK_YOU = "pet_nick_you"
        const val NICK_PARTNER = "pet_nick_partner"
        const val VIEW_3D = "pet_view_3d"
        const val NOTICES_CHAT = "pet_notices_chat"
        const val READS_CHAT = "pet_reads_chat"
        /** Every key the pet writes. */
        val KEYS = setOf(MEMORY, RATINGS, NICK_YOU, NICK_PARTNER, VIEW_3D, NOTICES_CHAT, READS_CHAT)

        /** Trimmed, no control characters, at most 20 characters; blank means none. */
        fun nickname(text: String?): String? = PetLogic.cleanName(text)
    }
}

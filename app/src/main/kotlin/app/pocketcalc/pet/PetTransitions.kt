package app.pocketcalc.pet

/** Transitions while the screen is visible. A refresh alone must never replay a cue. */
internal class PetTransitions {
    private var hungry: Boolean? = null
    private var tired: Boolean? = null
    private var online: Boolean? = null
    private var lastSocial: Long? = null

    fun update(hunger: Int, energy: Int, hour: Int, partnerOnline: Boolean, social: Boolean, now: Long): PetCue? {
        val low = energy <= 20 || hour in 0..5
        val empty = hunger >= 75
        val result = when {
            tired == false && low -> PetCue.SLEEPY
            hungry == false && empty && !low -> PetCue.HUNGRY
            social && !low && online == false && partnerOnline -> social(PetCue.PARTNER_CAME_ONLINE, now)
            else -> null
        }
        hungry = empty
        tired = low
        online = partnerOnline
        return result
    }

    fun social(cue: PetCue, now: Long): PetCue? {
        if (lastSocial?.let { now - it < 120_000L } == true) return null
        lastSocial = now
        return cue
    }
}

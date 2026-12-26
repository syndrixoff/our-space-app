package app.pocketcalc.pet

/**
 * Every soft part of the bunny in one place: how stiff its spring is, how damped, and how far it may go. Each is a
 * mass-spring-damper with unit mass, so stiffness and damping are per unit of mass. The debug lab's sliders change
 * stiffness and damping live; the limits stay fixed so nothing can fly off or stretch badly.
 */
object BunnyTuning {
    /** One soft part. Its limits are in its own units: degrees, or for squash a fraction of her height. */
    class Spring(val name: String, var stiffness: Float, var damping: Float, val min: Float, val max: Float) {
        val defaultStiffness = stiffness
        val defaultDamping = damping
    }

    /** Ears: how far each tip falls outward, in degrees. Light and floppy, so they lag and wobble. */
    val ears = Spring("Ears", stiffness = 170f, damping = 7.5f, min = -50f, max = 75f)
    /** Tail: degrees around where it joins the body. */
    val tail = Spring("Tail", stiffness = 140f, damping = 6f, min = -40f, max = 40f)
    /** Scarf: degrees it swings around the neck. Heavier and slower than the ears. */
    val scarf = Spring("Scarf", stiffness = 70f, damping = 5f, min = -26f, max = 26f)
    /** Body squash: + is taller and thinner, - is squashed. Jelly-like, a little bouncy. */
    val squash = Spring("Squash", stiffness = 260f, damping = 11f, min = -0.22f, max = 0.2f)
    /** Head lean: degrees around the neck. */
    val head = Spring("Head lean", stiffness = 120f, damping = 12f, min = -24f, max = 24f)
    /** Body sway: degrees the whole body leans over her feet, on top of what she's acting. */
    val sway = Spring("Body sway", stiffness = 90f, damping = 9f, min = -14f, max = 14f)
    /** Neck: how far the head sinks onto the body (SVG units, + down) and bobs back, a beat after the body moves. */
    val neck = Spring("Neck", stiffness = 300f, damping = 13f, min = -14f, max = 22f)

    val all = listOf(ears, tail, scarf, squash, head, sway, neck)

    /**
     * Gravity, SVG units/s². Her planned hops never fall faster than this, so they play as planned; but a jump cut
     * short in the air no longer snaps to the ground: she falls, and lands with a squash.
     */
    const val GRAVITY = 6_500f

    /**
     * Past this share of its range a part meets a cushion that stiffens toward the limit, so it slows into the stop
     * instead of hitting a wall; the hard limit stays behind it.
     */
    const val CUSHION_FROM = 0.75f
    const val CUSHION_STIFFNESS = 8f

    // How strongly her own movement drives each part, per unit of her acceleration (SVG units/s² up or sideways, or
    // degrees/s² of lean). This is what makes the ears lag on a jump, the body squash on landing and the scarf swing.
    // A take-off changes her speed by about 1000 units/s in an instant: with 0.4, the ears swing about 25°.
    const val EARS_FROM_LIFT = 0.4f
    const val EARS_FROM_TURN = 2f
    const val EARS_FROM_SHIFT = 0.5f
    const val TAIL_FROM_LIFT = 0.22f
    const val TAIL_FROM_TURN = 0.8f
    const val SCARF_FROM_SHIFT = 1f
    const val SCARF_FROM_TURN = 0.6f
    const val SQUASH_FROM_LIFT = 0.0015f
    const val HEAD_FROM_TURN = 1f
    const val HEAD_FROM_SHIFT = 0.5f
    const val SWAY_FROM_SHIFT = 0.4f
    /** The head sinks as the body pushes up (take-off, landing) and floats as it falls. Units of drop per unit/s². */
    const val NECK_FROM_LIFT = 0.15f
    /** The ears ride on the head, so its nods and leans move them too. */
    const val EARS_FROM_NECK = 1.2f
    const val EARS_FROM_HEAD = 0.9f

    // Air on the floppy parts, per unit of her speed (SVG units/s): rising, the ears trail down; falling, they stream
    // up; moving sideways, ears, tail and scarf trail behind.
    const val EARS_DRAG = 3f
    const val EARS_DRAG_X = 1.6f
    const val TAIL_DRAG = 1.2f
    const val SCARF_DRAG_X = 0.9f
    /** Her speed may change by at most this much in one step (units/s, or degrees/s for lean): a jump's take-off
     *  gets through, a broken plan can't kick anything hard. */
    const val MAX_KICK = 1_500f
    const val MAX_TURN_KICK = 600f

    // Touch. Impulses change a part's speed at once; pulls set where it settles while a finger is on her.
    /** A poke pushes her in: this much squash speed. */
    const val POKE_SQUASH = 1.6f
    /** ...and leans her away from the finger, degrees/s. */
    const val POKE_SWAY = 55f
    /** A slow stroke pulls her toward the finger: lean at most this many degrees, head a little more. */
    const val STROKE_LEAN = 9f
    const val STROKE_HEAD_LEAN = 12f
    /** Faster than this (SVG units/s) a stroke is a swipe: she wobbles instead of leaning. */
    const val SWIPE_SPEED = 2_200f
    /** Wobble per unit of swipe speed. */
    const val SWIPE_WOBBLE = 0.035f
    /** An ear flick, degrees/s. */
    const val EAR_FLICK = 520f
}

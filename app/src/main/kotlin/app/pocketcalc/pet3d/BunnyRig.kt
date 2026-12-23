package app.pocketcalc.pet3d

import app.pocketcalc.pet.BunnyPose
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 4 x 4 matrices, column-major as OpenGL wants them. Plain numbers, so they're tested off the phone. */
internal object Mat4 {
    fun identity(out: FloatArray): FloatArray {
        out.fill(0f)
        out[0] = 1f; out[5] = 1f; out[10] = 1f; out[15] = 1f
        return out
    }

    /** out = a × b (out may not be a or b). */
    fun multiply(out: FloatArray, a: FloatArray, b: FloatArray): FloatArray {
        for (c in 0 until 4) for (r in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = s
        }
        return out
    }

    fun translation(out: FloatArray, x: Float, y: Float, z: Float): FloatArray {
        identity(out)
        out[12] = x; out[13] = y; out[14] = z
        return out
    }

    fun scaling(out: FloatArray, x: Float, y: Float, z: Float): FloatArray {
        identity(out)
        out[0] = x; out[5] = y; out[10] = z
        return out
    }

    /** A turn of [degrees] about the X (0), Y (1) or Z (2) axis, counter-clockwise looking down the axis. */
    fun rotation(out: FloatArray, axis: Int, degrees: Float): FloatArray {
        identity(out)
        val a = Math.toRadians(degrees.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        when (axis) {
            0 -> { out[5] = c; out[6] = s; out[9] = -s; out[10] = c }
            1 -> { out[0] = c; out[2] = -s; out[8] = s; out[10] = c }
            else -> { out[0] = c; out[1] = s; out[4] = -s; out[5] = c }
        }
        return out
    }

    /** Translation × rotation (quaternion x y z w) × scale. */
    fun trs(out: FloatArray, t: FloatArray, q: FloatArray, s: FloatArray): FloatArray {
        val (x, y, z, w) = q
        out[0] = (1 - 2 * (y * y + z * z)) * s[0]; out[1] = 2 * (x * y + z * w) * s[0]; out[2] = 2 * (x * z - y * w) * s[0]; out[3] = 0f
        out[4] = 2 * (x * y - z * w) * s[1]; out[5] = (1 - 2 * (x * x + z * z)) * s[1]; out[6] = 2 * (y * z + x * w) * s[1]; out[7] = 0f
        out[8] = 2 * (x * z + y * w) * s[2]; out[9] = 2 * (y * z - x * w) * s[2]; out[10] = (1 - 2 * (x * x + y * y)) * s[2]; out[11] = 0f
        out[12] = t[0]; out[13] = t[1]; out[14] = t[2]; out[15] = 1f
        return out
    }

    /** Where [m] takes the point (x, y, z): x, y, z and w, before dividing by w. */
    fun apply(m: FloatArray, x: Float, y: Float, z: Float): FloatArray = floatArrayOf(
        m[0] * x + m[4] * y + m[8] * z + m[12],
        m[1] * x + m[5] * y + m[9] * z + m[13],
        m[2] * x + m[6] * y + m[10] * z + m[14],
        m[3] * x + m[7] * y + m[11] * z + m[15],
    )
}

/** The numbers of a [BunnyPose] the 3D bunny moves by, copied so another thread can draw them. */
class Pose3D {
    var lift = 0f; var shiftX = 0f; var tilt = 0f; var flip = 0f; var spin = 0f
    var squashX = 1f; var squashY = 1f; var inhale = 0f
    var headTilt = 0f; var headNod = 0f; var headX = 0f; var headBob = 0f; var gazeX = 0f; var gazeY = 0f
    var armLeft = 0f; var armRight = 0f; var armUpLeft = 0f; var armUpRight = 0f; var armsBehind = 0f
    var earLeft = 0f; var earRight = 0f; var tail = 0f; var scarf = 0f; var lookX = 0f; var lookY = 0f
    var timeMs = 0L
    /** An extra turn of her whole body, degrees: for looking her over from every side (the Bunny lab). */
    var turn = 0f

    fun copy(p: BunnyPose) {
        lift = p.lift; shiftX = p.shiftX; tilt = p.tilt; flip = p.flip; spin = p.spin
        squashX = p.squashX; squashY = p.squashY; inhale = p.inhale
        headTilt = p.headTilt; headNod = p.headNod; headX = p.headX; headBob = p.headBob; gazeX = p.gazeX; gazeY = p.gazeY
        armLeft = p.armLeft; armRight = p.armRight; armUpLeft = p.armUpLeft; armUpRight = p.armUpRight; armsBehind = p.armsBehind
        earLeft = p.earLeft; earRight = p.earRight; tail = p.tail; scarf = p.scarf; lookX = p.lookX; lookY = p.lookY
        timeMs = p.timeMs
    }

    fun copy(p: Pose3D) {
        lift = p.lift; shiftX = p.shiftX; tilt = p.tilt; flip = p.flip; spin = p.spin
        squashX = p.squashX; squashY = p.squashY; inhale = p.inhale
        headTilt = p.headTilt; headNod = p.headNod; headX = p.headX; headBob = p.headBob; gazeX = p.gazeX; gazeY = p.gazeY
        armLeft = p.armLeft; armRight = p.armRight; armUpLeft = p.armUpLeft; armUpRight = p.armUpRight; armsBehind = p.armsBehind
        earLeft = p.earLeft; earRight = p.earRight; tail = p.tail; scarf = p.scarf; lookX = p.lookX; lookY = p.lookY
        timeMs = p.timeMs
        turn = p.turn
    }
}

/**
 * Mochi's 3D parts moved by her pose. The 2D rig's numbers (art units, degrees on the screen) are turned into the
 * model's (1 unit = 900 art units, Y up, Z towards us), so the same springs and acts move her; and because she's
 * really 3D now, she also turns: round when she spins, a little towards whatever she looks at, her head after her
 * eyes. Each part turns about its own pivot, as in the 2D rig.
 */
class BunnyRig(val model: GlbModel) {
    /** Each node's model-to-world matrix, after [pose]. */
    val world = Array(model.nodes.size) { FloatArray(16) }
    /** The shadow's matrix: under her, shrinking as she leaves the ground. */
    val shadow = FloatArray(16)

    private val body = model.index("body")
    private val head = model.index("head")
    private val earLeft = model.index("ear_left")
    private val earRight = model.index("ear_right")
    private val armLeft = model.index("arm_left")
    private val armRight = model.index("arm_right")
    private val tail = model.index("tail")
    private val scarf = model.index("scarf")
    private val rest = Array(model.nodes.size) { i -> model.nodes[i].let { Mat4.trs(FloatArray(16), it.translation, it.rotation, it.scale) } }

    private val a = FloatArray(16)
    private val b = FloatArray(16)
    private val c = FloatArray(16)
    private val local = FloatArray(16)
    private val delta = FloatArray(16)

    fun pose(p: Pose3D) {
        val t = p.timeMs.toFloat()
        // The whole of her: lifted and shifted, flipped about her middle, leaning over her feet, squashed, turned.
        Mat4.rotation(a, 0, VIEW_PITCH)
        Mat4.multiply(b, a, Mat4.translation(c, p.shiftX / ART, p.lift / ART, 0f))
        Mat4.multiply(a, b, Mat4.translation(c, 0f, FLIP_PIVOT, 0f))
        Mat4.multiply(b, a, Mat4.rotation(c, 2, -p.flip))
        Mat4.multiply(a, b, Mat4.translation(c, 0f, -FLIP_PIVOT, 0f))
        Mat4.multiply(b, a, Mat4.rotation(c, 2, -p.tilt))
        val sx = p.squashX * (1f - p.inhale * 0.006f)
        val sy = p.squashY * (1f + p.inhale * 0.016f)
        Mat4.multiply(a, b, Mat4.scaling(c, sx, sy, sx))
        val yaw = p.spin * 360f + p.lookX * 10f + sin(t / 2300f) * 3f + p.turn
        Mat4.multiply(b, a, Mat4.rotation(c, 1, yaw))
        val root = b.copyOf()

        // The shadow stays on the ground, follows her sideways and shrinks as she jumps.
        val shrink = (1f - p.lift / 260f).coerceIn(0.55f, 1f)
        Mat4.rotation(a, 0, VIEW_PITCH)
        Mat4.multiply(c, a, Mat4.translation(local, p.shiftX / ART, 0f, 0f))
        Mat4.multiply(shadow, c, Mat4.scaling(local, shrink, 1f, shrink))

        for (i in model.roots) place(i, root, p, t, isRoot = true)
    }

    private fun place(i: Int, parent: FloatArray, p: Pose3D, t: Float, isRoot: Boolean) {
        motion(i, p, t)
        // Moved about the pivot (the node's origin, where its rest translation puts it), then its rest turn.
        val r = rest[i]
        Mat4.translation(a, r[12], r[13], r[14])
        Mat4.multiply(b, a, delta)
        val restTurn = r.copyOf().also { it[12] = 0f; it[13] = 0f; it[14] = 0f }
        Mat4.multiply(local, b, restTurn)
        if (isRoot) Mat4.multiply(world[i], parent, local) else Mat4.multiply(world[i], parent, local)
        val mine = world[i].copyOf()
        for (child in model.nodes[i].children) place(child, mine, p, t, isRoot = false)
    }

    /** This part's own move, about its pivot, in its parent's frame. */
    private fun motion(i: Int, p: Pose3D, t: Float) {
        Mat4.identity(delta)
        when (i) {
            head -> {
                // As the 2D head: a shift and a lean, plus a real turn after the eyes.
                Mat4.translation(a, (p.headX + p.gazeX * 4f) / ART, -(p.headNod + p.headBob * 3.5f + p.gazeY * 2f) / ART, 0f)
                Mat4.multiply(b, a, Mat4.rotation(c, 2, -(p.headTilt + p.gazeX * 2.5f + sin(t / 1900f) * 1.2f)))
                Mat4.multiply(a, b, Mat4.rotation(c, 1, p.gazeX * 16f))
                Mat4.multiply(delta, a, Mat4.rotation(c, 0, p.gazeY * 8f))
            }
            earLeft -> Mat4.rotation(delta, 2, p.earLeft)
            earRight -> Mat4.rotation(delta, 2, -p.earRight)
            armLeft -> arm(p.armLeft, p.armUpLeft, 1f, p.armsBehind)
            armRight -> arm(-p.armRight, p.armUpRight, -1f, p.armsBehind)
            tail -> {
                Mat4.rotation(a, 2, -p.tail)
                Mat4.multiply(delta, a, Mat4.rotation(c, 1, p.tail * 0.6f))
            }
            scarf -> Mat4.rotation(delta, 2, -p.scarf)
        }
    }

    /** An arm swinging from its shoulder; [up] lifts the paw to her face (forward too, now there's a forward). */
    private fun arm(angle: Float, up: Float, inward: Float, behind: Float) {
        Mat4.translation(a, inward * 14f * up / ART, 245f * up / ART, 0.07f * up - 0.22f * behind)
        Mat4.multiply(delta, a, Mat4.rotation(c, 2, -(angle - inward * 18f * up)))
    }

    companion object {
        /** Art units per model unit. */
        const val ART = 900f
        /** Where the 2D rig flips her: art y 520, as model height. */
        private const val FLIP_PIVOT = (835f - 520f) / ART
        /** We look at her a little from above, so the floor under her feet shows. */
        const val VIEW_PITCH = 5f
    }
}

/**
 * The camera: looking at her from in front, at [DISTANCE] model units, with a projection made so that anything at her
 * depth lands exactly where the 2D bunny's art would (ground at ([groundX], [groundY]) px, [height] px per model
 * unit), so the touch areas still fit; nearer things (her feet) come out a little bigger, as they should.
 */
internal object Camera {
    const val DISTANCE = 4.5f
    private const val TARGET = 0.45f

    fun viewProjection(out: FloatArray, width: Float, height: Float, groundX: Float, groundY: Float, scale: Float) {
        val f = scale * DISTANCE
        val cx = groundX
        val cy = groundY - TARGET * scale
        val near = DISTANCE - 1.5f
        val far = DISTANCE + 1.5f
        val proj = FloatArray(16)
        proj[0] = 2f * f / width
        proj[5] = 2f * f / height
        proj[8] = -(2f * cx / width - 1f)
        proj[9] = -(1f - 2f * cy / height)
        proj[10] = -(far + near) / (far - near)
        proj[11] = -1f
        proj[14] = -2f * far * near / (far - near)
        val view = Mat4.translation(FloatArray(16), 0f, -TARGET, -DISTANCE)
        Mat4.multiply(out, proj, view)
    }

    /** The light, from above, our left and in front, as in the 2D art. */
    val LIGHT: FloatArray = floatArrayOf(-0.45f, 0.65f, 0.62f).let { v ->
        val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        floatArrayOf(v[0] / l, v[1] / l, v[2] / l)
    }
}

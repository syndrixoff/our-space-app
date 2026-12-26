package app.pocketcalc.pet3d

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Mochi's bones, by their node names in mochi.glb, parents first. ".L" is her left: our right, +X in the scene.
 * The scene is glTF's: +Y up, she faces +Z (toward the camera).
 */
enum class MochiBone(val node: String, val parent: MochiBone?) {
    ROOT("root", null), HIPS("hips", ROOT), CHEST("chest", HIPS), HEAD("head", CHEST),
    EAR1_R("ear1.R", HEAD), EAR2_R("ear2.R", EAR1_R), EAR3_R("ear3.R", EAR2_R),
    EAR1_L("ear1.L", HEAD), EAR2_L("ear2.L", EAR1_L), EAR3_L("ear3.L", EAR2_L), EAR4_L("ear4.L", EAR3_L),
    ARM_R("arm.R", CHEST), ARM_L("arm.L", CHEST), SCARF1("scarf1", CHEST), SCARF2("scarf2", SCARF1),
    LEG_R("leg.R", HIPS), LEG_L("leg.L", HIPS), TAIL("tail", HIPS);

    companion object {
        val COUNT = entries.size
    }
}

/** Her face shapes, by their names on Mochi_Face. ".L" is her left eye (our right). */
enum class MochiShape(val target: String) {
    BLINK_L("blink.L"), BLINK_R("blink.R"), HAPPY_L("happy.L"), HAPPY_R("happy.R"), MOUTH_OPEN("mouth_open"),
    MOUTH_CLOSED("mouth_closed"), SAD("sad"), SLEEPY("sleepy"), SURPRISED("surprised");

    companion object {
        val COUNT = entries.size
    }
}

/**
 * Small 3D maths for the rig, plain numbers so it's tested off the phone. Matrices are 4 x 4 column-major (as Filament
 * keeps them); 3 x 3 rotations are column-major too. Nothing here allocates.
 */
internal object Rig {
    /** A rotation of [radians] about the unit axis ([x], [y], [z]), into [out] (3 x 3). */
    fun axisAngle(out: FloatArray, x: Float, y: Float, z: Float, radians: Float): FloatArray {
        val c = cos(radians)
        val s = sin(radians)
        val t = 1f - c
        out[0] = t * x * x + c; out[1] = t * x * y + s * z; out[2] = t * x * z - s * y
        out[3] = t * x * y - s * z; out[4] = t * y * y + c; out[5] = t * y * z + s * x
        out[6] = t * x * z + s * y; out[7] = t * y * z - s * x; out[8] = t * z * z + c
        return out
    }

    /** The rotation by a rotation vector (axis × angle, radians): small turns stack sensibly this way. */
    fun rotationVector(out: FloatArray, x: Float, y: Float, z: Float): FloatArray {
        val angle = sqrt(x * x + y * y + z * z)
        if (angle < 1e-7f) return identity3(out)
        return axisAngle(out, x / angle, y / angle, z / angle, angle)
    }

    fun identity3(out: FloatArray): FloatArray {
        out.fill(0f)
        out[0] = 1f; out[4] = 1f; out[8] = 1f
        return out
    }

    /** out = a × b, 3 x 3 (out may not be a or b). */
    fun mul3(out: FloatArray, a: FloatArray, b: FloatArray): FloatArray {
        for (c in 0 until 3) for (r in 0 until 3) {
            out[c * 3 + r] = a[r] * b[c * 3] + a[3 + r] * b[c * 3 + 1] + a[6 + r] * b[c * 3 + 2]
        }
        return out
    }

    /** The rotation part of a 4 x 4 transform, with any scale divided out. */
    fun rotationOf(out: FloatArray, m: FloatArray): FloatArray {
        for (c in 0 until 3) {
            val x = m[c * 4]
            val y = m[c * 4 + 1]
            val z = m[c * 4 + 2]
            val n = sqrt(x * x + y * y + z * z).takeIf { it > 1e-8f } ?: 1f
            out[c * 3] = x / n; out[c * 3 + 1] = y / n; out[c * 3 + 2] = z / n
        }
        return out
    }

    /** [v] (3) turned by the 3 x 3 [m], into [out] (may be [v]). */
    fun turn(out: FloatArray, m: FloatArray, v: FloatArray): FloatArray {
        val x = v[0]
        val y = v[1]
        val z = v[2]
        out[0] = m[0] * x + m[3] * y + m[6] * z
        out[1] = m[1] * x + m[4] * y + m[7] * z
        out[2] = m[2] * x + m[5] * y + m[8] * z
        return out
    }

    /** [v] turned by the inverse (transpose) of the rotation [m]. */
    fun unturn(out: FloatArray, m: FloatArray, v: FloatArray): FloatArray {
        val x = v[0]
        val y = v[1]
        val z = v[2]
        out[0] = m[0] * x + m[1] * y + m[2] * z
        out[1] = m[3] * x + m[4] * y + m[5] * z
        out[2] = m[6] * x + m[7] * y + m[8] * z
        return out
    }

    /**
     * Changes a bone's [local] transform (4 x 4, in place) so that, in the scene, the bone is also put through the
     * linear map [change] (3 x 3, scene axes) about its own origin. [world] is the bone's transform in the scene before
     * the change. Works because world × D = change × world when D = R⁻¹ × change × R, R being the bone's rotation.
     */
    fun applyInScene(local: FloatArray, world: FloatArray, change: FloatArray, scratch: FloatArray) {
        val r = rotationOf(scratch, world)                          // 0..8
        // d = rᵀ × change × r, built in scratch 9..17 (change × r) and 18..26 (d).
        for (c in 0 until 3) for (row in 0 until 3) {
            scratch[9 + c * 3 + row] = change[row] * r[c * 3] + change[3 + row] * r[c * 3 + 1] + change[6 + row] * r[c * 3 + 2]
        }
        for (c in 0 until 3) for (row in 0 until 3) {
            scratch[18 + c * 3 + row] = r[row * 3] * scratch[9 + c * 3] + r[row * 3 + 1] * scratch[9 + c * 3 + 1] + r[row * 3 + 2] * scratch[9 + c * 3 + 2]
        }
        // local = local × D: only the upper 3 x 3 changes (D has no translation).
        for (row in 0 until 3) {
            val a = local[row]
            val b = local[4 + row]
            val e = local[8 + row]
            for (c in 0 until 3) {
                scratch[27 + c * 3 + row] = a * scratch[18 + c * 3] + b * scratch[18 + c * 3 + 1] + e * scratch[18 + c * 3 + 2]
            }
        }
        for (c in 0 until 3) for (row in 0 until 3) local[c * 4 + row] = scratch[27 + c * 3 + row]
    }

    /** How much scratch [applyInScene] needs. */
    const val SCRATCH = 36

    fun isIdentity3(m: FloatArray): Boolean =
        abs(m[0] - 1f) < 1e-6f && abs(m[4] - 1f) < 1e-6f && abs(m[8] - 1f) < 1e-6f &&
            abs(m[1]) < 1e-6f && abs(m[2]) < 1e-6f && abs(m[3]) < 1e-6f && abs(m[5]) < 1e-6f && abs(m[6]) < 1e-6f && abs(m[7]) < 1e-6f
}

package app.pocketcalc.pet

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.sin

/**
 * The bunny's faces: which eyes, brows and mouth to draw from the artwork, how strongly the cheeks
 * glow, and whether the eyes blink (closed or heart eyes don't).
 */
enum class BunnyFace(val eyes: List<String>, val brows: String?, val mouth: String, val blush: Float = 1f, val blinks: Boolean = true) {
    HAPPY(listOf("eyes"), "brows", "mouth"),
    EXCITED(listOf("eyes", "eyes_excited"), "brows", "mouth_excited", blush = 1.2f),
    LOVING(listOf("eyes_loving"), null, "mouth", blush = 1.5f, blinks = false),
    PLAYFUL(listOf("eyes_playful"), "brows", "mouth_playful"),
    SHY(listOf("eyes_shy"), "brows", "mouth_shy", blush = 2f),
    CALM(listOf("eyes_calm"), "brows", "mouth_calm", blinks = false),
    SLEEPY(listOf("eyes_sleepy"), null, "mouth_sleepy", blush = 0.8f, blinks = false),
    HUNGRY(listOf("eyes_hungry"), "brows", "mouth_hungry"),
    SAD(listOf("eyes_sad"), "brows_sad", "mouth_sad", blush = 0.6f),
    WORRIED(listOf("eyes"), "brows_worried", "mouth_worried", blush = 0.7f),
    SURPRISED(listOf("eyes_surprised"), "brows_surprised", "mouth_surprised"),
    EATING(listOf("eyes_eating"), "brows", "mouth_chew_open", blinks = false);

    companion object {
        fun of(mood: Mood): BunnyFace = when (mood) {
            Mood.HAPPY -> HAPPY
            Mood.EXCITED -> EXCITED
            Mood.LOVING -> LOVING
            Mood.PLAYFUL -> PLAYFUL
            Mood.SHY -> SHY
            Mood.CALM -> CALM
            Mood.SLEEPY -> SLEEPY
            Mood.HUNGRY -> HUNGRY
            Mood.SAD -> SAD
            Mood.WORRIED -> WORRIED
        }
    }
}

/** Where a touch landed on the bunny, so each part can react its own way. */
enum class BunnyPart { EAR_LEFT, EAR_RIGHT, HEAD, BELLY, FEET, NONE }

/**
 * The bunny from the artist's SVGs, each group drawn as its own layer and moved live by a [BunnyPose] (from
 * BunnyMotion): the body leans, squashes and turns over its feet; the head nods and leans on its neck, a beat behind
 * the breath; each ear, the tail and the scarf swing on their own pivots; the arms swing from the shoulders and can
 * reach up to her face; the eyes follow and blink; faces cross-fade instead of popping. Nothing is allocated while
 * drawing.
 */
class Bunny private constructor(private val art: SvgArt) {
    private var face = BunnyFace.HAPPY
    private var previousFace = BunnyFace.HAPPY
    private var faceChangedAt = 0L

    // Every layer, looked up once.
    private val shadow = art["shadow"]
    private val tail = art["tail"]
    private val earLeft = art["ear_left"]
    private val earRight = art["ear_right"]
    private val body = art["body"]
    private val feet = art["feet"]
    private val scarf = art["scarf"]
    private val armLeft = art["arm_left"]
    private val armRight = art["arm_right"]
    private val head = art["head"]
    private val cheeks = art["cheeks"]
    private val nose = art["nose"]
    private val chewClosed = art["mouth_chew_closed"]
    private val faceParts = BunnyFace.entries.associateWith { f ->
        Triple(f.eyes.map { art[it] }, f.brows?.let { art[it] }, art[f.mouth])
    }

    /** The head's outline: its largest shape. The blush is clipped to it. */
    private val headOutline = head.maxBy { it.path.getBounds().let { b -> b.width * b.height } }.path

    /** Which part of the bunny is under [point], drawn as by [draw] with the same [ground] and [height]. */
    fun hit(point: Offset, ground: Offset, height: Float): BunnyPart {
        val s = height / 900f
        val x = (point.x - ground.x) / s + 400f
        val y = (point.y - ground.y) / s + 835f
        return when {
            y < 40f || y > 880f || x < 140f || x > 690f -> BunnyPart.NONE
            y < 290f -> if (x < 400f) BunnyPart.EAR_LEFT else BunnyPart.EAR_RIGHT
            y < 590f -> BunnyPart.HEAD
            y < 770f -> if (x in 240f..620f) BunnyPart.BELLY else BunnyPart.NONE
            else -> if (x in 230f..570f) BunnyPart.FEET else BunnyPart.NONE
        }
    }

    /** Draws [pose] with the ground under the feet at [ground]; [height] is the bunny's height on screen in pixels. */
    fun draw(scope: DrawScope, pose: BunnyPose, ground: Offset, height: Float) {
        val now = pose.timeMs
        track(pose)
        val s = height / 900f
        with(scope) {
            withTransform({
                translate(ground.x - 400f * s, ground.y - 835f * s)
                scale(s, s, pivot = Offset.Zero)
            }) {
                // The shadow stays on the ground and shrinks as she jumps.
                val shrink = (1f - pose.lift / 260f).coerceIn(0.55f, 1f)
                scale(shrink * pose.spinX.coerceAtLeast(0.6f), shrink, pivot = Offset(400f, 835f)) { drawSvg(shadow) }

                withTransform({
                    translate(pose.shiftX, -pose.lift)
                    rotate(pose.flip, pivot = Offset(400f, 520f))
                    rotate(pose.tilt, pivot = Offset(400f, 835f))
                    scale(pose.squashX * (1f - pose.inhale * 0.006f) * pose.spinX, pose.squashY * (1f + pose.inhale * 0.016f), pivot = Offset(400f, 835f))
                }) {
                    rotate(pose.tail, pivot = Offset(530f, 762f)) { drawSvg(tail) }
                    head(pose) {
                        rotate(-pose.earLeft, pivot = Offset(322f, 262f)) { drawSvg(earLeft) }
                        rotate(pose.earRight, pivot = Offset(478f, 262f)) { drawSvg(earRight) }
                    }
                    // Hands behind her back: the arms go behind the body.
                    val behind = pose.armsBehind > 0.5f
                    if (behind) arms(pose)
                    drawSvg(body)
                    drawSvg(feet)
                    rotate(pose.scarf, pivot = Offset(400f, 600f)) { drawSvg(scarf) }
                    head(pose) {
                        drawSvg(head)
                        val glow = (pose.blush * face.blush).coerceIn(0f, 2.2f)
                        // A stronger glow grows the cheeks, but never past the face: they're clipped to the head.
                        clipPath(headOutline) {
                            scale(1f + (glow - 1f).coerceAtLeast(0f) * 0.25f, pivot = Offset(400f, 506f)) {
                                drawSvg(cheeks, alpha = glow.coerceAtMost(1f))
                            }
                        }
                        // A new face arrives behind a quick blink: the old eyes close, the new ones open.
                        // (Cross-fading two pairs of eyes would leave both half see-through for a moment.)
                        // Brows and mouth simply fade across.
                        val change = ((now - faceChangedAt) / FADE_MS).coerceIn(0f, 1f)
                        if (change < 0.5f) eyes(previousFace, pose, change * 2f) else eyes(face, pose, (1f - change) * 2f)
                        if (change < 1f) features(previousFace, pose, 1f - change)
                        features(face, pose, change)
                        translate(pose.lookX * 3f, pose.lookY * 2f) { drawSvg(nose) }
                    }
                    // Otherwise arms last: at rest they're clear of the head, and raised they go in front of her face.
                    if (!behind) arms(pose)
                }
            }
        }
    }

    /** Notes a change of face, so the new one can arrive behind a quick blink. */
    private fun track(pose: BunnyPose) {
        if (pose.face != face) {
            previousFace = face
            face = pose.face
            faceChangedAt = pose.timeMs
        }
    }

    /**
     * Only her face, in the art's coordinates and without the head's own motion: cheeks, eyes, brows and mouth, as
     * [draw] does them (blinks, glances, a new face arriving behind a blink, the mouth opening). The 3D bunny wears
     * this as a texture on the front of her head.
     */
    fun drawFace(scope: DrawScope, pose: BunnyPose) {
        val now = pose.timeMs
        track(pose)
        with(scope) {
            val glow = (pose.blush * face.blush).coerceIn(0f, 2.2f)
            scale(1f + (glow - 1f).coerceAtLeast(0f) * 0.25f, pivot = Offset(400f, 506f)) { drawSvg(cheeks, alpha = glow.coerceAtMost(1f)) }
            val change = ((now - faceChangedAt) / FADE_MS).coerceIn(0f, 1f)
            if (change < 0.5f) eyes(previousFace, pose, change * 2f) else eyes(face, pose, (1f - change) * 2f)
            if (change < 1f) features(previousFace, pose, 1f - change)
            features(face, pose, change)
        }
    }

    /** What [drawFace] would draw now, as numbers: when they change, the face needs drawing again. */
    fun faceKey(pose: BunnyPose): Long {
        track(pose)
        val change = ((pose.timeMs - faceChangedAt) / FADE_MS).coerceIn(0f, 1f)
        var key = face.ordinal.toLong() * 31 + previousFace.ordinal
        fun mix(v: Float, steps: Float) {
            key = key * 131 + (v * steps).toInt()
        }
        mix(change, 20f)
        mix(pose.blink, 24f)
        mix(pose.lookX, 18f)
        mix(pose.lookY, 18f)
        mix(pose.mouthOpen, 24f)
        mix(pose.blush, 16f)
        if (face == BunnyFace.EATING) key = key * 3 + (pose.timeMs / 170) % 2
        return key
    }

    private fun DrawScope.arms(pose: BunnyPose) {
        arm(armLeft, pose.armLeft, pose.armUpLeft, 300f, 1f)
        arm(armRight, -pose.armRight, pose.armUpRight, 500f, -1f)
    }

    /** One arm swinging from its shoulder at ([shoulderX], 648); [up] lifts the paw toward her face. */
    private fun DrawScope.arm(shapes: List<SvgShape>, angle: Float, up: Float, shoulderX: Float, inward: Float) {
        translate(inward * 14f * up, -245f * up) {
            rotate(angle - inward * 18f * up, pivot = Offset(shoulderX, 648f)) { drawSvg(shapes) }
        }
    }

    /** The head's own motion: its nod, lean and sideways move, a bob a beat behind the breathing, turning after the eyes. */
    private inline fun DrawScope.head(pose: BunnyPose, draw: DrawScope.() -> Unit) {
        withTransform({
            translate(pose.headX + pose.gazeX * 4f, pose.headNod + pose.headBob * 3.5f + pose.gazeY * 2f)
            rotate(pose.headTilt + pose.gazeX * 2.5f + sin(pose.timeMs / 1900.0).toFloat() * 1.2f, pivot = Offset(400f, 575f))
        }) { draw() }
    }

    /** The eyes, following the look; [closing] (0 open … 1 shut) squeezes them for a blink or a face change. */
    private fun DrawScope.eyes(face: BunnyFace, pose: BunnyPose, closing: Float) {
        val blink = maxOf(if (face.blinks) pose.blink else 0f, closing)
        val eyes = faceParts.getValue(face).first
        translate(pose.lookX * 9f, pose.lookY * 7f) {
            scale(1f, 1f - blink * 0.92f, pivot = Offset(400f, 430f)) {
                for (i in eyes.indices) drawSvg(eyes[i])
            }
        }
    }

    /** Brows and mouth, at [alpha] while one face fades into the next. A yawn opens the mouth wide. */
    private fun DrawScope.features(face: BunnyFace, pose: BunnyPose, alpha: Float) {
        if (alpha <= 0.01f) return
        val parts = faceParts.getValue(face)
        parts.second?.let { translate(pose.lookX * 5f, pose.lookY * 4f) { drawSvg(it, alpha) } }
        // Chewing alternates two mouths.
        val mouth = if (face == BunnyFace.EATING && (pose.timeMs / 170) % 2 == 1L) chewClosed else parts.third
        translate(pose.lookX * 3f, pose.lookY * 2f) {
            scale(1f + pose.mouthOpen * 0.3f, 1f + pose.mouthOpen * 1.4f, pivot = Offset(400f, 500f)) { drawSvg(mouth, alpha) }
        }
    }

    companion object {
        private const val FADE_MS = 200f

        /** Reads the artwork from the app's assets: the bunny itself, then its extra faces. */
        fun load(context: Context): Bunny {
            fun asset(name: String) = context.assets.open("pet/$name").use { it.readBytes().decodeToString() }
            return Bunny(SvgArt.parse(asset("bunny.svg"), asset("bunny_faces.svg")))
        }
    }
}

package app.pocketcalc.pet

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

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

/** What the screen wants this frame. Lengths in SVG units (the canvas is 800 × 900). */
data class BunnyInput(
    val squashX: Float = 1f,
    val squashY: Float = 1f,
    val lift: Float = 0f,
    val tilt: Float = 0f,
    val lookX: Float = 0f,
    val lookY: Float = 0f,
    val blink: Float = 0f,
    val face: BunnyFace = BunnyFace.HAPPY,
    val blush: Float = 1f,
    val wave: Float = 0f,
    /** 0 = perky ears, 1 = drooping (sad, sleepy). */
    val droop: Float = 0f,
    /** Breathing and idle speed: below 1 is drowsy, above 1 is bouncy. */
    val energy: Float = 1f,
)

/**
 * The bunny from the artist's SVGs, rigged. Each group moves on its own: the body breathes and
 * squashes from the feet; the head bobs a beat behind; the ears are springs, so they swing when the
 * head moves, settle, droop when sad and twitch now and then; the scarf sways after the body; the
 * tail wiggles; the eyes follow the finger and blink. Faces cross-fade instead of popping.
 */
class Bunny private constructor(private val art: SvgArt) {
    private var lastMs = -1L
    private var breath = 0.0
    private var earLeft = Spring()
    private var earRight = Spring()
    private var scarf = Spring()
    private var lastTilt = 0f
    private var lastLift = 0f
    private var nextTwitch = 2_000L
    private var face = BunnyFace.HAPPY
    private var previousFace = BunnyFace.HAPPY
    private var faceChangedAt = 0L

    /** The head's outline: its largest shape. The blush is clipped to it. */
    private val headOutline = art["head"].maxBy { it.path.getBounds().let { b -> b.width * b.height } }.path

    /** A damped spring for parts that should lag and settle: ears and scarf. Angles in degrees. */
    private class Spring(var angle: Float = 0f, var velocity: Float = 0f) {
        fun step(target: Float, dt: Float, stiffness: Float = 110f, damping: Float = 9f) {
            velocity += (stiffness * (target - angle) - damping * velocity) * dt
            angle += velocity * dt
        }
    }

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

    /** A quick flick: the touched ear springs away, or both ears perk up. */
    fun flick(part: BunnyPart) {
        when (part) {
            BunnyPart.EAR_LEFT -> earLeft.velocity -= 560f
            BunnyPart.EAR_RIGHT -> earRight.velocity += 560f
            else -> {
                earLeft.velocity -= 150f
                earRight.velocity += 150f
            }
        }
    }

    /** Stroking sideways swishes the ears and scarf after the hand. */
    fun swish(dx: Float) {
        earLeft.velocity -= dx * 7f
        earRight.velocity -= dx * 7f
        scarf.velocity -= dx * 4f
    }

    /** Draws with the ground under the feet at [ground]; [height] is the bunny's height on screen in pixels. */
    fun draw(scope: DrawScope, nowMs: Long, input: BunnyInput, ground: Offset, height: Float) {
        val dt = if (lastMs < 0) 0.016f else ((nowMs - lastMs) / 1000f).coerceIn(0f, 0.05f)
        lastMs = nowMs
        if (input.face != face) {
            previousFace = face
            face = input.face
            faceChangedAt = nowMs
        }

        // Breathing: slower when drowsy, quicker when excited.
        breath += dt * 2 * PI / (2.6 / input.energy.coerceIn(0.5f, 2f))
        val inhale = sin(breath).toFloat()
        val headLag = sin(breath - 0.7).toFloat()

        // The ears and scarf feel how fast the body tilts and jumps, so they swing and settle.
        val tiltSpeed = if (dt > 0) (input.tilt - lastTilt) / dt else 0f
        val liftSpeed = if (dt > 0) (input.lift - lastLift) / dt else 0f
        lastTilt = input.tilt
        lastLift = input.lift
        if (nowMs > nextTwitch) {
            nextTwitch = nowMs + 2_000 + Random.nextLong(3_500)
            // A quick flick of one ear.
            if (Random.nextBoolean()) earLeft.velocity -= 260f else earRight.velocity += 260f
        }
        val droop = input.droop * 34f
        earLeft.velocity += (-tiltSpeed * 0.9f + liftSpeed * 0.18f) * dt * 10f
        earRight.velocity += (-tiltSpeed * 0.9f - liftSpeed * 0.18f) * dt * 10f
        earLeft.step(-droop + headLag * 1.5f, dt)
        earRight.step(droop - headLag * 1.5f, dt)
        scarf.velocity += -tiltSpeed * 0.6f * dt * 10f
        scarf.step(-input.tilt * 0.4f, dt, stiffness = 70f, damping = 7f)

        val s = height / 900f
        with(scope) {
            withTransform({
                translate(ground.x - 400f * s, ground.y - 835f * s)
                scale(s, s, pivot = Offset.Zero)
            }) {
                // The shadow stays on the ground and shrinks as the bunny jumps.
                val shadow = (1f - input.lift / 260f).coerceIn(0.55f, 1f)
                scale(shadow, shadow, pivot = Offset(400f, 835f)) { drawSvg(art["shadow"]) }

                withTransform({
                    translate(0f, -input.lift)
                    scale(input.squashX * (1f - inhale * 0.006f), input.squashY * (1f + inhale * 0.016f), pivot = Offset(400f, 835f))
                    rotate(input.tilt, pivot = Offset(400f, 700f))
                }) {
                    val tail = sin(nowMs / 160.0).toFloat() * 6f * input.energy.coerceIn(0.4f, 1.6f)
                    rotate(tail, pivot = Offset(530f, 762f)) { drawSvg(art["tail"]) }

                    head(input, headLag, nowMs) {
                        rotate(earLeft.angle, pivot = Offset(322f, 262f)) { drawSvg(art["ear_left"]) }
                        rotate(earRight.angle, pivot = Offset(478f, 262f)) { drawSvg(art["ear_right"]) }
                    }
                    drawSvg(art["body"])
                    drawSvg(art["feet"])
                    rotate(scarf.angle, pivot = Offset(400f, 600f)) { drawSvg(art["scarf"]) }
                    rotate(-inhale * 2f, pivot = Offset(300f, 648f)) { drawSvg(art["arm_left"]) }
                    rotate(inhale * 2f - input.wave, pivot = Offset(500f, 648f)) { drawSvg(art["arm_right"]) }
                    head(input, headLag, nowMs) {
                        drawSvg(art["head"])
                        val glow = (input.blush * face.blush).coerceIn(0f, 2.2f)
                        // A stronger glow grows the cheeks, but never past the face: they're clipped to the head.
                        clipPath(headOutline) {
                            scale(1f + (glow - 1f).coerceAtLeast(0f) * 0.25f, pivot = Offset(400f, 506f)) {
                                drawSvg(art["cheeks"], alpha = glow.coerceAtMost(1f))
                            }
                        }
                        // A new face arrives behind a quick blink: the old eyes close, the new ones open.
                        // (Cross-fading two pairs of eyes would leave both half see-through for a moment.)
                        // Brows and mouth simply fade across.
                        val change = ((nowMs - faceChangedAt) / FADE_MS).coerceIn(0f, 1f)
                        if (change < 0.5f) eyes(previousFace, input, change * 2f) else eyes(face, input, (1f - change) * 2f)
                        if (change < 1f) features(previousFace, input, nowMs, 1f - change)
                        features(face, input, nowMs, change)
                        translate(input.lookX * 3f, input.lookY * 2f) { drawSvg(art["nose"]) }
                    }
                }
            }
        }
    }

    /** The head's own motion: a bob a beat behind the breathing, and a nod with the body's tilt. */
    private inline fun DrawScope.head(input: BunnyInput, lag: Float, nowMs: Long, draw: DrawScope.() -> Unit) {
        withTransform({
            translate(input.lookX * 4f, lag * 3.5f + input.droop * 10f)
            rotate(input.tilt * 0.5f + input.lookX * 2.5f + sin(nowMs / 1900.0).toFloat() * 1.2f, pivot = Offset(400f, 575f))
        }) { draw() }
    }

    /** The eyes, following the look; [closing] (0 open … 1 shut) squeezes them for a blink or a face change. */
    private fun DrawScope.eyes(face: BunnyFace, input: BunnyInput, closing: Float) {
        val blink = maxOf(if (face.blinks) input.blink else 0f, closing)
        translate(input.lookX * 9f, input.lookY * 7f) {
            scale(1f, 1f - blink * 0.92f, pivot = Offset(400f, 430f)) {
                for (eyes in face.eyes) drawSvg(art[eyes])
            }
        }
    }

    /** Brows and mouth, at [alpha] while one face fades into the next. */
    private fun DrawScope.features(face: BunnyFace, input: BunnyInput, nowMs: Long, alpha: Float) {
        if (alpha <= 0.01f) return
        face.brows?.let { translate(input.lookX * 5f, input.lookY * 4f) { drawSvg(art[it], alpha) } }
        // Chewing alternates two mouths.
        val mouth = if (face == BunnyFace.EATING && (nowMs / 170) % 2 == 1L) "mouth_chew_closed" else face.mouth
        translate(input.lookX * 3f, input.lookY * 2f) { drawSvg(art[mouth], alpha) }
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

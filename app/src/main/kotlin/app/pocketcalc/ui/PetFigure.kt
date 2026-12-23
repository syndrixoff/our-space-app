package app.pocketcalc.ui

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.pocketcalc.pet.Bunny
import app.pocketcalc.pet.BunnyMotion
import app.pocketcalc.pet.BunnyPose
import app.pocketcalc.pet.Pose
import app.pocketcalc.pet.Species
import app.pocketcalc.pet.drawPet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The bunny's artwork, read once and shared by every screen that shows her outside her room. */
private object BunnyArt {
    @Volatile var loaded: Bunny? = null

    fun get(context: Context): Bunny? = loaded ?: synchronized(this) {
        loaded ?: runCatching { Bunny.load(context.applicationContext) }.getOrNull()?.also { loaded = it }
    }
}

/**
 * The pet, standing on the bottom of the space given, as tall as it. With a [motion] she is alive: it moves her every
 * frame while the screen shows (breathing, ears, any move played on it); without one she stands still, drawn once.
 * Bunnies (and a pet not adopted yet) are drawn from the artwork, the others from their own drawings.
 */
@Composable
internal fun PetFigure(species: Species?, modifier: Modifier, motion: BunnyMotion? = null) {
    val context = LocalContext.current
    // A live figure gets its own copy of the artwork: it keeps track of her face changing, to cross-fade it.
    val bunny by produceState(if (motion == null) BunnyArt.loaded else null, species, motion) {
        if (value == null && (species == null || species == Species.BUNNY)) {
            value = withContext(Dispatchers.Default) {
                if (motion == null) BunnyArt.get(context) else runCatching { Bunny.load(context.applicationContext) }.getOrNull()
            }
        }
    }
    var frame by remember { mutableLongStateOf(0L) }
    // Alive, a bunny is drawn in 3D (2D until that's up, or where it can't be).
    val live3d = motion != null && (species == null || species == Species.BUNNY)
    val pet3d = remember { Pet3DState() }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    if (motion != null) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(motion, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var last = -1L
                while (true) {
                    // Holding still ("Remove animations"), she needs no frames: only a shown face has to run out.
                    val now = if (motion.still) {
                        delay(100)
                        System.nanoTime()
                    } else {
                        withFrameNanos { it }
                    }
                    if (last >= 0) motion.advance(((now - last) / 1e9f).coerceAtMost(0.05f))
                    last = now
                    frame = now
                    if (live3d && !pet3d.failed && box.height > 0) {
                        // The 3D view reaches above and to the sides of her box, so a jump isn't cut off.
                        val h = box.height.toFloat()
                        pet3d.submit(motion.pose, bunny, Offset(box.width * REACH_X / 2f, h * REACH_Y - h + h * 835f / 900f), h)
                    }
                }
            }
        }
    }
    val resting = remember { BunnyPose() }
    val drawn = remember { Pose() }
    Box(modifier.onSizeChanged { box = it }) {
        if (live3d && !pet3d.failed && box.height > 0) {
            with(density) {
                Pet3D(
                    pet3d,
                    Modifier
                        .wrapContentSize(Alignment.BottomCenter, unbounded = true)
                        .requiredSize((box.width * REACH_X).toDp(), (box.height * REACH_Y).toDp()),
                )
            }
        }
        Spacer(Modifier.fillMaxSize().drawBehind {
            frame
            val pose = motion?.pose ?: resting
            val ground = Offset(size.width / 2f, size.height * 835f / 900f)
            if (species == null || species == Species.BUNNY) {
                if (!(live3d && pet3d.ready)) bunny?.draw(this, pose, ground, size.height)
            } else {
                val unit = size.height / 3.1f
                drawn.follow(pose, species)
                drawPet(species, drawn, Offset(ground.x, ground.y - unit), unit)
            }
        })
    }
}

/** How much wider and taller than her box the 3D view is, so jumps and turns aren't cut off at its edges. */
private const val REACH_X = 1.6f
private const val REACH_Y = 2.2f

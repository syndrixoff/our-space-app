package app.pocketcalc.map

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.produceState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import app.pocketcalc.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Web Mercator in "world pixels": the whole world is 256 × 256 at zoom 0. */
object Mercator {
    private const val MAX_LAT = 85.05112878

    fun x(lon: Double) = (lon + 180.0) / 360.0 * 256.0

    fun y(lat: Double): Double {
        val rad = Math.toRadians(lat.coerceIn(-MAX_LAT, MAX_LAT))
        return (1.0 - ln(tan(rad) + 1.0 / cos(rad)) / PI) / 2.0 * 256.0
    }

    fun lon(x: Double) = x / 256.0 * 360.0 - 180.0

    fun lat(y: Double) = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / 256.0))))

    /** Metres covered by one world pixel at this latitude. */
    fun metersPerWorldPixel(lat: Double) = 40_075_016.686 * cos(Math.toRadians(lat)) / 256.0
}

/** Where the map looks and how close. */
@Stable
class MapState(lat: Double, lon: Double, zoom: Float) {
    var zoom by mutableFloatStateOf(zoom)
    var centerX by mutableDoubleStateOf(Mercator.x(lon))
    var centerY by mutableDoubleStateOf(Mercator.y(lat))

    fun show(lat: Double, lon: Double, zoom: Float = this.zoom) {
        centerX = Mercator.x(lon)
        centerY = Mercator.y(lat)
        this.zoom = zoom.coerceIn(leastZoom, MAX_ZOOM)
        settle()
    }

    // The view's height in tiles (of [tilePx] each).
    private var high = 0f

    /** As far out as the world still fills the view from top to bottom. */
    val leastZoom: Float get() = if (high > 0f) log2(high).coerceIn(MIN_ZOOM, MAX_ZOOM) else MIN_ZOOM

    fun viewed(height: Int, tilePx: Float) {
        high = height / tilePx
        settle()
    }

    /** Never past the world's top or bottom edge, where there is nothing to draw. */
    fun settle() {
        zoom = zoom.coerceIn(leastZoom, MAX_ZOOM)
        val half = (high * 256.0 / 2.0.pow(zoom.toDouble()) / 2).coerceAtMost(128.0)
        centerY = centerY.coerceIn(half, 256.0 - half)
    }

    /** Screen pixels per world pixel. */
    fun scale(tilePx: Float): Double = 2.0.pow(zoom.toDouble()) * tilePx / 256.0

    companion object {
        const val MIN_ZOOM = 2f
        const val MAX_ZOOM = 18f
    }
}

/** Where no tile has loaded yet: the land's own colour, so the map fills in without flashing. */
private val Background get() = MapTint.land()
// OSM tiles are 256 px; drawn a little smaller than 256 dp they stay sharper on dense screens.
private const val TILE_DP = 200
// The coarser tiles that fill the view first: this many zooms further out, each covering 64 sharp ones.
private const val COARSER = 3

/**
 * Shows both points, centred between them, as close as fits: they take up at most [across] of a [width] × [height]
 * px view across and [down] of it down. [density] turns the tiles' size into px.
 */
fun MapState.fit(aLat: Double, aLon: Double, bLat: Double, bLon: Double, width: Float, height: Float, density: Float, across: Float = 0.6f, down: Float = 0.4f) {
    val dx = kotlin.math.abs(Mercator.x(aLon) - Mercator.x(bLon)).coerceAtLeast(1e-9)
    val dy = kotlin.math.abs(Mercator.y(aLat) - Mercator.y(bLat)).coerceAtLeast(1e-9)
    val scale = minOf(width * across / dx, height * down / dy)
    val zoom = log2(scale * 256.0 / (TILE_DP * density)).toFloat().coerceIn(MapState.MIN_ZOOM, 17f)
    show((aLat + bLat) / 2, (aLon + bLon) / 2, zoom)
}

/**
 * A pannable, pinch-zoomable map. [overlay] places markers with `project(lat, lon)`, which gives the
 * point on screen.
 */
@Composable
fun MapView(
    state: MapState,
    tiles: Tiles,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.(project: (Double, Double) -> Offset) -> Unit = {},
) {
    val tilePx = with(LocalDensity.current) { TILE_DP.dp.toPx() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Bumps as tiles arrive, so the map redraws; a failed tile is retried a little later.
    var arrived by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    val requested = remember { HashSet<TileKey>() }
    // Downloads outlive the effect below, which restarts on every pan: a half-loaded tile isn't thrown away.
    val loads = rememberCoroutineScope()
    // What the map shows now, read by downloads waiting their turn.
    val wanted = remember { AtomicReference<Set<TileKey>>(emptySet()) }
    val needed by remember(tilePx) { derivedStateOf { neededTiles(state, size, tilePx) } }

    LaunchedEffect(needed, retry) {
        // First the world map underneath, which is in the app.
        val under = needed.filter { it.z > World.ZOOM }.mapTo(LinkedHashSet()) { it.up(it.z - World.ZOOM) }
        // Then one or two coarser tiles that cover the whole view, so there is soon something everywhere; then the
        // sharp ones, from the middle outwards.
        val base = needed.filter { it.z - COARSER > World.ZOOM }.mapTo(LinkedHashSet()) { it.up(COARSER) }
        val sharp = needed.sortedBy { key ->
            val side = 256.0 / (1 shl key.z)
            val dx = kotlin.math.abs((key.x + 0.5) * side - state.centerX).let { minOf(it, 256.0 - it) }
            hypot(dx, (key.y + 0.5) * side - state.centerY)
        }
        val all = under + base + sharp
        wanted.set(all)
        for (key in all) {
            if (tiles.cached(key) != null || !requested.add(key)) continue
            loads.launch {
                if (tiles.load(key) { key in wanted.get() } != null) {
                    arrived++
                    // Memory may drop it later, and then it has to be asked for again.
                    requested.remove(key)
                } else {
                    // Given up because the map moved on: free to be asked for again. Failed: a little later.
                    if (key in wanted.get()) delay(4_000)
                    requested.remove(key)
                    if (key in wanted.get()) retry++
                }
            }
        }
    }

    val names by produceState(emptyList<World.Name>(), tiles) { value = withContext(Dispatchers.IO) { tiles.world.names } }
    val writer = rememberTextMeasurer(128)
    val nameStyle = LocalTextStyle.current.copy(color = Palette.TextDim, fontSize = 13.sp, fontWeight = FontWeight.Bold)

    fun toWorld(point: Offset): Pair<Double, Double> {
        val scale = state.scale(tilePx)
        return (state.centerX + (point.x - size.width / 2.0) / scale) to (state.centerY + (point.y - size.height / 2.0) / scale)
    }

    fun zoomAround(point: Offset, newZoom: Float) {
        val before = toWorld(point)
        state.zoom = newZoom.coerceIn(state.leastZoom, MapState.MAX_ZOOM)
        val after = toWorld(point)
        state.centerX += before.first - after.first
        state.centerY += before.second - after.second
        state.settle()
    }

    Box(
        modifier
            .onSizeChanged {
                size = it
                state.viewed(it.height, tilePx)
            }
            .pointerInput(tilePx) {
                detectTransformGestures { centroid, pan, zoomChange, _ ->
                    zoomAround(centroid, state.zoom + log2(zoomChange))
                    val scale = state.scale(tilePx)
                    state.centerX = ((state.centerX - pan.x / scale) % 256.0 + 256.0) % 256.0
                    state.centerY -= pan.y / scale
                    state.settle()
                }
            }
            .pointerInput(tilePx) {
                detectTapGestures(onDoubleTap = { zoomAround(it, state.zoom + 1f) })
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            arrived // read, so new tiles redraw the map
            drawRect(Background)
            drawTiles(state, tiles, tilePx)
            // OpenStreetMap's own tiles have names on them; the world map in the app doesn't.
            if (state.zoom < World.ZOOM + 1 || state.zoom < 7 && needed.none { tiles.cached(it) != null }) drawNames(state, names, tilePx, writer, nameStyle)
        }
        Box(Modifier.fillMaxSize()) {
            overlay { lat, lon ->
                val scale = state.scale(tilePx)
                // The nearest copy of the point, so markers near the date line don't jump a world away.
                var dx = Mercator.x(lon) - state.centerX
                if (dx > 128) dx -= 256 else if (dx < -128) dx += 256
                Offset((size.width / 2.0 + dx * scale).toFloat(), (size.height / 2.0 + (Mercator.y(lat) - state.centerY) * scale).toFloat())
            }
        }
    }
}

/** The names that are due at this zoom, biggest first, leaving out any that would touch another. */
private fun DrawScope.drawNames(state: MapState, names: List<World.Name>, tilePx: Float, writer: TextMeasurer, style: TextStyle) {
    val scale = state.scale(tilePx)
    val taken = ArrayList<Rect>()
    for (name in names) {
        if (name.from > state.zoom + 0.5f) continue
        var dx = name.x - state.centerX
        if (dx > 128) dx -= 256 else if (dx < -128) dx += 256
        val at = Offset((size.width / 2.0 + dx * scale).toFloat(), (size.height / 2.0 + (name.y - state.centerY) * scale).toFloat())
        if (at.x < -200 || at.y < -50 || at.x > size.width + 200 || at.y > size.height + 50) continue
        val text = writer.measure(name.text, style, maxLines = 1)
        val box = Rect(at - Offset(text.size.width / 2f, text.size.height / 2f), Size(text.size.width.toFloat(), text.size.height.toFloat()))
        if (taken.any { it.overlaps(box.inflate(4f)) }) continue
        taken += box
        drawText(text, topLeft = box.topLeft)
    }
}

private fun tileZoom(state: MapState) = floor(state.zoom).toInt().coerceIn(0, MapState.MAX_ZOOM.toInt())

/** Calls [visit] with each tile on screen: its key, and its column before wrapping (for placing it). */
private inline fun forEachVisible(state: MapState, width: Int, height: Int, tilePx: Float, visit: (TileKey, Int, Int) -> Unit) {
    if (width == 0 || height == 0) return
    val z = tileZoom(state)
    val n = 1 shl z
    val scale = state.scale(tilePx)
    val tileWorld = 256.0 / n
    val left = state.centerX - width / 2.0 / scale
    val top = state.centerY - height / 2.0 / scale
    val x0 = floor(left / tileWorld).toInt()
    val x1 = floor((left + width / scale) / tileWorld).toInt()
    val y0 = floor(top / tileWorld).toInt().coerceAtLeast(0)
    val y1 = floor((top + height / scale) / tileWorld).toInt().coerceAtMost(n - 1)
    for (ty in y0..y1) for (tx in x0..x1) visit(TileKey(z, Math.floorMod(tx, n), ty), tx, ty)
}

private fun neededTiles(state: MapState, size: IntSize, tilePx: Float): Set<TileKey> = buildSet {
    forEachVisible(state, size.width, size.height, tilePx) { key, _, _ -> add(key) }
}

private fun DrawScope.drawTiles(state: MapState, tiles: Tiles, tilePx: Float) {
    val scale = state.scale(tilePx)
    val tint = MapTint.now()
    forEachVisible(state, size.width.toInt(), size.height.toInt(), tilePx) { key, tx, ty ->
        val tileWorld = 256.0 / (1 shl key.z)
        val left = size.width / 2.0 + (tx * tileWorld - state.centerX) * scale
        val top = size.height / 2.0 + (ty * tileWorld - state.centerY) * scale
        val l = left.roundToInt()
        val t = top.roundToInt()
        // Rounding each edge (not the size) keeps neighbouring tiles touching, with no hairline gaps.
        val dst = IntSize((left + tileWorld * scale).roundToInt() - l, (top + tileWorld * scale).roundToInt() - t)
        val image = tiles.cached(key)
        if (image != null) {
            drawImage(image, IntOffset.Zero, IntSize(image.width, image.height), IntOffset(l, t), dst, colorFilter = tint)
        } else {
            drawFromParent(tiles, key, IntOffset(l, t), dst, tint)
            drawFromQuarters(tiles, key, IntOffset(l, t), dst, tint, 2)
        }
    }
}

/** Zooming out, the finer tiles that were just on screen stay there, smaller, until the coarser one has loaded. */
private fun DrawScope.drawFromQuarters(tiles: Tiles, key: TileKey, at: IntOffset, dst: IntSize, tint: ColorFilter?, deeper: Int) {
    if (key.z >= MapState.MAX_ZOOM.toInt() || dst.width < 2 || dst.height < 2) return
    val w = dst.width / 2
    val h = dst.height / 2
    for (down in 0..1) for (right in 0..1) {
        val quarter = key.quarter(right, down)
        val corner = IntOffset(at.x + right * w, at.y + down * h)
        // The second half takes the odd pixel, so there is no gap.
        val side = IntSize(if (right == 0) w else dst.width - w, if (down == 0) h else dst.height - h)
        val image = tiles.cached(quarter)
        if (image != null) drawImage(image, IntOffset.Zero, IntSize(image.width, image.height), corner, side, colorFilter = tint)
        else if (deeper > 1) drawFromQuarters(tiles, quarter, corner, side, tint, deeper - 1)
    }
}

/** While a tile loads, a blurry enlarged piece of a coarser tile already in memory beats a blank square. */
private fun DrawScope.drawFromParent(tiles: Tiles, key: TileKey, at: IntOffset, dst: IntSize, tint: ColorFilter?) {
    // Not from further: a pixel of the world map says too little about one street.
    for (up in 1..6) {
        if (key.z - up < 0) return
        val parent: ImageBitmap = tiles.cached(key.up(up)) ?: continue
        val piece = parent.width shr up
        if (piece == 0) return
        val mask = (1 shl up) - 1
        drawImage(parent, IntOffset((key.x and mask) * piece, (key.y and mask) * piece), IntSize(piece, piece), at, dst, colorFilter = tint)
        return
    }
}

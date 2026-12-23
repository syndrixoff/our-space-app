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
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan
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
        this.zoom = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
    }

    /** Screen pixels per world pixel. */
    fun scale(tilePx: Float): Double = 2.0.pow(zoom.toDouble()) * tilePx / 256.0

    companion object {
        const val MIN_ZOOM = 2f
        const val MAX_ZOOM = 18f
    }
}

/** Where no tile has loaded yet: the land's own colour, so the map fills in without flashing. */
private val Background = Color(MapInk.LAND)
// OSM tiles are 256 px; drawn a little smaller than 256 dp they stay sharper on dense screens.
private const val TILE_DP = 200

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
    val needed by remember(tilePx) { derivedStateOf { neededTiles(state, size, tilePx) } }

    LaunchedEffect(needed, retry) {
        for (key in needed) {
            if (tiles.cached(key) != null || !requested.add(key)) continue
            loads.launch {
                if (tiles.load(key) != null) {
                    arrived++
                } else {
                    delay(4_000)
                    requested.remove(key)
                    retry++
                }
            }
        }
    }

    fun toWorld(point: Offset): Pair<Double, Double> {
        val scale = state.scale(tilePx)
        return (state.centerX + (point.x - size.width / 2.0) / scale) to (state.centerY + (point.y - size.height / 2.0) / scale)
    }

    fun zoomAround(point: Offset, newZoom: Float) {
        val before = toWorld(point)
        state.zoom = newZoom.coerceIn(MapState.MIN_ZOOM, MapState.MAX_ZOOM)
        val after = toWorld(point)
        state.centerX += before.first - after.first
        state.centerY += before.second - after.second
    }

    Box(
        modifier
            .onSizeChanged { size = it }
            .pointerInput(tilePx) {
                detectTransformGestures { centroid, pan, zoomChange, _ ->
                    zoomAround(centroid, state.zoom + log2(zoomChange))
                    val scale = state.scale(tilePx)
                    state.centerX = ((state.centerX - pan.x / scale) % 256.0 + 256.0) % 256.0
                    state.centerY = (state.centerY - pan.y / scale).coerceIn(0.0, 256.0)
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
            drawImage(image, IntOffset.Zero, IntSize(image.width, image.height), IntOffset(l, t), dst)
        } else {
            drawFromParent(tiles, key, IntOffset(l, t), dst)
        }
    }
}

/** While a tile loads, a blurry enlarged piece of a coarser tile already in memory beats a blank square. */
private fun DrawScope.drawFromParent(tiles: Tiles, key: TileKey, at: IntOffset, dst: IntSize) {
    for (up in 1..4) {
        if (key.z - up < 0) return
        val parent: ImageBitmap = tiles.cached(TileKey(key.z - up, key.x shr up, key.y shr up)) ?: continue
        val piece = parent.width shr up
        if (piece == 0) return
        val mask = (1 shl up) - 1
        drawImage(parent, IntOffset((key.x and mask) * piece, (key.y and mask) * piece), IntSize(piece, piece), at, dst)
        return
    }
}

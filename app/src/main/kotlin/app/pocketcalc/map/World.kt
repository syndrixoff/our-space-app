package app.pocketcalc.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.DataInputStream
import java.io.InputStream

/**
 * The whole world from zoom 0 to [ZOOM], from a file in the app (tools/world_map.mjs; Natural Earth, public domain): it shows without
 * internet and without asking anyone. Coasts, big lakes and names, no borders. Painted in [MapInk]'s colours, so
 * [MapTint] turns it into any look like every other tile.
 */
class World(input: InputStream) {
    /** A country's name and where it goes, in world pixels; shown from zoom [from]. */
    class Name(val text: String, val x: Float, val y: Float, val from: Float)

    /** One closed line: x, y, x, y… in world pixels. */
    internal val land: List<FloatArray>
    internal val lakes: List<FloatArray>
    val names: List<Name>

    init {
        DataInputStream(input.buffered()).use { data ->
            fun at() = data.readUnsignedShort() / 256f
            fun shapes() = List(data.readUnsignedShort()) { FloatArray(data.readUnsignedShort() * 2) { at() } }
            land = shapes()
            lakes = shapes()
            names = List(data.readUnsignedShort()) {
                val x = at()
                val y = at()
                val from = data.readUnsignedByte() / 10f
                Name(String(ByteArray(data.readUnsignedByte()).also(data::readFully)), x, y, from)
            }
        }
    }

    private val landPath by lazy { path(land) }
    private val lakePath by lazy { path(lakes) }
    private val fill by lazy { Paint(Paint.ANTI_ALIAS_FLAG) }
    private val coast by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = COAST
        }
    }

    @Synchronized
    fun tile(key: TileKey): ImageBitmap {
        val bitmap = Bitmap.createBitmap(PX, PX, Bitmap.Config.ARGB_8888)
        val side = 256f / (1 shl key.z)
        Canvas(bitmap).run {
            drawColor(MapInk.SEA)
            scale(PX / side, PX / side)
            translate(-key.x * side, -key.y * side)
            drawPath(landPath, fill.apply { color = MapInk.LAND })
            drawPath(landPath, coast.apply { strokeWidth = side / 356f })
            drawPath(lakePath, fill.apply { color = MapInk.SEA })
        }
        return bitmap.asImageBitmap()
    }

    private fun path(shapes: List<FloatArray>) = Path().apply {
        fillType = Path.FillType.EVEN_ODD
        for (s in shapes) {
            moveTo(s[0], s[1])
            for (i in 2 until s.size step 2) lineTo(s[i], s[i + 1])
            close()
        }
    }

    companion object {
        /** From here out the map is this one; closer in it lies under OpenStreetMap's until that has loaded. */
        const val ZOOM = 3
        const val FILE = "map/world.bin"
        private const val PX = 512
        private const val COAST = 0xFF3A8E94.toInt()
    }
}

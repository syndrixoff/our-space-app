package app.pocketcalc.map

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.pocketcalc.chat.Messenger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteDatabase

/** One map tile: zoom level, and column/row in the Web Mercator grid. */
data class TileKey(val z: Int, val x: Int, val y: Int) {
    val id: String get() = "osm/$z/$x/$y"
}

/**
 * OpenStreetMap tiles (© OpenStreetMap contributors), downloaded only through Tor and kept in the
 * encrypted database, because which areas were looked at is private too. Following the OSM tile
 * usage policy: an app User-Agent, at most two downloads at a time, and tiles kept, not re-fetched.
 */
class Tiles(private val db: SQLiteDatabase, private val messenger: Messenger) {
    private val memory = object : LruCache<TileKey, ImageBitmap>(MEMORY_KB) {
        override fun sizeOf(key: TileKey, value: ImageBitmap) = value.width * value.height * 4 / 1024
    }
    private val downloads = Semaphore(PARALLEL)
    private var saves = 0

    init {
        // Tiles from the earlier provider, which now only serves "API key required" images.
        db.execSQL("DELETE FROM tiles WHERE key NOT LIKE 'osm/%'")
    }

    fun cached(key: TileKey): ImageBitmap? = memory.get(key)

    /** From memory, the encrypted cache, or over Tor; null if it can't be had right now. */
    suspend fun load(key: TileKey): ImageBitmap? = withContext(Dispatchers.IO) {
        memory.get(key) ?: run {
            val png = fromDisk(key) ?: downloads.withPermit { download(key) }?.also { save(key, it) }
            png?.let(::decode)?.also { memory.put(key, it) }
        }
    }

    /** The tile's picture, repainted in the design's colours ([MapInk]); the disk keeps OSM's original. */
    private fun decode(png: ByteArray): ImageBitmap? {
        val options = BitmapFactory.Options().apply {
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(png, 0, png.size, options) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        MapInk.recolor(pixels)
        bitmap.setPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return bitmap.asImageBitmap()
    }

    private fun fromDisk(key: TileKey): ByteArray? =
        db.rawQuery("SELECT png FROM tiles WHERE key = ?", arrayOf(key.id)).use { if (it.moveToFirst()) it.getBlob(0) else null }
            ?.also { db.execSQL("UPDATE tiles SET used_at = ? WHERE key = ?", arrayOf<Any>(System.currentTimeMillis(), key.id)) }

    private fun download(key: TileKey): ByteArray? {
        return runCatching { messenger.fetch(HOST, "/${key.z}/${key.x}/${key.y}.png", MAX_TILE_BYTES, USER_AGENT) }
            .getOrNull()?.takeIf { it.size > PNG.size && it.copyOfRange(0, PNG.size).contentEquals(PNG) }
    }

    @Synchronized
    private fun save(key: TileKey, png: ByteArray) {
        db.execSQL("INSERT OR REPLACE INTO tiles(key, png, used_at) VALUES(?, ?, ?)", arrayOf<Any>(key.id, png, System.currentTimeMillis()))
        if (++saves % 50 == 0) db.execSQL("DELETE FROM tiles WHERE key NOT IN (SELECT key FROM tiles ORDER BY used_at DESC LIMIT $DISK_TILES)")
    }

    companion object {
        const val ATTRIBUTION = "© OpenStreetMap contributors"
        private const val HOST = "tile.openstreetmap.org"
        private const val USER_AGENT = "PocketCalc/0.1 (Android)"
        private const val MEMORY_KB = 48 * 1024
        private const val PARALLEL = 2
        private const val DISK_TILES = 4000
        private const val MAX_TILE_BYTES = 512 * 1024
        private val PNG = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
    }
}

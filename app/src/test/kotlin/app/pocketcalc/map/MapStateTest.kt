package app.pocketcalc.map

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStateTest {
    @Test
    fun thereIsNeverAnythingPastTheWorldsEdge() {
        val map = MapState(20.0, 78.0, 2f)
        map.viewed(2340, 562f)
        for (lat in listOf(-85.0, -60.0, 0.0, 70.0, 85.0)) for (zoom in listOf(0f, 2.3f, 5f, 18f, 30f)) {
            map.show(lat, 10.0, zoom)
            val half = 2340 / 562.0 * 256 / 2.0.pow(map.zoom.toDouble()) / 2
            assertTrue("$lat $zoom", map.centerY - half >= -1e-3 && map.centerY + half <= 256 + 1e-3)
        }
    }

    @Test
    fun aPlaceInTheMiddleStaysInTheMiddle() {
        val map = MapState(0.0, 0.0, 3f)
        map.viewed(2340, 562f)
        map.show(12.97, 77.59, 15f)
        assertEquals(12.97, Mercator.lat(map.centerY), 1e-6)
        assertEquals(15f, map.zoom)
    }

    @Test
    fun aTileIsMadeOfItsQuarters() {
        val tile = TileKey(12, 2931, 1903)
        for (down in 0..1) for (right in 0..1) assertEquals(tile, tile.quarter(right, down).up(1))
    }
}

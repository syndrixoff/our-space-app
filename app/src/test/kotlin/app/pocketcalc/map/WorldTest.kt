package app.pocketcalc.map

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldTest {
    private val world = World(listOf(File("src/main/assets/map/world.bin"), File("app/src/main/assets/map/world.bin")).first { it.isFile }.inputStream())

    /** Whether a place is on land: inside an odd number of shapes, as they're painted. */
    private fun dry(lat: Double, lon: Double, shapes: List<FloatArray> = world.land): Boolean {
        val x = Mercator.x(lon)
        val y = Mercator.y(lat)
        var inside = false
        for (s in shapes) {
            var j = s.size - 2
            for (i in s.indices step 2) {
                if ((s[i + 1] > y) != (s[j + 1] > y) && x < (s[j] - s[i]) * (y - s[i + 1]) / (s[j + 1] - s[i + 1]) + s[i]) inside = !inside
                j = i
            }
        }
        return inside
    }

    @Test
    fun landAndSeaAreWhereTheyBelong() {
        for ((lat, lon) in listOf(13.0 to 80.0, 28.6 to 77.2, 51.5 to -0.5, 40.0 to -100.0, -25.0 to 135.0, 36.0 to 138.0, 64.9 to -18.5)) assertTrue("$lat $lon", dry(lat, lon))
        for ((lat, lon) in listOf(0.0 to -30.0, 0.0 to -150.0, 15.0 to 65.0, 40.0 to 5.0)) assertFalse("$lat $lon", dry(lat, lon))
        assertTrue("Lake Victoria", dry(-1.0, 33.0, world.lakes))
    }

    @Test
    fun namesStandInTheirCountries() {
        val india = world.names.first { it.text == "India" }
        assertEquals(79.4, Mercator.lon(india.x.toDouble()), 2.0)
        assertEquals(22.7, Mercator.lat(india.y.toDouble()), 2.0)
        assertTrue(world.names.size > 60)
    }

    @Test
    fun everyTileLiesOnOneOfTheWorldMaps() {
        val street = TileKey(15, 23_700, 15_190)
        assertEquals(TileKey(3, 5, 3), street.up(15 - World.ZOOM))
        assertEquals(street, street.up(0))
    }
}

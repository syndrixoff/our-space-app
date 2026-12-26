package app.pocketcalc.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapInkTest {
    private fun paint(rgb: Int, alpha: Int = 0xFF): Int {
        val pixels = intArrayOf((alpha shl 24) or rgb)
        MapInk.recolor(pixels)
        return pixels[0]
    }

    private fun Int.r() = (this shr 16) and 0xFF
    private fun Int.g() = (this shr 8) and 0xFF
    private fun Int.b() = this and 0xFF
    private fun Int.light() = (r() * 77 + g() * 150 + b() * 29) shr 8

    @Test
    fun osmLandBecomesTheDesignsPlum() {
        assertEquals(MapInk.LAND, paint(0xF2EFE9))
    }

    @Test
    fun streetsAreOutlinedInLighterPlum() {
        val land = MapInk.LAND
        val road = paint(0xFFFFFF)
        val edge = paint(0xBBBBBB)
        assertTrue("a road is a shade above the land", road.light() > land.light())
        assertTrue("its edges lighter still", edge.light() > road.light())
        assertTrue("buildings sit a little darker than the land", paint(0xD9D0C9).light() <= land.light())
    }

    @Test
    fun darkLabelsTurnLightSoTheyReadOnPlum() {
        assertTrue(paint(0x222222).light() > 200)
    }

    @Test
    fun waterIsTealAndParksAreGreen() {
        val water = paint(0xAAD3DF)
        assertTrue("teal: green and blue over red", water.g() > water.r() + 40 && water.b() > water.r() + 40)
        val park = paint(0xC8FACC)
        assertTrue("green over red and blue", park.g() > park.r() && park.g() > park.b())
    }

    @Test
    fun mainRoadsStandOutOfTheLand() {
        for (road in intArrayOf(0xFCD6A4, 0xF7FABF, 0xF9B29C, 0xE892A2)) {
            assertTrue(Integer.toHexString(road), paint(road).light() > MapInk.LAND.light() + 10)
        }
    }

    @Test
    fun seeThroughPixelsStaySeeThrough() {
        assertEquals(0x00, (paint(0xF2EFE9, alpha = 0) ushr 24))
        assertEquals(0x80, (paint(0xF2EFE9, alpha = 0x80) ushr 24))
    }
}

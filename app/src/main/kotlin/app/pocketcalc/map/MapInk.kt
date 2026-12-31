package app.pocketcalc.map

/**
 * Repaints OpenStreetMap's light tiles in the design's colours, pixel by pixel, once as each tile loads: plum land,
 * streets outlined in a lighter plum, teal water, sage parks, and dark labels turned cream so they read on the plum.
 * Greys go through one ramp by brightness; blue, green and the warm colours of main roads are recognised by hue.
 * Plain numbers on ARGB pixels, so it's tested off the phone.
 */
object MapInk {
    /** The design's land. */
    const val LAND = 0xFF4A3450.toInt()
    /** Its water. */
    const val SEA = 0xFF2F7F86.toInt()

    // Brightness (0 → 1) to colour for the greys: labels light, road edges lighter plum, buildings darker, land,
    // and roads a shade above the land between their edges.
    private val GREY = ramp(
        0.00f to 0xF7E9EF, 0.35f to 0xE9D4E0, 0.55f to 0xA88AAF, 0.73f to 0x7A5C82, 0.79f to 0x44304B,
        0.86f to 0x44304B, 0.90f to 0x4A3450, 0.955f to 0x4A3450, 1.00f to 0x574060,
    )
    // Water: the fill teal, its darker labels and edges the light teal of the design's waves.
    private val WATER = ramp(0.00f to 0xA5E3DD, 0.50f to 0xA5E3DD, 0.72f to 0x3A8E94, 1.00f to 0x2F7F86)
    private val PARK = ramp(0.00f to 0xCFE8DA, 0.50f to 0x6FA88A, 0.75f to 0x4F8A6E, 1.00f to 0x3E6656)
    private const val MAIN_ROAD = 0x6C5274

    fun recolor(pixels: IntArray) {
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val light = (r * 77 + g * 150 + b * 29) shr 8
            val rgb = when {
                b > r + 18 && b >= g - 12 -> WATER[light]
                g > r + 12 && g > b + 4 -> PARK[light]
                r > b + 40 && (r + g) / 2 > 170 -> MAIN_ROAD
                else -> GREY[light]
            }
            pixels[i] = (p and 0xFF000000.toInt()) or rgb
        }
    }

    /** A 256-step table through the given (brightness, RGB) stops, mixed in a straight line between them. */
    private fun ramp(vararg stops: Pair<Float, Int>): IntArray = IntArray(256) { i ->
        val t = i / 255f
        val upper = stops.indexOfFirst { it.first >= t }.let { if (it <= 0) maxOf(it, 1) else it }
        val (t0, c0) = stops[upper - 1]
        val (t1, c1) = stops[upper]
        val f = if (t1 > t0) ((t - t0) / (t1 - t0)).coerceIn(0f, 1f) else 0f
        fun mix(shift: Int): Int {
            val a = (c0 shr shift) and 0xFF
            val b = (c1 shr shift) and 0xFF
            return (a + (b - a) * f + 0.5f).toInt().coerceIn(0, 255) shl shift
        }
        mix(16) or mix(8) or mix(0)
    }
}

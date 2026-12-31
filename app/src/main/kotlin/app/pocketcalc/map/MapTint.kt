package app.pocketcalc.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import app.pocketcalc.ui.theme.Look
import app.pocketcalc.ui.theme.Looks
import app.pocketcalc.ui.theme.mix

/**
 * The map in the look's colours. Tiles are painted once in plum ([MapInk]) and kept like that; every
 * look tints them as they're drawn, so changing look costs nothing and no tile is loaded again.
 *
 * The tint is the one straight-line change of colour that turns [MapInk]'s land, labels, water and parks into the
 * look's: four colours to four colours settles all twelve of its numbers, and everything between (streets, buildings,
 * the edges of letters) lands in between.
 */
internal object MapTint {
    // MapInk's land, label, water and park.
    private val FROM = arrayOf(rgb(0x4A, 0x34, 0x50), rgb(0xF7, 0xE9, 0xEF), rgb(0x2F, 0x7F, 0x86), rgb(0x3E, 0x66, 0x56))
    private val made = HashMap<Int, ColorFilter>()

    fun land(): Color = landOf(Looks.now)

    fun now(): ColorFilter {
        val look = Looks.now
        return made.getOrPut(look.id) { ColorFilter.colorMatrix(ColorMatrix(matrix(look))) }
    }

    /** On the dark looks nearly night, so that the light around the two of you is what stands out. */
    private fun landOf(look: Look) = if (look.light) mix(look.night, look.high, 0.35f) else mix(look.night, look.hero, 0.35f)

    internal fun matrix(look: Look): FloatArray {
        val water = if (look.light) mix(look.sky, Color.White, 0.42f) else mix(look.sky, look.night, 0.72f)
        val leaf = Color(0xFF6FAE62)
        val park = if (look.light) mix(leaf, look.night, 0.45f) else mix(leaf, look.night, 0.72f)
        val to = arrayOf(landOf(look), look.text, water, park).map { floatArrayOf(it.red * 255f, it.green * 255f, it.blue * 255f) }
        val out = FloatArray(20)
        for (channel in 0..2) {
            val row = solve(DoubleArray(4) { to[it][channel].toDouble() })
            out[channel * 5] = row[0].toFloat()
            out[channel * 5 + 1] = row[1].toFloat()
            out[channel * 5 + 2] = row[2].toFloat()
            out[channel * 5 + 4] = row[3].toFloat()
        }
        out[18] = 1f
        return out
    }

    /** The (r, g, b, constant) that takes each of [FROM] to its number in [want]: four equations, by elimination. */
    private fun solve(want: DoubleArray): DoubleArray {
        val m = Array(4) { i -> doubleArrayOf(FROM[i][0], FROM[i][1], FROM[i][2], 1.0, want[i]) }
        for (col in 0..3) {
            val pivot = (col..3).maxByOrNull { kotlin.math.abs(m[it][col]) } ?: col
            val swap = m[col]; m[col] = m[pivot]; m[pivot] = swap
            for (row in 0..3) if (row != col) {
                val f = m[row][col] / m[col][col]
                for (k in col..4) m[row][k] -= f * m[col][k]
            }
        }
        return DoubleArray(4) { m[it][4] / m[it][it] }
    }

    private fun rgb(r: Int, g: Int, b: Int) = doubleArrayOf(r.toDouble(), g.toDouble(), b.toDouble())
}

package app.pocketcalc.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveformTest {
    @Test
    fun alwaysFortyBarsOfHexDigits() {
        for (levels in listOf(emptyList(), listOf(0.5f), List(7) { it / 7f }, List(1_200) { (it % 10) / 10f })) {
            val wave = Waveform.encode(levels)
            assertEquals(Waveform.BARS, wave.length)
            assertTrue(wave, wave.all { it in "0123456789abcdef" })
        }
    }

    @Test
    fun theLoudestMomentFillsTheBar() {
        val wave = Waveform.encode(List(40) { if (it == 20) 0.8f else 0.1f })
        assertEquals('f', wave[20])
        assertEquals(1f, Waveform.decode(wave)[20])
    }

    @Test
    fun aMissingWaveStillDraws() {
        assertEquals(Waveform.BARS, Waveform.decode("").size)
    }
}

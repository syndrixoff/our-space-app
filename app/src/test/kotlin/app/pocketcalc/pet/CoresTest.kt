package app.pocketcalc.pet

import org.junit.Assert.assertEquals
import org.junit.Test

class CoresTest {
    private fun phone(vararg cores: Pair<Int, Long>) = cores.flatMap { (n, mhz) -> List(n) { mhz * 1_000 } }

    @Test
    fun eachKindOfPhoneGetsItsOwnNumber() {
        assertEquals("vivo V2422, Snapdragon 695", 2, Cores.fast(phone(2 to 2_208L, 6 to 1_804L)))
        assertEquals("Pixel 7, Tensor G2", 2, Cores.fast(phone(2 to 2_850L, 2 to 2_348L, 4 to 1_803L)))
        assertEquals("Galaxy A54, Exynos 1380", 4, Cores.fast(phone(4 to 2_400L, 4 to 2_002L)))
        assertEquals("Galaxy S23, Snapdragon 8 Gen 2", 4, Cores.fast(phone(1 to 3_360L, 4 to 2_803L, 3 to 2_016L)))
        assertEquals("one that won't say", 2, Cores.fast(emptyList()))
        assertEquals("one very quick core alone", 2, Cores.fast(phone(1 to 4_000L, 7 to 2_000L)))
    }
}

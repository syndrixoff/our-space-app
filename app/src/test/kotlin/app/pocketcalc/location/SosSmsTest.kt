package app.pocketcalc.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SosSmsTest {
    @Test
    fun numbersAreCleanedOrRefused() {
        assertEquals("+919876543210", SosSms.clean(" +91 98765-43210 "))
        assertEquals("09876543210", SosSms.clean("098765 43210"))
        assertNull(SosSms.clean("12"))
        assertNull(SosSms.clean("call me"))
        assertNull(SosSms.clean(null))
    }

    @Test
    fun theTextSaysSosAndWhereButNotWhichApp() {
        val text = SosSms.text(12.97162, 77.59456, 18.4f)
        assertTrue(text.startsWith("SOS"))
        assertTrue(text.contains("q=12.97162,77.59456"))
        assertTrue(text.contains("within 18 m"))
        assertFalse(text.contains("calc", ignoreCase = true))
        assertTrue(SosSms.text(null, null, null).contains("isn't known"))
    }
}

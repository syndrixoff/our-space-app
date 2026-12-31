package app.pocketcalc.disguise

import app.pocketcalc.disguise.satella.MinorPlanets
import app.pocketcalc.disguise.satella.SkyFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SatellaTest {
    @Test
    fun onlyThePagesOwnFilesAreServed() {
        assertEquals("satella/app.js", SkyFiles.asset("https", "sky.invalid", "/assets/satella/app.js"))
        assertEquals("pet/mochi.glb", SkyFiles.asset("https", "sky.invalid", "/assets/pet/mochi.glb"))
        assertNull(SkyFiles.asset("https", "example.com", "/assets/satella/app.js"))
        assertNull(SkyFiles.asset("http", "sky.invalid", "/assets/satella/app.js"))
        assertNull(SkyFiles.asset("https", "sky.invalid", "/assets/pet/pet_prompt.json"))
        assertNull(SkyFiles.asset("https", "sky.invalid", "/assets/satella/../pet/pet_prompt.json"))
        assertNull(SkyFiles.asset("https", "sky.invalid", null))
    }

    @Test
    fun lookupFindsRealNumbersAndSaysNothingElse() {
        assertEquals("Eros", MinorPlanets.find("433")?.name)
        assertEquals("Eros", MinorPlanets.find("000433")?.name)
        assertNull(MinorPlanets.find("0"))
        assertNull(MinorPlanets.find("999999999999"))
        assertNull(MinorPlanets.find(""))
    }
}

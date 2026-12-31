package app.pocketcalc.ui.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Margins, gaps and padding stay on one scale: 4 and 8 inside a part, then 12, 16, 20 and 24, then steps of 8. */
class SpacingTest {
    @Test
    fun everyScreenKeepsToTheScale() {
        val root = listOf(File("src/main/kotlin/app/pocketcalc"), File("app/src/main/kotlin/app/pocketcalc")).first { it.isDirectory }
        val drawn = setOf("PetRoom.kt", "Doodles.kt", "Pens.kt", "Weather.kt", "Paper.kt", "Motion.kt")
        val screens = listOf("ui", "importing").flatMap { File(root, it).walk().filter { f -> f.extension == "kt" && f.name !in drawn } }
        assertTrue(screens.size > 20)
        val calls = Regex("""(\.padding\(|PaddingValues\(|spacedBy\()([^()]*)""")
        val size = Regex("""(\d+(?:\.\d+)?)\.dp""")
        val off = screens.flatMap { file ->
            calls.findAll(file.readText()).flatMap { size.findAll(it.groupValues[2]) }.map { it.groupValues[1].toFloat() }
                // 1 and 2 are for the eye: a line of text beside an icon.
                .filterNot { it in setOf(0f, 1f, 2f, 4f, 12f, 20f) || it % 8f == 0f }.map { "${file.name}: $it" }
        }
        assertEquals(emptyList<String>(), off)
    }
}

package app.pocketcalc.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LegalTest {
    private val folder = File("src/main/assets/legal")

    @Test
    fun everyPageReadsAndEveryLicenceItNamesIsThere() {
        for (page in LegalPage.entries) {
            val parts = legalParts(File(folder, page.file).readText())
            assertTrue(page.title, parts.any { it is LegalPart.Heading })
            // No sign of Markdown left in the words.
            assertTrue(page.title, parts.filterIsInstance<LegalPart.Words>().none { it.text.contains(Regex("^[#>]|\\*\\*|]\\(", RegexOption.MULTILINE)) })
            for (whole in parts.filterIsInstance<LegalPart.Whole>()) assertTrue(whole.file, File(folder, whole.file).length() > 1_000)
        }
    }

    @Test
    fun everyLicenceFileIsShownSomewhere() {
        val shown = legalParts(File(folder, "licences.md").readText()).filterIsInstance<LegalPart.Whole>().map { it.file }.toSet()
        assertEquals(folder.listFiles()!!.map { it.name }.filter { it.endsWith(".txt") }.toSet(), shown)
    }

    @Test
    fun aLicenceIsShownWordForWord() {
        val whole = File(folder, "agpl.txt").readText().replace("\r\n", "\n")
        val shown = legalParts(whole, plain = true).joinToString("\n") { (it as LegalPart.Words).text }
        assertEquals(whole.replace(Regex("\\s+"), " ").trim(), shown.replace(Regex("\\s+"), " ").trim())
    }
}

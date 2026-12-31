package app.pocketcalc.ui

import app.pocketcalc.ui.theme.LookBook
import app.pocketcalc.ui.theme.MainColor
import app.pocketcalc.ui.theme.READABLE
import app.pocketcalc.ui.theme.contrast
import app.pocketcalc.ui.theme.with
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetRoomTest {
    private val looks = LookBook.all.flatMap { look -> (listOf<MainColor?>(null) + MainColor.entries).map { look.with(it) } }

    @Test
    fun herRoomIsAsLightOrDarkAsTheLook() {
        for (look in looks) for (day in listOf(true, false)) {
            val panel = contrast(roomIn(look, day).panel, androidx.compose.ui.graphics.Color.Black)
            if (look.light) assertTrue("${look.name} $day", panel > 10f) else assertTrue("${look.name} $day", panel < 3f)
        }
    }

    @Test
    fun wordsCanBeReadInIt() {
        for (look in looks) for (day in listOf(true, false)) {
            val room = roomIn(look, day)
            val name = "${look.name}, day $day"
            for ((what, word, under) in listOf(
                Triple("title", room.title, room.wall), Triple("subtitle", room.subtitle, room.wall), Triple("panel", room.panelText, room.panel),
                Triple("button", room.buttonText, room.button), Triple("link", room.link, room.panel),
            )) assertTrue("$name: $what is ${contrast(word, under)}", contrast(word, under) >= READABLE)
        }
    }

    @Test
    fun theMainColourReachesHerRoom() {
        val look = LookBook.dark.first()
        assertEquals(MainColor.entries.size, MainColor.entries.map { roomIn(look.with(it), true).full }.toSet().size)
        assertNotEquals(roomIn(look, true).wall, roomIn(look, false).wall)
    }
}

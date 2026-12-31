package app.pocketcalc.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.GlowBackground
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.ScreenTitle
import app.pocketcalc.ui.theme.press
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The legal pages. All are files in the app (assets/legal): opening a web page would leave a trace outside Tor. */
enum class LegalPage(val title: String, val about: String, val file: String, val icon: ImageVector) {
    PRIVACY("Privacy", "What stays on your phone, and what doesn't.", "privacy.md", AppIcons.LockLine),
    TERMS("Terms", "What you agree to by using the app.", "terms.md", AppIcons.ChatLine),
    LICENCES("Licences", "The app's own, and those of what it's built with.", "licences.md", AppIcons.Key),
}

/** One piece of a page: a heading ("# "), a link to a licence's whole text ("> name | file"), or a paragraph. */
internal sealed interface LegalPart {
    data class Heading(val text: String) : LegalPart
    data class Whole(val name: String, val file: String) : LegalPart
    data class Words(val text: String) : LegalPart
}

/** Pages are written in a few signs of Markdown. [plain]: a licence, shown exactly as it is, cut at its empty lines. */
internal fun legalParts(text: String, plain: Boolean = false): List<LegalPart> =
    text.replace("\r\n", "\n").split(Regex("\n[ \t]*\n")).filter { it.isNotBlank() }.map { part ->
        when {
            plain -> LegalPart.Words(part.trim('\n'))
            part.startsWith("# ") -> LegalPart.Heading(part.removePrefix("# ").trim())
            part.startsWith("> ") -> part.removePrefix("> ").split('|').let { LegalPart.Whole(it[0].trim(), it[1].trim()) }
            else -> LegalPart.Words(part.trim())
        }
    }

@Composable
fun LegalScreen(page: LegalPage, onBack: () -> Unit) {
    var whole by remember { mutableStateOf<LegalPart.Whole?>(null) }
    val back = { if (whole != null) whole = null else onBack() }
    BackHandler(onBack = back)
    val context = LocalContext.current
    val file = whole?.file ?: page.file
    val parts by produceState(emptyList<LegalPart>(), file) {
        value = withContext(Dispatchers.IO) { legalParts(context.assets.open("legal/$file").use { it.readBytes().decodeToString() }, plain = whole != null) }
    }
    GlowBackground(calm = true) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            ScreenTitle(whole?.name ?: page.title, back)
            LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp), modifier = Modifier.fillMaxSize()) {
                items(parts) { part ->
                    when (part) {
                        is LegalPart.Heading -> Text(part.text, color = Palette.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
                        is LegalPart.Whole -> Text("${part.name} ›", color = Palette.RoseText, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.press { whole = part }.padding(vertical = 12.dp))
                        is LegalPart.Words -> Text(part.text, color = Palette.TextDim, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
    }
}

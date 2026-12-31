package app.pocketcalc.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pocketcalc.disguise.SecretPlanet
import app.pocketcalc.disguise.satella.SatellaTour
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.SecurePage
import app.pocketcalc.ui.theme.press
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** For the solar system disguise: which planet the bunny sleeps on, then a short tour of how to get in. */
@Composable
fun SkySetupScreen(onDone: () -> Unit, onBack: (() -> Unit)? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var planet by remember { mutableStateOf(SecretPlanet.MOON) }
    var touring by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { planet = withContext(Dispatchers.IO) { SecretPlanet.current(context) } }

    if (touring) {
        SatellaTour(planet, onDone)
        return
    }
    SecurePage(
        "Where does the bunny sleep?",
        "Zoom in on her planet, tap her, and type your secret code. Without the code, she only opens an asteroid lookup.",
        onBack = onBack,
        icon = AppIcons.Heart,
    ) {
        for (row in SecretPlanet.entries.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                for (option in row) {
                    val picked = option == planet
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .weight(1f)
                            .press(onClick = { planet = option })
                            .clip(RoundedCornerShape(18.dp))
                            .background(Palette.PlumHigh)
                            .border(2.dp, if (picked) Palette.Rose else Palette.PlumHigh, RoundedCornerShape(18.dp))
                            .padding(vertical = 12.dp),
                    ) {
                        Box(Modifier.size(28.dp).clip(CircleShape).background(option.color))
                        Spacer(Modifier.height(8.dp))
                        Text(option.displayName, color = Palette.Text, fontSize = 13.sp, fontWeight = if (picked) FontWeight.ExtraBold else FontWeight.SemiBold)
                    }
                }
            }
        }
        PrimaryButton("Show me how", Modifier.fillMaxWidth()) {
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { SecretPlanet.set(context, planet) } }
                touring = true
            }
        }
    }
}

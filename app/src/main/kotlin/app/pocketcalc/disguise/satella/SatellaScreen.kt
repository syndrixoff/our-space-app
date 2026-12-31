package app.pocketcalc.disguise.satella

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import app.pocketcalc.disguise.SecretCode
import app.pocketcalc.disguise.SecretPlanet
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Space = Color(0xFF03050C)
private val Ink = Color(0xFFF4F8FF)
private val Dim = Color(0xAECADAFF)
private val Accent = Color(0xFF7CC6FF)

/**
 * The solar system cover: a real explorer (three.js in a WebView, from files in the app). A bunny sleeps on one planet;
 * tapping her opens the minor-planet lookup, which finds real numbers and answers "no object" to anything else. The
 * secret code typed there opens the private space.
 */
@Composable
fun SatellaScreen(isSecretCode: suspend (String) -> Boolean, onSecretCode: () -> Unit) {
    val context = LocalContext.current
    val planet by produceState<SecretPlanet?>(null) { value = withContext(Dispatchers.IO) { SecretPlanet.current(context) } }
    var looking by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }

    fun close() {
        looking = false
        web?.evaluateJavascript("window.SatellaApp?.resetUnlockState()", null)
    }

    Box(Modifier.fillMaxSize().background(Space)) {
        planet?.let { SkyView(it, tour = false, onBunny = { looking = true }, onTourDone = {}, onReady = { web = it }) }
        AnimatedVisibility(looking, enter = fadeIn() + slideInVertically { it / 3 }, exit = fadeOut() + slideOutVertically { it / 3 }, modifier = Modifier.align(Alignment.BottomCenter)) {
            Lookup(isSecretCode, onSecretCode, onClose = ::close)
        }
    }
    BackHandler(looking) { close() }
}

/** The tour, for the owner's eyes only: from setup or Settings, never on the cover. */
@Composable
fun SatellaTour(planet: SecretPlanet, onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    Box(Modifier.fillMaxSize().background(Space)) {
        SkyView(planet, tour = true, onBunny = {}, onTourDone = onDone, onReady = {})
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SkyView(planet: SecretPlanet, tour: Boolean, onBunny: () -> Unit, onTourDone: () -> Unit, onReady: (WebView) -> Unit) {
    val bunny by rememberUpdatedState(onBunny)
    val done by rememberUpdatedState(onTourDone)
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(AndroidColor.parseColor("#03050C"))
                overScrollMode = View.OVER_SCROLL_NEVER
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                settings.apply {
                    javaScriptEnabled = true
                    // Leaves nothing behind, and never reaches the network: that would go around Tor.
                    blockNetworkLoads = true
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    domStorageEnabled = false
                    allowFileAccess = false
                    allowContentAccess = false
                    safeBrowsingEnabled = false
                    setGeolocationEnabled(false)
                    setSupportZoom(false)
                }
                addJavascriptInterface(
                    object {
                        // Called on the web engine's thread.
                        @JavascriptInterface
                        fun onBunnyTapped() {
                            post { bunny() }
                        }

                        @JavascriptInterface
                        fun onTourDone() {
                            post { done() }
                        }
                    },
                    "SatellaBridge",
                )
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = SkyFiles.answer(view.context, request)
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                    override fun onPageFinished(view: WebView, url: String?) {
                        view.evaluateJavascript("window.SatellaApp?.begin('${planet.id}', $tour)", null)
                    }
                }
                loadUrl(SkyFiles.HOME)
                onReady(this)
            }
        },
        onRelease = { view ->
            view.removeJavascriptInterface("SatellaBridge")
            view.stopLoading()
            view.destroy()
        },
    )
}

/** The only things the page can load: its own files in the app. Everything else gets an empty answer, never the network. */
internal object SkyFiles {
    // .invalid never exists on the internet, so even a slip could reach nobody.
    private const val HOST = "sky.invalid"
    const val HOME = "https://$HOST/assets/satella/index.html"
    private const val MOCHI = "pet/mochi.glb"

    /** The asset for an address, or null if it isn't one of the page's own files. */
    fun asset(scheme: String?, host: String?, path: String?): String? {
        if (scheme != "https" || host != HOST) return null
        val asset = path?.takeIf { it.startsWith("/assets/") }?.removePrefix("/assets/") ?: return null
        if (".." in asset || "//" in asset) return null
        return asset.takeIf { it.startsWith("satella/") || it == MOCHI }
    }

    fun mime(asset: String): String = when (asset.substringAfterLast('.')) {
        "html" -> "text/html"
        "js" -> "text/javascript"
        "css" -> "text/css"
        "jpg" -> "image/jpeg"
        "png" -> "image/png"
        else -> "application/octet-stream"
    }

    fun answer(context: Context, request: WebResourceRequest): WebResourceResponse {
        val asset = request.url.let { asset(it.scheme, it.host, it.path) }
        val input = asset?.let { runCatching { context.assets.open(it) }.getOrNull() }
            ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        return WebResourceResponse(mime(asset), "utf-8".takeIf { mime(asset).startsWith("text/") }, input)
    }
}

/** Looks up a minor planet by its number. A wrong code and an unknown number get exactly the same answer. */
@Composable
private fun Lookup(isSecretCode: suspend (String) -> Boolean, onSecretCode: () -> Unit, onClose: () -> Unit) {
    // Plain remember: what's typed is never written into saved state.
    var typed by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf<Pair<String, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun search() {
        val number = typed
        if (number.isEmpty() || busy) return
        busy = true
        scope.launch {
            if (SecretCode.isValid(number) && isSecretCode(number)) {
                onSecretCode()
                return@launch
            }
            answer = MinorPlanets.find(number)?.let { "${it.number} ${it.name}" to it.about } ?: ("No object" to "Nothing in this catalogue has that number.")
            typed = ""
            busy = false
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .navigationBarsPadding()
            .padding(12.dp)
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xFF0B1124))
            .border(1.dp, Color(0x38A4C8FF), RoundedCornerShape(22.dp))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Minor planet lookup", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("Enter a catalogue number, like 433", color = Dim, fontSize = 13.sp)
            }
            Text("Close", color = Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClose).padding(12.dp))
        }
        Text(
            typed.ifEmpty { "Number" },
            color = if (typed.isEmpty()) Dim else Ink,
            fontSize = 26.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color(0x14FFFFFF)).padding(horizontal = 14.dp, vertical = 10.dp),
        )
        Column(Modifier.heightIn(min = 46.dp)) {
            answer?.let { (title, about) ->
                Text(title, color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text(about, color = Dim, fontSize = 13.sp)
            }
        }
        for (row in listOf("123", "456", "789", "<0>")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (key in row) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (key == '>') Color(0xFF2D66D6) else Color(0x14FFFFFF))
                            .clickable(enabled = !busy) {
                                when (key) {
                                    '<' -> typed = typed.dropLast(1)
                                    '>' -> search()
                                    else -> if (typed.length < MinorPlanets.MAX_DIGITS) typed += key
                                }
                            },
                    ) {
                        Text(
                            when (key) { '<' -> "Delete"; '>' -> "Find"; else -> key.toString() },
                            color = Ink, fontSize = if (key.isDigit()) 20.sp else 14.sp, fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

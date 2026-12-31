package app.pocketcalc.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import app.pocketcalc.media.Photos
import app.pocketcalc.media.PreparedPhoto
import app.pocketcalc.ui.theme.AppIcons
import app.pocketcalc.ui.theme.Palette
import app.pocketcalc.ui.theme.PrimaryButton
import app.pocketcalc.ui.theme.RoundIcon
import app.pocketcalc.ui.theme.SecondaryButton
import app.pocketcalc.ui.theme.press
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The app's own camera. The photo goes from the camera straight into memory, is cleaned like a picked one (shrunk,
 * re-encoded, nothing of the camera's notes kept) and, once sent, lives only in the vault. It's never written to a
 * file, so it never shows up in the gallery.
 */
@Composable
internal fun InAppCamera(onClose: () -> Unit, onSend: (PreparedPhoto) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var allowed by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    var front by remember { mutableStateOf(false) }
    var taken by remember { mutableStateOf<PreparedPhoto?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    // About twice what's sent (1280 px): sharp enough, and no 50-megapixel frame to hold in memory.
    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(Size(2560, 1920), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build(),
            )
            .build()
    }

    fun shoot() {
        if (busy) return
        busy = true
        problem = null
        capture.takePicture(
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val rotation = image.imageInfo.rotationDegrees
                    val jpeg = image.use { val b = it.planes[0].buffer; ByteArray(b.remaining()).also(b::get) }
                    scope.launch {
                        val photo = withContext(Dispatchers.Default) { Photos.prepare(jpeg, rotation).also { jpeg.fill(0) } }
                        busy = false
                        if (photo == null) problem = "Couldn't take that photo." else taken = photo
                    }
                }

                override fun onError(error: ImageCaptureException) {
                    busy = false
                    problem = "Couldn't take that photo."
                }
            },
        )
    }

    FullScreenDialog(onDismiss = onClose) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val photo = taken
            when {
                !allowed -> Text(
                    "The camera needs your permission.", color = Color.LightGray, fontSize = 17.sp,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
                photo != null -> {
                    val image = remember(photo) { Photos.decode(photo.jpeg, 2_048) }
                    if (image != null) Image(image, "Your photo", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().fillMaxWidth().padding(20.dp),
                    ) {
                        SecondaryButton("Retake", Modifier.weight(1f)) {
                            photo.jpeg.fill(0)
                            taken = null
                        }
                        PrimaryButton("Send", Modifier.weight(1f)) { onSend(photo) }
                    }
                }
                else -> {
                    // A new view for the other camera: it binds itself again.
                    key(front) { CameraView(capture, front, Modifier.fillMaxSize()) { problem = "This camera won't open." } }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .safeDrawingPadding()
                            .padding(bottom = 32.dp)
                            .size(78.dp)
                            .border(4.dp, Color.White, CircleShape)
                            .padding(8.dp)
                            .clip(CircleShape)
                            .background(if (busy) Color.Gray else Color.White)
                            .semantics { contentDescription = "Take the photo" }
                            .press(enabled = !busy, onClick = ::shoot),
                    ) {
                        if (busy) CircularProgressIndicator(color = Palette.Rose, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
                    }
                    RoundIcon(
                        AppIcons.Swap, "Switch camera", size = 46.dp,
                        modifier = Modifier.safeDrawingPadding().padding(12.dp).align(Alignment.TopEnd),
                    ) {
                        if (!busy) {
                            problem = null
                            front = !front
                        }
                    }
                }
            }
            problem?.let {
                Text(
                    it, color = Palette.Text, fontSize = 16.sp,
                    modifier = Modifier.align(Alignment.Center).clip(CircleShape).background(Palette.PlumHigh).padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            RoundIcon(AppIcons.Close, "Close", size = 46.dp, modifier = Modifier.safeDrawingPadding().padding(12.dp).align(Alignment.TopStart)) {
                taken?.jpeg?.fill(0)
                onClose()
            }
        }
    }
}

/** The live picture from one camera, bound with [capture]. Leaving releases the camera at once. */
@Composable
private fun CameraView(capture: ImageCapture, front: Boolean, modifier: Modifier, onProblem: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current
    val bound = remember { arrayOfNulls<ProcessCameraProvider>(1) }
    DisposableEffect(Unit) { onDispose { bound[0]?.unbindAll() } }
    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            val preview = PreviewView(viewContext)
            val providerFuture = ProcessCameraProvider.getInstance(viewContext)
            providerFuture.addListener({
                val provider = runCatching { providerFuture.get() }.getOrNull() ?: return@addListener onProblem()
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                val livePreview = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                bound[0] = provider
                provider.unbindAll()
                runCatching { provider.bindToLifecycle(lifecycle, selector, livePreview, capture) }.onFailure { onProblem() }
            }, ContextCompat.getMainExecutor(viewContext))
            preview
        },
    )
}

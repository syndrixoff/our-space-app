package app.pocketcalc.ui

import android.graphics.SurfaceTexture
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.pocketcalc.call.CallVideo
import app.pocketcalc.call.Calls
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Their picture, filling [modifier]: give it their picture's shape. */
@Composable
internal fun TheirPicture(video: CallVideo, modifier: Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            TextureView(context).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    private var surface: Surface? = null

                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                        surface = Surface(texture).also(video::showOn)
                    }

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        video.showOn(null)
                        surface?.release()
                        surface = null
                        return true
                    }

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
    )
}

/** This phone's camera: shown here, and its pictures handed to the call. Leaving the app turns it off for both. */
@Composable
internal fun MyPicture(video: CallVideo, front: Boolean, modifier: Modifier, onProblem: () -> Unit) {
    // One thread for every camera: the encoder belongs to it.
    val pictures = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) {
        onDispose {
            pictures.execute(video::stopped)
            pictures.shutdown()
        }
    }
    LifecycleStartEffect(Unit) { onStopOrDispose { Calls.setCamera(false) } }
    // A new view for the other camera: it binds itself again.
    key(front) { Camera(video, front, pictures, modifier, onProblem) }
}

@Composable
private fun Camera(video: CallVideo, front: Boolean, pictures: ExecutorService, modifier: Modifier, onProblem: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current
    val bound = remember { arrayOfNulls<ProcessCameraProvider>(1) }
    val gone = remember { booleanArrayOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            gone[0] = true
            bound[0]?.unbindAll()
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            val preview = PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
            val coming = ProcessCameraProvider.getInstance(context)
            coming.addListener({
                if (gone[0]) return@addListener
                val provider = runCatching { coming.get() }.getOrNull() ?: return@addListener onProblem()
                bound[0] = provider
                val shown = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                val sent = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build(),
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    // Upright, so their phone needn't know how this one is held.
                    .setOutputImageRotationEnabled(true)
                    .build()
                sent.setAnalyzer(pictures) { image -> image.use(video::offer) }
                val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                provider.unbindAll()
                runCatching { provider.bindToLifecycle(lifecycle, selector, shown, sent) }.onFailure { onProblem() }
            }, ContextCompat.getMainExecutor(context))
            preview
        },
    )
}

/** The screen stays on: nobody touches a phone they're watching. */
@Composable
internal fun StayLit() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

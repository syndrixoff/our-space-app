package app.pocketcalc.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path

val Accent = Color(0xFFE8668F)

/** The app's logo inside the private space: a plain heart, drawn rather than bundled as an image. */
@Composable
fun Logo(modifier: Modifier = Modifier, color: Color = Accent) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val heart = Path().apply {
            moveTo(w * 0.5f, h * 0.88f)
            cubicTo(w * 0.12f, h * 0.62f, w * 0.0f, h * 0.38f, w * 0.12f, h * 0.22f)
            cubicTo(w * 0.24f, h * 0.06f, w * 0.44f, h * 0.10f, w * 0.5f, h * 0.27f)
            cubicTo(w * 0.56f, h * 0.10f, w * 0.76f, h * 0.06f, w * 0.88f, h * 0.22f)
            cubicTo(w * 1.0f, h * 0.38f, w * 0.88f, h * 0.62f, w * 0.5f, h * 0.88f)
            close()
        }
        drawPath(heart, color)
        // A small highlight keeps it from looking flat.
        drawCircle(Color.White.copy(alpha = 0.25f), radius = w * 0.07f, center = Offset(w * 0.3f, h * 0.3f))
    }
}

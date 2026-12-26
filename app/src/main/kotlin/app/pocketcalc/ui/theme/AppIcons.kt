package app.pocketcalc.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The app's icons (24 × 24 outlines from the Material icon set, Apache 2.0), as vectors: crisp at any size. */
object AppIcons {
    private fun icon(name: String, vararg paths: String): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        for (d in paths) addPath(PathParser().parsePathString(d).toNodes(), fill = SolidColor(Color.Black))
    }.build()

    /** Line icons, drawn with a round 1.8 stroke: the redesign's tabs (when not selected), the Us hub and moods. */
    private fun line(name: String, vararg paths: String): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        for (d in paths) {
            addPath(
                PathParser().parsePathString(d).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

    private const val BUBBLE = "M6,4h12a3,3 0,0 1,3 3v7a3,3 0,0 1,-3 3H10l-4,3.5V17a3,3 0,0 1,-3 -3V7a3,3 0,0 1,3 -3z"
    private const val HEART = "M12,20.5C6.5,16 3,12.9 3,9a4.4,4.4 0,0 1,9 -1.4A4.4,4.4 0,0 1,21 9c0,3.9 -3.5,7 -9,11.5z"
    private const val PIN = "M12,21s-7,-6.3 -7,-11.5a7,7 0,0 1,14 0C19,14.7 12,21 12,21z M12,9.5m-2.4,0a2.4,2.4 0,1 1,4.8 0a2.4,2.4 0,1 1,-4.8 0"

    // Tabs: filled when selected, lines when not.
    val ChatFilled = icon("chat-filled", BUBBLE)
    val ChatLine = line("chat-line", BUBBLE)
    val HeartLine = line("heart-line", HEART)
    val PawLine = line(
        "paw-line",
        "M5,9.8m-1.9,0a1.9,1.9 0,1 1,3.8 0a1.9,1.9 0,1 1,-3.8 0", "M9.3,5.8m-1.9,0a1.9,1.9 0,1 1,3.8 0a1.9,1.9 0,1 1,-3.8 0",
        "M14.7,5.8m-1.9,0a1.9,1.9 0,1 1,3.8 0a1.9,1.9 0,1 1,-3.8 0", "M19,9.8m-1.9,0a1.9,1.9 0,1 1,3.8 0a1.9,1.9 0,1 1,-3.8 0",
        "M12,11.5c2.2,0 5.8,4.2 5.8,6.6 0,1.6 -1.3,2.4 -2.8,2.1 -1,-0.2 -1.9,-0.5 -3,-0.5s-2,0.3 -3,0.5c-1.5,0.3 -2.8,-0.5 -2.8,-2.1 0,-2.4 3.6,-6.6 5.8,-6.6z",
    )
    val PinLine = line("pin-line", PIN)
    val PinFilled = icon("pin-filled", "M12,21s-7,-6.3 -7,-11.5a7,7 0,0 1,14 0C19,14.7 12,21 12,21zM12,12a2.5,2.5 0,1 0,0 -5 2.5,2.5 0,0 0,0 5z")

    // Headers and actions.
    val PhoneLine = line("phone-line", "M6.6,3.5h2.6l1.6,4 -2,1.4a11,11 0,0 0,6.3 6.3l1.4,-2 4,1.6v2.6a2,2 0,0 1,-2.2 2A16.5,16.5 0,0 1,4.6 5.7a2,2 0,0 1,2 -2.2z")
    val Sliders = line(
        "sliders", "M4,8h8.5", "M17.5,8H20", "M15,8m-2.5,0a2.5,2.5 0,1 1,5 0a2.5,2.5 0,1 1,-5 0",
        "M4,16h2.5", "M11.5,16H20", "M9,16m-2.5,0a2.5,2.5 0,1 1,5 0a2.5,2.5 0,1 1,-5 0",
    )
    val MicLine = line("mic-line", "M12,3.5a3,3 0,0 1,3 3v5a3,3 0,0 1,-6 0v-5a3,3 0,0 1,3 -3z", "M6,11.5a6,6 0,0 0,12 0", "M12,17.5V20.5")
    val PlusLine = line("plus-line", "M12,5v14", "M5,12h14")
    val More = icon(
        "more", "M6,12m-1.7,0a1.7,1.7 0,1 1,3.4 0a1.7,1.7 0,1 1,-3.4 0", "M12,12m-1.7,0a1.7,1.7 0,1 1,3.4 0a1.7,1.7 0,1 1,-3.4 0",
        "M18,12m-1.7,0a1.7,1.7 0,1 1,3.4 0a1.7,1.7 0,1 1,-3.4 0",
    )
    val Mail = line("mail", "M3.5,6h17v12h-17z", "M3.5,7l8.5,6 8.5,-6")

    // The Us hub.
    val Calendar = line("calendar", "M4,6h16v14H4z", "M4,10.5h16", "M8,3.5v4", "M16,3.5v4")
    val Picture = line("picture", "M4,5h16v14H4z", "M4,16l5,-5 4,4 3,-3 4,4", "M15.5,9m-1.5,0a1.5,1.5 0,1 1,3 0a1.5,1.5 0,1 1,-3 0")
    val Checklist = line("checklist", "M4,6.5l1.6,1.6 2.6,-3", "M4,12.5l1.6,1.6 2.6,-3", "M4,18.5l1.6,1.6 2.6,-3", "M11,7h9", "M11,13h9", "M11,19h9")
    val Swap = line("swap", "M4,8.5h15", "M16,5.5l3,3 -3,3", "M20,15.5H5", "M8,12.5l-3,3 3,3")
    val Wave = line("wave", "M3,13c2,-6 4,-6 6,0s4,6 6,0 4,-6 6,0")

    // Moods: Great, Good, Okay, Low, Upset (just eyes and a mouth, as in the design).
    val MoodGreat = line("mood-great", "M6.5,9.5q2,-2.4 4,0", "M13.5,9.5q2,-2.4 4,0", "M7,13.5h10q0,5 -5,5t-5,-5z")
    val MoodGood = line("mood-good", "M8.5,9v1", "M15.5,9v1", "M7.5,14.5q4.5,4.5 9,0")
    val MoodOkay = line("mood-okay", "M8.5,9v1", "M15.5,9v1", "M8,15.5h8")
    val MoodLow = line("mood-low", "M8.5,9v1", "M15.5,9v1", "M7.5,17q4.5,-4.5 9,0")
    val MoodUpset = line("mood-upset", "M6,6.5l4,2", "M18,6.5l-4,2", "M8.5,11.5v0.6", "M15.5,11.5v0.6", "M6.5,17.5q1.4,-2 2.8,0t2.8,0 2.8,0 2.8,0")

    val Chat = icon("chat", "M20,2H4c-1.1,0 -2,0.9 -2,2v18l4,-4h14c1.1,0 2,-0.9 2,-2V4c0,-1.1 -0.9,-2 -2,-2zM6,9h12v2H6V9zM14,14H6v-2h8v2zM18,8H6V6h12v2z")
    val Heart = icon("heart", "M12,21.35l-1.45,-1.32C5.4,15.36 2,12.28 2,8.5 2,5.42 4.42,3 7.5,3c1.74,0 3.41,0.81 4.5,2.09C13.09,3.81 14.76,3 16.5,3 19.58,3 22,5.42 22,8.5c0,3.78 -3.4,6.86 -8.55,11.54L12,21.35z")
    val Paw = icon(
        "paw",
        "M4.5,9.5m-2.5,0a2.5,2.5 0,1 1,5 0a2.5,2.5 0,1 1,-5 0",
        "M9,5.5m-2.5,0a2.5,2.5 0,1 1,5 0a2.5,2.5 0,1 1,-5 0",
        "M15,5.5m-2.5,0a2.5,2.5 0,1 1,5 0a2.5,2.5 0,1 1,-5 0",
        "M19.5,9.5m-2.5,0a2.5,2.5 0,1 1,5 0a2.5,2.5 0,1 1,-5 0",
        "M17.34,14.86c-0.87,-1.02 -1.6,-1.89 -2.48,-2.91 -0.46,-0.54 -1.05,-1.08 -1.75,-1.32 -0.11,-0.04 -0.22,-0.07 -0.33,-0.09 -0.25,-0.04 -0.52,-0.04 -0.78,-0.04s-0.53,0 -0.79,0.05c-0.11,0.02 -0.22,0.05 -0.33,0.09 -0.7,0.24 -1.28,0.78 -1.75,1.32 -0.87,1.02 -1.6,1.89 -2.48,2.91 -1.31,1.31 -2.92,2.76 -2.62,4.79 0.29,1.02 1.02,2.03 2.33,2.32 0.73,0.15 3.06,-0.44 5.54,-0.44h0.18c2.48,0 4.81,0.58 5.54,0.44 1.31,-0.29 2.04,-1.31 2.33,-2.32 0.31,-2.04 -1.3,-3.49 -2.61,-4.8z",
    )
    val Pin = icon("pin", "M12,2C8.13,2 5,5.13 5,9c0,5.25 7,13 7,13s7,-7.75 7,-13c0,-3.87 -3.13,-7 -7,-7zM12,11.5c-1.38,0 -2.5,-1.12 -2.5,-2.5s1.12,-2.5 2.5,-2.5 2.5,1.12 2.5,2.5 -1.12,2.5 -2.5,2.5z")
    val Phone = icon("phone", "M6.62,10.79c1.44,2.83 3.76,5.14 6.59,6.59l2.2,-2.2c0.27,-0.27 0.67,-0.36 1.02,-0.24 1.12,0.37 2.33,0.57 3.57,0.57 0.55,0 1,0.45 1,1V20c0,0.55 -0.45,1 -1,1 -9.39,0 -17,-7.61 -17,-17 0,-0.55 0.45,-1 1,-1h3.5c0.55,0 1,0.45 1,1 0,1.25 0.2,2.45 0.57,3.57 0.11,0.35 0.03,0.74 -0.25,1.02l-2.2,2.2z")
    val HangUp = icon("hang-up", "M12,9c-1.6,0 -3.15,0.25 -4.6,0.72v3.1c0,0.39 -0.23,0.74 -0.56,0.9 -0.98,0.49 -1.87,1.12 -2.66,1.85 -0.18,0.18 -0.43,0.28 -0.7,0.28 -0.28,0 -0.53,-0.11 -0.71,-0.29L0.29,13.08c-0.18,-0.17 -0.29,-0.42 -0.29,-0.7 0,-0.28 0.11,-0.53 0.29,-0.71C3.34,8.78 7.46,7 12,7s8.66,1.78 11.71,4.67c0.18,0.18 0.29,0.43 0.29,0.71 0,0.28 -0.11,0.53 -0.29,0.71l-2.48,2.48c-0.18,0.18 -0.43,0.29 -0.71,0.29 -0.27,0 -0.52,-0.11 -0.7,-0.28 -0.79,-0.74 -1.69,-1.36 -2.67,-1.85 -0.33,-0.16 -0.56,-0.5 -0.56,-0.9v-3.1C15.15,9.25 13.6,9 12,9z")
    val Send = icon("send", "M2.01,21L23,12 2.01,3 2,10l15,2 -15,2z")
    val Mic = icon("mic", "M12,14c1.66,0 2.99,-1.34 2.99,-3L15,5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3zM17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72h-1.7z")
    val MicOff = icon("mic-off", "M19,11h-1.7c0,0.74 -0.16,1.43 -0.43,2.05l1.23,1.23c0.56,-0.98 0.9,-2.09 0.9,-3.28zM14.98,11.17c0,-0.06 0.02,-0.11 0.02,-0.17V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v0.18l5.98,5.99zM4.27,3L3,4.27l6.01,6.01V11c0,1.66 1.33,3 2.99,3 0.22,0 0.44,-0.03 0.65,-0.08l1.66,1.66c-0.71,0.33 -1.5,0.52 -2.31,0.52 -2.76,0 -5.3,-2.1 -5.3,-5.1H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c0.91,-0.13 1.77,-0.45 2.54,-0.9L19.73,21 21,19.73 4.27,3z")
    val Speaker = icon("speaker", "M3,9v6h4l5,5V4L7,9H3zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z")
    val Close = icon("close", "M19,6.41L17.59,5 12,10.59 6.41,5 5,6.41 10.59,12 5,17.59 6.41,19 12,13.41 17.59,19 19,17.59 13.41,12z")
    val Back = icon("back", "M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z")
    val Down = icon("down", "M7.41,8.59L12,13.17l4.59,-4.58L18,10l-6,6 -6,-6 1.41,-1.41z")
    val Lock = icon("lock", "M18,8h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zM12,17c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2zM15.1,8H8.9V6c0,-1.71 1.39,-3.1 3.1,-3.1 1.71,0 3.1,1.39 3.1,3.1v2z")
    val Sparkle = icon("sparkle", "M12,2l2.4,7.2L22,12l-7.6,2.8L12,22l-2.4,-7.2L2,12l7.6,-2.8z")
    val Play = icon("play", "M8,5v14l11,-7z")
    val Pause = icon("pause", "M6,19h4V5H6v14zM14,5v14h4V5h-4z")
    val Trash = icon("trash", "M6,19c0,1.1 0.9,2 2,2h8c1.1,0 2,-0.9 2,-2V7H6v12zM19,4h-3.5l-1,-1h-5l-1,1H5v2h14V4z")
    val Download = icon("download", "M19,9h-4V3H9v6H5l7,7 7,-7zM5,18v2h14v-2H5z")
    val Photo = icon("photo", "M21,19V5c0,-1.1 -0.9,-2 -2,-2H5c-1.1,0 -2,0.9 -2,2v14c0,1.1 0.9,2 2,2h14c1.1,0 2,-0.9 2,-2zM8.5,13.5l2.5,3.01L14.5,12l4.5,6H5l3.5,-4.5z")
    val Check = icon("check", "M9,16.17L4.83,12l-1.42,1.41L9,19 21,7l-1.41,-1.41z")
    val Plus = icon("plus", "M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    val Star = icon("star", "M12,17.27L18.18,21l-1.64,-7.03L22,9.24l-7.19,-0.61L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21z")
    val Vibrate = icon("touch", "M0,15h2V9H0v6zM3,17h2V7H3v10zM22,9v6h2V9h-2zM19,17h2V7h-2v10zM16.5,3h-9C6.67,3 6,3.67 6,4.5v15c0,0.83 0.67,1.5 1.5,1.5h9c0.83,0 1.5,-0.67 1.5,-1.5v-15c0,-0.83 -0.67,-1.5 -1.5,-1.5zM16,19H8V5h8v14z")
}

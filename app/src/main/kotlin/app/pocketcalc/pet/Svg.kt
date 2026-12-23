package app.pocketcalc.pet

import android.graphics.Matrix
import android.graphics.RadialGradient
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** One filled and/or stroked outline from an SVG, ready to draw in the SVG's own coordinates. */
class SvgShape(
    val path: Path,
    val fill: Brush?,
    val stroke: Brush?,
    val strokeStyle: Stroke?,
    val alpha: Float,
    val rotation: Float,
    val pivot: Offset,
)

/**
 * Reads the pet artwork: the named top-level groups of one or more SVG documents, with paths,
 * ellipses, circles, solid colours, linear and radial gradients (in the shape's own box, as SVG
 * does by default), strokes and opacity. Later documents may use gradients defined in earlier ones.
 * Just what the artwork uses, kept small on purpose; anything else is ignored.
 */
class SvgArt private constructor(val groups: Map<String, List<SvgShape>>) {
    operator fun get(id: String): List<SvgShape> = groups[id].orEmpty()

    companion object {
        fun parse(vararg documents: String): SvgArt {
            val gradients = HashMap<String, Element>()
            val groups = LinkedHashMap<String, List<SvgShape>>()
            val roots = documents.map { xml ->
                DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream()).documentElement
            }
            for (root in roots) {
                for (tag in listOf("linearGradient", "radialGradient")) {
                    val list = root.getElementsByTagName(tag)
                    for (i in 0 until list.length) (list.item(i) as Element).let { gradients[it.getAttribute("id")] = it }
                }
            }
            for (root in roots) {
                for (child in root.elements()) {
                    if (child.tagName == "g" && child.hasAttribute("id")) groups[child.getAttribute("id")] = buildList { collect(child, null, gradients, this) }
                }
            }
            return SvgArt(groups)
        }

        private fun Element.elements(): List<Element> = buildList {
            val nodes = childNodes
            for (i in 0 until nodes.length) (nodes.item(i) as? Element)?.let(::add)
        }

        private fun collect(element: Element, inheritedFill: String?, gradients: Map<String, Element>, out: MutableList<SvgShape>) {
            val fill = element.attr("fill") ?: inheritedFill
            when (element.tagName) {
                "g" -> element.elements().forEach { collect(it, fill, gradients, out) }
                "path", "ellipse", "circle" -> shape(element, fill, gradients)?.let(out::add)
            }
        }

        private fun shape(e: Element, fill: String?, gradients: Map<String, Element>): SvgShape? {
            val path = when (e.tagName) {
                "path" -> PathParser().parsePathString(e.getAttribute("d")).toPath()
                "ellipse" -> Path().apply {
                    val cx = e.num("cx")
                    val cy = e.num("cy")
                    addOval(Rect(cx - e.num("rx"), cy - e.num("ry"), cx + e.num("rx"), cy + e.num("ry")))
                }
                else -> Path().apply { addOval(Rect(Offset(e.num("cx"), e.num("cy")), e.num("r"))) }
            }
            val bounds = path.getBounds()
            val strokeWidth = e.attr("stroke-width")?.toFloatOrNull() ?: 1f
            val stroke = e.attr("stroke")?.let { paint(it, bounds, gradients) }
            var rotation = 0f
            var pivot = Offset.Zero
            Regex("""rotate\(\s*([-\d.]+)[\s,]+([-\d.]+)[\s,]+([-\d.]+)\s*\)""").find(e.getAttribute("transform"))?.let {
                rotation = it.groupValues[1].toFloat()
                pivot = Offset(it.groupValues[2].toFloat(), it.groupValues[3].toFloat())
            }
            return SvgShape(
                path = path,
                // SVG fills black when nothing says otherwise; an open line encloses nothing, so it stays invisible.
                fill = paint(fill ?: "#000", bounds, gradients),
                stroke = stroke,
                strokeStyle = stroke?.let {
                    Stroke(
                        width = strokeWidth,
                        cap = when (e.attr("stroke-linecap")) { "round" -> StrokeCap.Round; "square" -> StrokeCap.Square; else -> StrokeCap.Butt },
                        join = when (e.attr("stroke-linejoin")) { "round" -> StrokeJoin.Round; "bevel" -> StrokeJoin.Bevel; else -> StrokeJoin.Miter },
                    )
                },
                alpha = e.attr("opacity")?.toFloatOrNull() ?: 1f,
                rotation = rotation,
                pivot = pivot,
            )
        }

        private fun paint(value: String, box: Rect, gradients: Map<String, Element>): Brush? {
            if (value == "none") return null
            val ref = Regex("""url\(#([^)]+)\)""").find(value)?.groupValues?.get(1) ?: return SolidColor(color(value, 1f))
            val gradient = gradients[ref] ?: return null
            val stops = gradient.elements().filter { it.tagName == "stop" }.map { stop ->
                (stop.attr("offset")?.toFloatOrNull() ?: 0f) to color(stop.attr("stop-color") ?: "#000", stop.attr("stop-opacity")?.toFloatOrNull() ?: 1f)
            }
            val w = box.width.coerceAtLeast(0.01f)
            val h = box.height.coerceAtLeast(0.01f)
            fun at(x: Float, y: Float) = Offset(box.left + x * w, box.top + y * h)
            return if (gradient.tagName == "linearGradient") {
                Brush.linearGradient(
                    *stops.toTypedArray(),
                    start = at(gradient.frac("x1", 0f), gradient.frac("y1", 0f)),
                    end = at(gradient.frac("x2", 1f), gradient.frac("y2", 0f)),
                )
            } else {
                val center = at(gradient.frac("cx", 0.5f), gradient.frac("cy", 0.5f))
                val r = gradient.frac("r", 0.5f)
                // In the shape's own box a radial gradient is an ellipse: a circle stretched to the box's proportions.
                object : ShaderBrush() {
                    override fun createShader(size: Size): Shader = RadialGradient(
                        center.x, center.y, r * w,
                        stops.map { it.second.toArgb() }.toIntArray(), stops.map { it.first }.toFloatArray(),
                        android.graphics.Shader.TileMode.CLAMP,
                    ).apply { setLocalMatrix(Matrix().apply { setScale(1f, h / w, center.x, center.y) }) }
                }
            }
        }

        private fun color(value: String, opacity: Float): Color {
            val hex = value.removePrefix("#")
            val full = if (hex.length == 3) hex.map { "$it$it" }.joinToString("") else hex
            val rgb = full.toLongOrNull(16) ?: 0L
            return Color(0xFF000000 or rgb).copy(alpha = opacity)
        }

        private fun Element.attr(name: String): String? = getAttribute(name).takeIf { it.isNotEmpty() }
        private fun Element.num(name: String): Float = getAttribute(name).toFloatOrNull() ?: 0f
        private fun Element.frac(name: String, default: Float): Float = attr(name)?.toFloatOrNull() ?: default
    }
}

/** Draws shapes in SVG coordinates (the caller's transform maps them onto the screen). Allocates nothing: it runs every frame. */
fun DrawScope.drawSvg(shapes: List<SvgShape>, alpha: Float = 1f) {
    if (alpha <= 0.001f) return
    for (i in shapes.indices) {
        val shape = shapes[i]
        if (shape.rotation != 0f) rotate(shape.rotation, shape.pivot) { paint(shape, alpha) } else paint(shape, alpha)
    }
}

private fun DrawScope.paint(shape: SvgShape, alpha: Float) {
    shape.fill?.let { drawPath(shape.path, it, alpha = shape.alpha * alpha) }
    if (shape.stroke != null && shape.strokeStyle != null) drawPath(shape.path, shape.stroke, alpha = shape.alpha * alpha, style = shape.strokeStyle)
}

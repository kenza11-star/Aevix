package com.aevix.editor

import java.io.InputStream
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class SvgImport(val layers: List<Layer>, val diagnostics: List<String>)

object SvgCodec {
    fun read(input: InputStream, scene: Scene): SvgImport {
        val root = openXml(input.readBounded(MAX_SVG_BYTES).strictUtf8())
        require(root.name == "svg" && root.namespace in SVG_NAMESPACES) { "Expected an SVG document" }
        val diagnostics = SvgDiagnostics()
        val available = (128 - scene.layers.size).coerceAtLeast(0)
        val layers = mutableListOf<Layer>()
        fun importNode(node: XmlNode, transform: SvgTransform, style: SvgStyle, label: String) {
            if (node.namespace !in SVG_NAMESPACES || node.name !in GRAPHICS && node.name != "g") {
                if (node.name !in setOf("title", "desc", "metadata")) diagnostics.add("$label: unsupported SVG element")
                return
            }
            try {
                val local = transform * parseSvgTransform(node.attrs["transform"].orEmpty())
                val paint = parseStyle(node, style, label, diagnostics)
                if (paint.displayNone) return
                if (node.name == "g") {
                    if (node.attrs["opacity"] != null || node.attrs["style"]?.contains("opacity:") == true) {
                        if (node.children.size > 1) diagnostics.add("$label: group opacity is applied to individual shapes")
                    }
                    node.children.forEachIndexed { index, child ->
                        importNode(child, local, paint, "$label/${child.name}[${index + 1}]")
                    }
                } else if (paint.visible) {
                    if (layers.size >= available) {
                        diagnostics.add("Additional graphics exceed the project's 128-layer limit")
                        return
                    }
                    layers += createLayer(node, local, paint, scene, label, diagnostics)
                    if (node.children.isNotEmpty()) diagnostics.add("$label: nested graphic content was ignored")
                }
            } catch (problem: IllegalArgumentException) {
                diagnostics.add("$label: ${problem.message ?: "unsupported graphic"}")
            }
        }

        val transform = viewport(root, scene, diagnostics) * parseSvgTransform(root.attrs["transform"].orEmpty())
        val style = parseStyle(root, SvgStyle(), "<svg>", diagnostics)
        if (!style.displayNone) root.children.forEachIndexed { index, child ->
            importNode(child, transform, style, "<svg>/${child.name}[${index + 1}]")
        }
        return SvgImport(layers, diagnostics.finish())
    }

    /** Exports the visible frame at [timeUs]. Effects, clipping, blend and non-vector layers are disclosed. */
    fun write(scene: Scene, output: OutputStream, timeUs: Long = 0): List<String> {
        scene.validated()
        require(timeUs in 0..<scene.durationUs) { "SVG export time is outside the project" }
        val diagnostics = SvgDiagnostics()
        val lookup = scene.layers.associateBy { it.id }
        val localTransforms = mutableMapOf<String, SvgTransform>()
        val alpha = mutableMapOf<String, Double>()
        fun transform(layer: Layer): SvgTransform = localTransforms.getOrPut(layer.id) {
            fun sample(property: String) = layer.sample(property, timeUs).toDouble()
            val local = SvgTransform.translate(sample("x"), sample("y")) *
                SvgTransform.rotate(sample("rotation")) * SvgTransform.skewX(sample("skew")) *
                SvgTransform.scale(sample("sx"), sample("sy")) *
                SvgTransform.translate(-sample("anchorX"), -sample("anchorY"))
            lookup[layer.parent]?.let { transform(it) * local } ?: local
        }
        fun visibleOpacity(layer: Layer): Double = alpha.getOrPut(layer.id) {
            if (!layer.visible || timeUs !in layer.inUs..<layer.outUs) return@getOrPut 0.0
            val opacity = layer.sample("opacity", timeUs).toDouble().coerceIn(0.0, 1.0)
            opacity * (lookup[layer.parent]?.let(::visibleOpacity) ?: 1.0)
        }
        val xml = buildString {
            append("""<svg xmlns="http://www.w3.org/2000/svg" width="${scene.width}" height="${scene.height}" viewBox="0 0 ${scene.width} ${scene.height}">""")
            append('\n')
            if (scene.background.alpha() > 0.0) {
                append("""  <rect width="${scene.width}" height="${scene.height}" """)
                appendPaint("fill", scene.background)
                append("/>\n")
            }
            val origin = SvgTransform.translate(scene.width / 2.0, scene.height / 2.0)
            scene.layers.forEachIndexed { index, layer ->
                if (layer.kind == Kind.NULL) return@forEachIndexed
                val opacity = visibleOpacity(layer)
                if (opacity <= 0.0) return@forEachIndexed
                if (layer.kind !in setOf(Kind.SOLID, Kind.SHAPE, Kind.VECTOR)) {
                    diagnostics.add("${layer.name}: ${layer.kind} layer omitted from SVG")
                    return@forEachIndexed
                }
                val width = layer.sample("width", timeUs).toDouble()
                val height = layer.sample("height", timeUs).toDouble()
                val path = try {
                    when (layer.kind) {
                        Kind.VECTOR -> vectorSvg(layer.vector)
                        Kind.SHAPE -> if (layer.shape in setOf("rectangle","rounded")) {
                            val radius = layer.sample("corner", timeUs).coerceIn(0f,1f).toDouble()
                            rectangle(-width / 2, -height / 2, width, height, width*radius/2, height*radius/2)
                        } else presetSvg(layer.shape, width, height)
                        else -> rectangle(-width / 2, -height / 2, width, height, 0.0, 0.0)
                    }
                } catch (problem: IllegalArgumentException) {
                    diagnostics.add("${layer.name}: ${problem.message ?: "invalid path"}")
                    return@forEachIndexed
                }
                if (path.isBlank()) {
                    diagnostics.add("${layer.name}: empty path omitted")
                    return@forEachIndexed
                }
                if (layer.effects.any { it.enabled }) diagnostics.add("${layer.name}: effects are omitted from SVG")
                if (layer.clip != null) diagnostics.add("${layer.name}: mask or clip is omitted from SVG")
                if (layer.blend != Blend.NORMAL) diagnostics.add("${layer.name}: ${layer.blend} blend is rendered as normal")
                if (layer.sample("trim", timeUs) < 1f) diagnostics.add("${layer.name}: path trim is omitted from SVG")

                if (layer.shadow.radius > 0f) diagnostics.add("${layer.name}: shadow is omitted from SVG")
                if (layer.fill == FillMode.MEDIA) diagnostics.add("${layer.name}: image fill is omitted from SVG")
                val gradient = layer.vector.stops.takeIf {
                    it.size >= 2 && layer.fill in setOf(FillMode.LINEAR, FillMode.RADIAL, FillMode.AUTO)
                }
                val gradientName = "gradient-$index"
                if (gradient != null) {
                    val radial = layer.fill == FillMode.RADIAL
                    if (radial) append("""  <defs><radialGradient id="$gradientName" gradientUnits="userSpaceOnUse" cx="0" cy="0" r="${svgNumber(maxOf(width,height)/2)}">""")
                    else append("""  <defs><linearGradient id="$gradientName" gradientUnits="userSpaceOnUse" x1="${svgNumber(-width / 2)}" y1="0" x2="${svgNumber(width / 2)}" y2="0">""")
                    gradient.forEach { stop ->
                        append("""<stop offset="${stop.offset}" """)
                        appendPaint("stop-color", stop.color, alphaProperty = "stop-opacity")
                        append("/>")
                    }
                    append(if (radial) "</radialGradient></defs>\n" else "</linearGradient></defs>\n")
                }
                append("""  <path id="layer-${layer.id}" data-aevix-name="${escapeXml(layer.name)}" transform="${(origin * transform(layer)).encode()}" d="${escapeXml(path)}" """)
                when {
                    layer.fill == FillMode.NONE || layer.fill == FillMode.MEDIA -> append("""fill="none" """)
                    gradient == null -> appendPaint("fill", layer.color)
                    else -> append("""fill="url(#$gradientName)" """)
                }
                if (opacity < 1.0) append("""opacity="${svgNumber(opacity)}" """)
                if (layer.vector.fillRule == FillRule.EVENODD) append("""fill-rule="evenodd" """)
                val stroke = layer.sample("stroke", timeUs)
                if (stroke > 0f) {
                    appendPaint("stroke", layer.vector.strokeColor)
                    append("""stroke-width="$stroke" stroke-linecap="${layer.vector.cap.name.lowercase()}" stroke-linejoin="${layer.vector.join.name.lowercase()}" """)
                    if (layer.vector.join == StrokeJoin.MITER) append("""stroke-miterlimit="4" """)
                    if (layer.vector.dash > 0f) append("""stroke-dasharray="${layer.vector.dash} ${layer.vector.dash}" """)
                }
                append("/>\n")
            }
            append("</svg>\n")
        }.toByteArray(Charsets.UTF_8)
        require(xml.size.toLong() <= MAX_SVG_BYTES) { "SVG exceeds the export size limit" }
        output.write(xml)
        return diagnostics.finish()
    }

    private fun createLayer(
        node: XmlNode,
        matrix: SvgTransform,
        style: SvgStyle,
        scene: Scene,
        label: String,
        diagnostics: SvgDiagnostics,
    ): Layer {
        fun n(key: String, fallback: Double = 0.0) = node.attrs[key]?.let(::svgLength) ?: fallback
        val raw = when (node.name) {
            "path" -> requireNotNull(node.attrs["d"]) { "Missing path data" }
            "rect" -> {
                val rx = n("rx", n("ry"))
                val ry = n("ry", rx)
                rectangle(n("x"), n("y"), n("width"), n("height"), rx, ry)
            }
            "circle" -> ellipse(n("cx"), n("cy"), n("r"), n("r"))
            "ellipse" -> ellipse(n("cx"), n("cy"), n("rx"), n("ry"))
            "line" -> "M${n("x1")},${n("y1")} L${n("x2")},${n("y2")}"
            "polyline", "polygon" -> {
                val points = svgNumbers(node.attrs["points"].orEmpty(), 8192)
                require(points.size >= 4 && points.size % 2 == 0) { "Expected pairs of polygon coordinates" }
                points.chunked(2).mapIndexed { index, point ->
                    "${if (index == 0) 'M' else 'L'}${svgNumber(point[0])},${svgNumber(point[1])}"
                }.joinToString(" ") + if (node.name == "polygon") " Z" else ""
            }
            else -> throw IllegalArgumentException("Unsupported SVG graphic")
        }
        val mapped = parseSvgPath(raw).map { it.transformed(matrix) }
        val (x0, y0, x1, y1) = mapped.bounds()
        val centerX = (x0 + x1) / 2
        val centerY = (y0 + y1) / 2
        val width = (x1 - x0).coerceAtLeast(1.0)
        val height = (y1 - y0).coerceAtLeast(1.0)
        val x = centerX - scene.width / 2
        val y = centerY - scene.height / 2
        require(x in -16384.0..16384.0 && y in -16384.0..16384.0 && width <= 4096 && height <= 4096) {
            "Graphic exceeds the editable scene bounds"
        }

        val paintedStroke = style.stroke.alpha() > 0 && style.strokeWidth > 0
        val scale = sqrt(abs(matrix.a * matrix.d - matrix.b * matrix.c))
        val stroke = if (paintedStroke) style.strokeWidth * scale else 0.0
        if (paintedStroke) {
            val lengthX = hypot(matrix.a, matrix.b)
            val lengthY = hypot(matrix.c, matrix.d)
            val dot = matrix.a * matrix.c + matrix.b * matrix.d
            if (abs(lengthX - lengthY) > 0.0001 || abs(dot) > 0.0001) {
                diagnostics.add("$label: transformed stroke width is approximated")
            }
            if (stroke > 128) diagnostics.add("$label: stroke is limited to 128 pixels")
            if (style.dash * scale > 1024) diagnostics.add("$label: dash length is limited to 1024 pixels")
        }
        val centered = mapped.map { it.transformed(SvgTransform.translate(-centerX, -centerY)) }
        val contours = centered.editableContours()
        val path = if (contours == null) centered.svgText().also {
            require(it.length <= 60_000) { "Normalized SVG path is too long" }
            diagnostics.add("$label: path exceeds the editable-node limit and is kept as a vector outline")
        } else null
        return Layer(
            name = (node.attrs["data-aevix-name"] ?: node.attrs["id"]?.takeIf(String::isNotBlank) ?: node.name).take(120),
            kind = Kind.VECTOR,
            outUs = scene.durationUs,
            x = x.toFloat(), y = y.toFloat(), width = width.toFloat(), height = height.toFloat(),
            opacity = style.opacity.toFloat(),
            color = style.fill.withOpacity(style.fillOpacity),
            vector = VectorArt(
                contours = contours.orEmpty(), svgPath = path, fillRule = style.fillRule,
                strokeWidth = stroke.coerceIn(0.0, 128.0).toFloat(),
                strokeColor = style.stroke.withOpacity(style.strokeOpacity),
                cap = style.cap, join = style.join,
                dash = (style.dash * scale).coerceIn(0.0, 1024.0).toFloat(),
            ),
        )
    }
}

private const val MAX_SVG_BYTES = 2L * 1024 * 1024
private val SVG_NAMESPACES = setOf("", "http://www.w3.org/2000/svg")
private val GRAPHICS = setOf("path", "rect", "circle", "ellipse", "line", "polyline", "polygon")
private val STYLE_KEYS = setOf(
    "color", "fill", "fill-opacity", "fill-rule", "stroke", "stroke-opacity", "stroke-width",
    "stroke-linecap", "stroke-linejoin", "stroke-dasharray", "stroke-miterlimit", "opacity", "display", "visibility",
)
private val GEOMETRY_KEYS = mapOf(
    "svg" to setOf("viewBox", "width", "height", "preserveAspectRatio", "version"),
    "g" to emptySet(),
    "path" to setOf("d"),
    "rect" to setOf("x", "y", "width", "height", "rx", "ry"),
    "circle" to setOf("cx", "cy", "r"),
    "ellipse" to setOf("cx", "cy", "rx", "ry"),
    "line" to setOf("x1", "y1", "x2", "y2"),
    "polygon" to setOf("points"),
    "polyline" to setOf("points"),
)

private class SvgDiagnostics {
    private val details = linkedSetOf<String>()
    private var extra = 0

    fun add(message: String) {
        if (details.size < 127) details += message.take(512) else extra++
    }

    fun finish(): List<String> = details.toList() +
        if (extra == 0) emptyList() else listOf("$extra additional SVG findings were omitted.")
}

private data class SvgStyle(
    val color: Int = 0xFF000000.toInt(),
    val fill: Int = 0xFF000000.toInt(),
    val stroke: Int = 0,
    val fillOpacity: Double = 1.0,
    val strokeOpacity: Double = 1.0,
    val strokeWidth: Double = 1.0,
    val fillRule: FillRule = FillRule.NONZERO,
    val cap: StrokeCap = StrokeCap.BUTT,
    val join: StrokeJoin = StrokeJoin.MITER,
    val dash: Double = 0.0,
    val opacity: Double = 1.0,
    val displayNone: Boolean = false,
    val visible: Boolean = true,
)

private fun parseStyle(node: XmlNode, inherited: SvgStyle, label: String, findings: SvgDiagnostics): SvgStyle {
    val attributes = node.attrs
    val allowed = GEOMETRY_KEYS.getValue(node.name) + STYLE_KEYS + setOf("id", "data-aevix-name", "transform", "style")
    attributes.keys.filterNot { it in allowed }.forEach { findings.add("$label: unsupported attribute @$it") }
    val values = attributes.filterKeys { it in STYLE_KEYS }.toMutableMap()
    attributes["style"]?.splitToSequence(';')?.map(String::trim)?.filter(String::isNotEmpty)?.forEach { declaration ->
        val key = declaration.substringBefore(':').trim()
        if (':' !in declaration || key !in STYLE_KEYS || "!important" in declaration) {
            findings.add("$label: unsupported inline style ${declaration.take(100)}")
        } else values[key] = declaration.substringAfter(':').trim()
    }
    fun value(key: String) = values[key]?.trim()?.takeUnless { it == "inherit" }
    fun opacity(key: String, default: Double) = value(key)?.let {
        (if (it.endsWith('%')) svgLength(it.dropLast(1)) / 100.0 else svgLength(it)).coerceIn(0.0, 1.0)
    } ?: default
    fun <T> option(key: String, original: T, choices: Map<String, T>): T =
        value(key)?.let { choices[it] ?: throw IllegalArgumentException("Unsupported $key value ${it.take(100)}") } ?: original

    val color = value("color")?.let { paintColor(it, inherited.color) } ?: inherited.color
    val dash = value("stroke-dasharray")?.let {
        if (it == "none") 0.0 else {
            val pattern = svgNumbers(it, 64)
            require(pattern.isNotEmpty() && pattern.all { length -> length >= 0 }) { "Invalid stroke dashes" }
            if (pattern.all { length -> length == pattern.first() }) pattern.first()
            else {
                findings.add("$label: unequal stroke dashes are omitted")
                0.0
            }
        }
    } ?: inherited.dash
    if (value("stroke-miterlimit")?.let(::svgLength)?.let { it != 4.0 } == true) {
        findings.add("$label: custom miter limit is omitted")
    }
    return SvgStyle(
        color = color,
        fill = value("fill")?.let { paintColor(it, color) } ?: inherited.fill,
        stroke = value("stroke")?.let { paintColor(it, color) } ?: inherited.stroke,
        fillOpacity = opacity("fill-opacity", inherited.fillOpacity),
        strokeOpacity = opacity("stroke-opacity", inherited.strokeOpacity),
        strokeWidth = value("stroke-width")?.let(::svgLength)?.also {
            require(it >= 0) { "Invalid negative stroke width" }
        } ?: inherited.strokeWidth,
        fillRule = option("fill-rule", inherited.fillRule, mapOf("nonzero" to FillRule.NONZERO, "evenodd" to FillRule.EVENODD)),
        cap = option("stroke-linecap", inherited.cap, mapOf("butt" to StrokeCap.BUTT, "round" to StrokeCap.ROUND, "square" to StrokeCap.SQUARE)),
        join = option("stroke-linejoin", inherited.join, mapOf("miter" to StrokeJoin.MITER, "round" to StrokeJoin.ROUND, "bevel" to StrokeJoin.BEVEL)),
        dash = dash,
        opacity = inherited.opacity * opacity("opacity", 1.0),
        displayNone = inherited.displayNone || value("display") == "none",
        visible = option("visibility", inherited.visible, mapOf("hidden" to false, "visible" to true, "collapse" to false)),
    )
}

private fun viewport(root: XmlNode, scene: Scene, findings: SvgDiagnostics): SvgTransform {
    val bounds = root.attrs["viewBox"]?.let { svgNumbers(it, 4) }
    require(bounds == null || bounds.size == 4 && bounds[2] > 0 && bounds[3] > 0) { "Invalid SVG viewBox" }
    fun length(key: String, fallback: Double): Double {
        val raw = root.attrs[key] ?: return fallback
        if (!raw.trim().endsWith('%')) return svgLength(raw).also { require(it > 0) { "Invalid SVG viewport dimensions" } }
        findings.add("<svg>: percentage $key uses the project viewport")
        return svgLength(raw.trim().dropLast(1)) * (if (key == "width") scene.width else scene.height) / 100
    }
    val width = length("width", bounds?.get(2) ?: 300.0)
    val height = length("height", bounds?.get(3) ?: 150.0)
    require(width > 0 && height > 0) { "Invalid SVG viewport dimensions" }
    val fit = minOf(scene.width / width, scene.height / height)
    val toScene = SvgTransform.translate((scene.width - width * fit) / 2, (scene.height - height * fit) / 2) *
        SvgTransform.scale(fit, fit)
    if (bounds == null) return toScene
    val scaleX = width / bounds[2]
    val scaleY = height / bounds[3]
    val viewOrigin = SvgTransform.translate(-bounds[0], -bounds[1])
    val aspect = root.attrs["preserveAspectRatio"]?.trim()?.split(Regex("\\s+")) ?: listOf("xMidYMid", "meet")
    if (aspect.first() == "none") return toScene * SvgTransform.scale(scaleX, scaleY) * viewOrigin
    val alignment = Regex("x(Min|Mid|Max)Y(Min|Mid|Max)").matchEntire(aspect.first())
    val mode = aspect.getOrElse(1) { "meet" }
    require(alignment != null && aspect.size in 1..2 && mode in setOf("meet", "slice")) { "Unsupported preserveAspectRatio value" }
    val viewScale = if (mode == "meet") minOf(scaleX, scaleY) else maxOf(scaleX, scaleY)
    if (mode == "slice") findings.add("<svg>: slice alignment is imported without a viewport clipping mask")
    fun align(name: String) = when (name) { "Min" -> 0.0; "Mid" -> 0.5; else -> 1.0 }
    return toScene * SvgTransform.translate(
        (width - bounds[2] * viewScale) * align(alignment.groupValues[1]),
        (height - bounds[3] * viewScale) * align(alignment.groupValues[2]),
    ) * SvgTransform.scale(viewScale, viewScale) * viewOrigin
}

private val CSS_COLORS = mapOf(
    "black" to 0x000000, "white" to 0xffffff, "red" to 0xff0000, "green" to 0x008000,
    "blue" to 0x0000ff, "yellow" to 0xffff00, "orange" to 0xffa500, "rebeccapurple" to 0x663399,
    "purple" to 0x800080, "lime" to 0x00ff00, "aqua" to 0x00ffff, "teal" to 0x008080, "navy" to 0x000080,
    "gray" to 0x808080, "grey" to 0x808080, "silver" to 0xc0c0c0, "maroon" to 0x800000,
    "fuchsia" to 0xff00ff, "olive" to 0x808000, "magenta" to 0xff00ff, "cyan" to 0x00ffff,
)

private fun paintColor(input: String, inherited: Int): Int {
    val paint = input.trim().lowercase()
    if (paint == "none" || paint == "transparent") return 0
    if (paint == "currentcolor") return inherited
    CSS_COLORS[paint]?.let { return 0xFF000000.toInt() or it }
    val hex = paint.removePrefix("#")
    if (paint.startsWith('#') && hex.length in setOf(3, 4, 6, 8) && hex.all { it in "0123456789abcdef" }) {
        val full = if (hex.length <= 4) hex.map { "$it$it" }.joinToString("") else hex
        val color = full.substring(0, 6).toInt(16)
        return color or ((full.substring(6).takeIf(String::isNotEmpty)?.toInt(16) ?: 255) shl 24)
    }
    if (paint.startsWith("rgb(") || paint.startsWith("rgba(")) {
        val args = paint.substringAfter('(').takeIf { it.endsWith(')') }?.dropLast(1)
            ?.trim()?.split(Regex("[,/\\s]+")).orEmpty()
        require(args.size in 3..4) { "Invalid CSS RGB color" }
        fun component(text: String, max: Double): Int =
            (if (text.endsWith('%')) svgLength(text.dropLast(1)) * 2.55 else svgLength(text) * max)
                .coerceIn(0.0, 255.0).roundToInt()
        return (args.getOrNull(3)?.let { component(it, 255.0) } ?: 255) shl 24 or
            (component(args[0], 1.0) shl 16) or (component(args[1], 1.0) shl 8) or component(args[2], 1.0)
    }
    throw IllegalArgumentException("Unsupported paint value ${input.take(100)}")
}

private fun svgLength(text: String): Double = svgNumbers(text.trim().removeSuffix("px"), 1).singleOrNull()
    ?: throw IllegalArgumentException("Invalid SVG length ${text.take(100)}")

private fun rectangle(x: Double, y: Double, w: Double, h: Double, cornerX: Double, cornerY: Double): String {
    require(w > 0 && h > 0 && cornerX >= 0 && cornerY >= 0) { "Invalid rectangle dimensions" }
    val rx = minOf(cornerX, w / 2)
    val ry = minOf(cornerY, h / 2)
    if (rx == 0.0 || ry == 0.0) return "M$x,$y h$w v$h h${-w} Z"
    return "M${x + rx},$y h${w - 2 * rx} a$rx,$ry 0 0 1 $rx,$ry v${h - 2 * ry} " +
        "a$rx,$ry 0 0 1 ${-rx},$ry h${-w + 2 * rx} a$rx,$ry 0 0 1 ${-rx},${-ry} " +
        "v${-h + 2 * ry} a$rx,$ry 0 0 1 $rx,${-ry} Z"
}

private fun ellipse(x: Double, y: Double, rx: Double, ry: Double): String {
    require(rx > 0 && ry > 0) { "Invalid ellipse dimensions" }
    return "M${x + rx},$y A$rx,$ry 0 1 1 ${x - rx},$y A$rx,$ry 0 1 1 ${x + rx},$y Z"
}

private fun vectorSvg(art: VectorArt): String = buildString {
    art.svgPath?.takeIf(String::isNotBlank)?.let { append(parseSvgPath(it).svgText()); append(' ') }
    for (contour in art.contours) {
        val points = contour.nodes
        fun p(value: Point) = "${value.x},${value.y}"
        append("M${p(points.first().at)}")
        val edges = if (contour.closed) points.size else points.lastIndex
        for (edge in 0..<edges) {
            val start = points[edge]
            val end = points[(edge + 1) % points.size]
            if (start.to == start.at && end.from == end.at) append(" L${p(end.at)}")
            else append(" C${p(start.to)} ${p(end.from)} ${p(end.at)}")
        }
        if (contour.closed) append('Z')
        append(' ')
    }
}

private fun presetSvg(shape: String, width: Double, height: Double): String {
    val x = width / 2
    val y = height / 2
    return when {
        shape == "ellipse" -> ellipse(0.0, 0.0, x, y)
        shape == "rectangle" -> rectangle(-x, -y, width, height, 0.0, 0.0)
        shape == "rounded" -> rectangle(-x, -y, width, height, x * 0.25, y * 0.25)
        shape == "heart" -> "M0,$y C${-1.7 * x},0 ${-x},${-1.5 * y} 0,${-0.58 * y} " +
            "C$x,${-1.5 * y} ${1.7 * x},0 0,$y Z"
        shape.startsWith("polygon-") || shape.startsWith("star-") || shape.startsWith("burst-") -> {
            val corners = shape.substringAfter('-').toIntOrNull()?.coerceIn(3, 24) ?: 5
            val star = !shape.startsWith("polygon-")
            val count = if (star) corners * 2 else corners
            buildString {
                repeat(count) { index ->
                    val angle = 2 * PI * index / count - PI / 2
                    val inner = if (star && index % 2 == 1) if (shape.startsWith("burst-")) 0.8 else 0.44 else 1.0
                    append(if (index == 0) 'M' else 'L')
                    append(svPair(cos(angle) * x * inner, sin(angle) * y * inner))
                }
                append('Z')
            }
        }
        else -> {
            val outline = when (shape) {
                "cross" -> "M-.35,-1H.35V-.35H1V.35H.35V1H-.35V.35H-1V-.35H-.35Z"
                "arrow" -> "M-1,-.35H.05V-1L1,0L.05,1V.35H-1Z"
                "bolt" -> "M.15,-1L-.78,.15H-.12L-.35,1L.78,-.2H.14L.5,-1Z"
                "chevron" -> "M-1,-.7L0,.05L1,-.7V.2L0,.95L-1,.2Z"
                else -> throw IllegalArgumentException("Unsupported shape $shape")
            }
            parseSvgPath(outline).map { it.transformed(SvgTransform.scale(x, y)) }.svgText()
        }
    }
}

private fun svPair(x: Double, y: Double) = "${svgNumber(x)},${svgNumber(y)}"

private fun Int.alpha() = (ushr(24)) / 255.0
private fun Int.withOpacity(opacity: Double) = (this and 0xffffff) or ((alpha() * 255 * opacity).roundToInt() shl 24)

private fun StringBuilder.appendPaint(property: String, color: Int, alphaProperty: String = "$property-opacity") {
    val swatch = (color and 0xffffff).toString(16).padStart(6, '0')
    if (color.alpha() == 0.0 && property != "stop-color") append("""$property="none" """)
    else {
        append("""$property="#$swatch" """)
        if (color.alpha() < 1.0) append("""$alphaProperty="${svgNumber(color.alpha())}" """)
    }
}

private fun escapeXml(value: String): String = buildString(value.length) {
    for (character in value) append(when (character) {
        '&' -> "&amp;"
        '"' -> "&quot;"
        '<' -> "&lt;"
        '>' -> "&gt;"
        '\n' -> "&#10;"
        '\r' -> "&#13;"
        '\t' -> "&#9;"
        in '\u0000'..'\u001f', '\ufffe', '\uffff' -> "\ufffd"
        else -> character.toString()
    })
}

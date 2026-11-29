package com.aevix.editor

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

internal data class SvgPoint(val x: Double, val y: Double) {
    operator fun plus(other: SvgPoint) = SvgPoint(x + other.x, y + other.y)
    operator fun minus(other: SvgPoint) = SvgPoint(x - other.x, y - other.y)
    operator fun times(scale: Double) = SvgPoint(x * scale, y * scale)
    fun toScenePoint() = Point(x.toFloat(), y.toFloat())
}

internal data class SvgTransform(
    val a: Double = 1.0,
    val b: Double = 0.0,
    val c: Double = 0.0,
    val d: Double = 1.0,
    val e: Double = 0.0,
    val f: Double = 0.0,
) {
    fun map(point: SvgPoint) = SvgPoint(a * point.x + c * point.y + e, b * point.x + d * point.y + f)
    operator fun times(right: SvgTransform) = SvgTransform(
        a * right.a + c * right.b, b * right.a + d * right.b,
        a * right.c + c * right.d, b * right.c + d * right.d,
        a * right.e + c * right.f + e, b * right.e + d * right.f + f,
    )
    fun encode() = listOf(a, b, c, d, e, f).joinToString(" ", "matrix(", ")", transform = ::svgNumber)

    companion object {
        fun translate(x: Double, y: Double) = SvgTransform(e = x, f = y)
        fun scale(x: Double, y: Double) = SvgTransform(a = x, d = y)
        fun rotate(angle: Double): SvgTransform {
            val radians = Math.toRadians(angle)
            val cosine = cos(radians)
            val sine = sin(radians)
            return SvgTransform(cosine, sine, -sine, cosine)
        }
        fun skewX(angle: Double) = SvgTransform(c = tan(Math.toRadians(angle)))
    }
}

internal data class SvgCommand(val name: Char, val points: List<SvgPoint> = emptyList()) {
    fun transformed(matrix: SvgTransform) = copy(points = points.map(matrix::map))
}

internal data class SvgBounds(val x0: Double, val y0: Double, val x1: Double, val y1: Double)

internal fun List<SvgCommand>.bounds(): SvgBounds {
    var x0 = Double.POSITIVE_INFINITY
    var y0 = Double.POSITIVE_INFINITY
    var x1 = Double.NEGATIVE_INFINITY
    var y1 = Double.NEGATIVE_INFINITY
    var start = SvgPoint(0.0, 0.0)
    var current = start
    fun include(point: SvgPoint) {
        require(point.x.isFinite() && point.y.isFinite()) { "Nonfinite path bounds" }
        x0 = minOf(x0, point.x)
        x1 = maxOf(x1, point.x)
        y0 = minOf(y0, point.y)
        y1 = maxOf(y1, point.y)
    }
    for ((name, points) in this) {
        if (name == 'M') {
            current = points[0]
            start = current
            continue
        }
        val end = if (name == 'Z') start else points.last()
        include(current)
        include(end)
        when (name) {
            'Q' -> {
                val middle = points[0]
                val extrema = listOf(
                    quadraticExtremum(current.x, middle.x, end.x),
                    quadraticExtremum(current.y, middle.y, end.y),
                )
                for (t in extrema) if (t > 0 && t < 1) {
                    val s = 1 - t
                    include(current * (s * s) + middle * (2 * s * t) + end * (t * t))
                }
            }
            'C' -> {
                val first = points[0]
                val last = points[1]
                val extrema = cubicExtrema(current.x, first.x, last.x, end.x) +
                    cubicExtrema(current.y, first.y, last.y, end.y)
                for (t in extrema) if (t > 0 && t < 1) {
                    val s = 1 - t
                    include(current * (s * s * s) + first * (3 * s * s * t) + last * (3 * s * t * t) + end * (t * t * t))
                }
            }
        }
        current = end
    }
    return SvgBounds(x0, y0, x1, y1)
}

private fun quadraticExtremum(a: Double, b: Double, c: Double): Double =
    (a - b) / (a - 2 * b + c)

private fun cubicExtrema(a: Double, b: Double, c: Double, d: Double): List<Double> {
    val quadratic = -a + 3 * b - 3 * c + d
    val linear = 2 * (a - 2 * b + c)
    val constant = b - a
    if (abs(quadratic) < 1e-10) return listOf(-constant / linear)
    val discriminant = linear * linear - 4 * quadratic * constant
    if (discriminant < 0) return emptyList()
    val root = sqrt(discriminant)
    return listOf((-linear - root) / (2 * quadratic), (-linear + root) / (2 * quadratic))
}

internal fun List<SvgCommand>.svgText(): String = joinToString(" ") { command ->
    command.name + command.points.joinToString(" ") { point -> "${svgNumber(point.x)},${svgNumber(point.y)}" }
}

internal fun svgNumber(value: Double): String =
    if (abs(value) < 0.00000001) "0" else value.toFloat().toString()

internal fun parseSvgTransform(text: String): SvgTransform {
    require(text.length <= 2048) { "SVG transform list is too long" }
    val function = Regex("([A-Za-z]+)\\s*\\(([^()]*)\\)")
    val separators = Regex("[\\s,]*")
    var position = 0
    var result = SvgTransform()
    for (match in function.findAll(text)) {
        require(separators.matches(text.substring(position, match.range.first))) { "Invalid SVG transform list" }
        val args = svgNumbers(match.groupValues[2], 6)
        val next = when (val name = match.groupValues[1]) {
            "matrix" -> {
                require(args.size == 6) { "matrix needs six values" }
                SvgTransform(args[0], args[1], args[2], args[3], args[4], args[5])
            }
            "translate" -> {
                require(args.size in 1..2) { "translate needs one or two values" }
                SvgTransform.translate(args[0], args.getOrElse(1) { 0.0 })
            }
            "scale" -> {
                require(args.size in 1..2) { "scale needs one or two values" }
                SvgTransform.scale(args[0], args.getOrElse(1) { args[0] })
            }
            "rotate" -> {
                require(args.size == 1 || args.size == 3) { "rotate needs one or three values" }
                val rotation = SvgTransform.rotate(args[0])
                if (args.size == 1) rotation else
                    SvgTransform.translate(args[1], args[2]) * rotation * SvgTransform.translate(-args[1], -args[2])
            }
            "skewX", "skewY" -> {
                require(args.size == 1 && abs(args[0] % 180) != 90.0) { "Invalid skew angle" }
                if (name == "skewX") SvgTransform.skewX(args[0]) else SvgTransform(b = tan(Math.toRadians(args[0])))
            }
            else -> throw IllegalArgumentException("Unsupported SVG transform $name")
        }
        result *= next
        position = match.range.last + 1
    }
    require(separators.matches(text.substring(position))) { "Invalid SVG transform list" }
    return result
}

internal fun svgNumbers(text: String, limit: Int): List<Double> = buildList {
    val tokens = SvgTokens(text)
    while (tokens.next() != null) {
        require(size < limit) { "Too many SVG values" }
        add(tokens.number())
    }
}

internal fun parseSvgPath(data: String): List<SvgCommand> {
    require(data.length <= 60_000) { "SVG path is too long" }
    val tokens = SvgTokens(data)
    val result = mutableListOf<SvgCommand>()
    var command = ' '
    var previous = ' '
    var current = SvgPoint(0.0, 0.0)
    var start = current
    var control = current
    fun add(name: Char, vararg points: SvgPoint) { result += SvgCommand(name, points.toList()) }

    while (true) {
        val next = tokens.next() ?: break
        if (next.isLetter()) command = tokens.command()
        require(command != ' ') { "SVG path is missing a command" }
        val letter = command.uppercaseChar()
        require(result.isNotEmpty() || letter == 'M') { "SVG path must begin with a move" }
        if (previous == 'Z' && letter != 'M' && letter != 'Z') add('M', current)
        fun point(): SvgPoint {
            val value = SvgPoint(tokens.number(), tokens.number())
            return if (command.isLowerCase()) current + value else value
        }
        when (letter) {
            'M' -> {
                current = point()
                start = current
                add('M', current)
                command = if (command.isLowerCase()) 'l' else 'L'
            }
            'L' -> {
                current = point()
                add('L', current)
            }
            'H', 'V' -> {
                val coordinate = tokens.number()
                current = if (letter == 'H') current.copy(x = coordinate + if (command.isLowerCase()) current.x else 0.0)
                    else current.copy(y = coordinate + if (command.isLowerCase()) current.y else 0.0)
                add('L', current)
            }
            'C', 'S' -> {
                val from = if (letter == 'C') point()
                    else if (previous == 'C' || previous == 'S') current * 2.0 - control else current
                val to = point()
                current = point()
                control = to
                add('C', from, to, current)
            }
            'Q', 'T' -> {
                val middle = if (letter == 'Q') point()
                    else if (previous == 'Q' || previous == 'T') current * 2.0 - control else current
                current = point()
                control = middle
                add('Q', middle, current)
            }
            'A' -> {
                val rx = tokens.number()
                val ry = tokens.number()
                val angle = tokens.number()
                val large = tokens.flag()
                val clockwise = tokens.flag()
                val end = point()
                result += svgArc(current, end, rx, ry, angle, large, clockwise)
                current = end
            }
            'Z' -> {
                current = start
                add('Z')
                command = ' '
            }
            else -> throw IllegalArgumentException("Unsupported SVG path command $command")
        }
        require(result.size <= 4096) { "SVG path has too many segments" }
        previous = letter
    }
    require(result.any { it.name in "LCQ" }) { "SVG path has no drawable segments" }
    return result
}

private class SvgTokens(private val contents: String) {
    private var index = 0

    fun next(): Char? {
        while (index < contents.length && (contents[index].isWhitespace() || contents[index] == ',')) index++
        return contents.getOrNull(index)
    }

    fun command(): Char {
        val command = requireNotNull(next()) { "Missing SVG path command" }
        index++
        return command
    }

    fun flag(): Boolean {
        val value = command()
        require(value == '0' || value == '1') { "SVG arc flag must be zero or one" }
        return value == '1'
    }

    fun number(): Double {
        next()
        val match = NUMBER.matchAt(contents, index) ?: throw IllegalArgumentException("Invalid or missing SVG number")
        index = match.range.last + 1
        val value = match.value.toDouble()
        require(value in -1e8..1e8) { "SVG number exceeds the coordinate limit" }
        return value
    }

    companion object {
        private val NUMBER = Regex("[-+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][-+]?[0-9]+)?")
    }
}

// SVG endpoint arcs become cubic Bézier segments of at most 90° each so arbitrary
// affine transforms and the editor's Bézier handles work on the same geometry.
private fun svgArc(
    from: SvgPoint,
    to: SvgPoint,
    widthRadius: Double,
    heightRadius: Double,
    rotation: Double,
    large: Boolean,
    clockwise: Boolean,
): List<SvgCommand> {
    if (from == to) return emptyList()
    var rx = abs(widthRadius)
    var ry = abs(heightRadius)
    if (rx < 1e-10 || ry < 1e-10) return listOf(SvgCommand('L', listOf(to)))
    val angle = Math.toRadians(rotation % 360.0)
    val cosine = cos(angle)
    val sine = sin(angle)
    val half = (from - to) * 0.5
    val x = (cosine * half.x + sine * half.y)
    val y = (-sine * half.x + cosine * half.y)
    val expansion = (x / rx) * (x / rx) + (y / ry) * (y / ry)
    if (expansion > 1.0) {
        val scale = sqrt(expansion)
        rx *= scale
        ry *= scale
    }
    val nx = x / rx
    val ny = y / ry
    val delta = nx * nx + ny * ny
    val sign = if (large == clockwise) -1.0 else 1.0
    val coefficient = sign * sqrt(((1.0 - delta) / delta).coerceAtLeast(0.0))
    val cx = coefficient * ny
    val cy = -coefficient * nx
    val center = (from + to) * 0.5 + SvgPoint(cosine * rx * cx - sine * ry * cy, sine * rx * cx + cosine * ry * cy)
    val start = atan2(ny - cy, nx - cx)
    val end = atan2(-ny - cy, -nx - cx)
    var span = end - start
    if (!clockwise && span > 0) span -= 2 * PI
    if (clockwise && span < 0) span += 2 * PI
    val count = ceil(abs(span) / (PI / 2)).toInt().coerceIn(1, 4)
    fun map(unit: SvgPoint): SvgPoint = center +
        SvgPoint(cosine * rx * unit.x - sine * ry * unit.y, sine * rx * unit.x + cosine * ry * unit.y)
    return List(count) { index ->
        val a = start + span * index / count
        val b = start + span * (index + 1) / count
        val tangent = (4.0 / 3.0) * tan((b - a) / 4.0)
        val first = SvgPoint(cos(a) - tangent * sin(a), sin(a) + tangent * cos(a))
        val last = SvgPoint(cos(b) + tangent * sin(b), sin(b) - tangent * cos(b))
        val endpoint = if (index == count - 1) to else map(SvgPoint(cos(b), sin(b)))
        SvgCommand('C', listOf(map(first), map(last), endpoint))
    }
}

internal fun List<SvgCommand>.editableContours(): List<Contour>? {
    if (any { command -> command.points.any { it.x !in -16384.0..16384.0 || it.y !in -16384.0..16384.0 } }) return null
    val result = mutableListOf<Contour>()
    val contour = mutableListOf<Node>()
    fun finish(closed: Boolean) {
        if (contour.isEmpty()) return
        if (closed && contour.size > 1 && contour.first().at == contour.last().at) {
            contour[0] = contour.first().copy(from = contour.removeAt(contour.lastIndex).from)
        }
        result += Contour(contour.toList(), closed)
        contour.clear()
    }
    for ((command, points) in this) {
        when (command) {
            'M' -> {
                finish(false)
                contour += Node(points[0].toScenePoint())
            }
            'L' -> contour += Node(points[0].toScenePoint())
            'C', 'Q' -> {
                val previous = contour.last()
                val end = points.last().toScenePoint()
                val first: Point
                val last: Point
                if (command == 'C') {
                    first = points[0].toScenePoint()
                    last = points[1].toScenePoint()
                } else {
                    val handle = points[0]
                    fun handleFrom(endpoint: Point): Point =
                        SvgPoint(endpoint.x.toDouble(), endpoint.y.toDouble()).let { (it + (handle - it) * (2.0 / 3.0)).toScenePoint() }
                    first = handleFrom(previous.at)
                    last = handleFrom(end)
                }
                contour[contour.lastIndex] = previous.copy(to = first)
                contour += Node(end, from = last)
            }
            'Z' -> finish(true)
        }
    }
    finish(false)
    return result.takeIf { it.size <= 64 && it.sumOf { contourItem -> contourItem.nodes.size } <= 4096 }
}

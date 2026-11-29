package com.aevix.editor

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PathMeasure
import androidx.core.graphics.PathParser
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

fun vectorPath(art: VectorArt): Path {
    val path = art.svgPath?.let(PathParser::createPathFromPathData) ?: Path()
    for (contour in art.contours) {
        val nodes = contour.nodes
        val start = nodes.first().at
        path.moveTo(start.x, start.y)
        val count = if (contour.closed) nodes.size else nodes.size - 1
        for (i in 0 until count) {
            val a = nodes[i]
            val b = nodes[(i + 1) % nodes.size]
            if (a.to == a.at && b.from == b.at) path.lineTo(b.at.x, b.at.y)
            else path.cubicTo(a.to.x, a.to.y, b.from.x, b.from.y, b.at.x, b.at.y)
        }
        if (contour.closed) path.close()
    }
    path.fillType = if (art.fillRule == FillRule.EVENODD) Path.FillType.EVEN_ODD else Path.FillType.WINDING
    return path
}

fun trimmedPath(path: Path, portion: Float): Path {
    if (portion >= 1f) return path
    val measure = PathMeasure(path, false)
    var total = 0f
    do { total += measure.length } while (measure.nextContour())
    measure.setPath(path, false)
    val result = Path()
    var remaining = total * portion.coerceAtLeast(0f)
    do {
        val length = measure.length
        if (remaining <= 0f) break
        measure.getSegment(0f, minOf(length, remaining), result, true)
        remaining -= length
    } while (measure.nextContour())
    return result
}

fun shapePath(shape: String, width: Float, height: Float, corner: Float? = null): Path {
    val x = width * 0.5f
    val y = height * 0.5f
    val path = Path()
    when {
        shape == "ellipse" -> path.addOval(-x, -y, x, y, Path.Direction.CW)
        shape == "rectangle" || shape == "rounded" -> {
            val radius = (corner ?: if (shape == "rounded") .25f else 0f).coerceIn(0f, 1f)
            path.addRoundRect(-x, -y, x, y, x * radius, y * radius, Path.Direction.CW)
        }
        shape.startsWith("polygon-") || shape.startsWith("star-") || shape.startsWith("burst-") -> {
            val n = shape.substringAfter('-').toIntOrNull()?.coerceIn(3, 24) ?: 5
            val star = !shape.startsWith("polygon-")
            val count = if (star) n * 2 else n
            for (i in 0 until count) {
                val angle = 2 * PI * i / count - PI / 2
                val inner = if (star && i % 2 == 1) if (shape.startsWith("burst-")) .8f else .44f else 1f
                val px = cos(angle).toFloat() * inner * x
                val py = sin(angle).toFloat() * inner * y
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()
        }
        shape == "heart" -> {
            path.moveTo(0f, y)
            path.cubicTo(-1.7f * x, 0f, -x, -1.5f * y, 0f, -.58f * y)
            path.cubicTo(x, -1.5f * y, 1.7f * x, 0f, 0f, y)
            path.close()
        }
        shape == "cross" || shape == "arrow" || shape == "bolt" || shape == "chevron" -> {
            val data = when (shape) {
                "cross" -> "M-.35,-1H.35V-.35H1V.35H.35V1H-.35V.35H-1V-.35H-.35Z"
                "arrow" -> "M-1,-.35H.05V-1L1,0L.05,1V.35H-1Z"
                "bolt" -> "M.15,-1L-.78,.15H-.12L-.35,1L.78,-.2H.14L.5,-1Z"
                else -> "M-1,-.7L0,.05L1,-.7V.2L0,.95L-1,.2Z"
            }
            path.addPath(PathParser.createPathFromPathData(data), Matrix().apply { setScale(x, y) })
        }
        else -> error("Unsupported vector shape: $shape")
    }
    return path
}

fun pathData(art: VectorArt): String = buildString {
    art.svgPath?.let { append(it); append(' ') }
    for (contour in art.contours) {
        val nodes = contour.nodes
        append("M${nodes.first().at.x},${nodes.first().at.y}")
        val count = if (contour.closed) nodes.size else nodes.size - 1
        for (i in 0 until count) {
            val a = nodes[i]
            val b = nodes[(i + 1) % nodes.size]
            if (a.to == a.at && b.from == b.at) append(" L${b.at.x},${b.at.y}")
            else append(" C${a.to.x},${a.to.y} ${b.from.x},${b.from.y} ${b.at.x},${b.at.y}")
        }
        if (contour.closed) append('Z')
        append(' ')
    }
}

fun morph(from: VectorArt, to: VectorArt, fraction: Float): VectorArt {
    require(from.svgPath == null && to.svgPath == null && from.contours.size == to.contours.size)
    val f = fraction.coerceIn(0f, 1f)
    fun interpolate(a: Point, b: Point) = Point(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
    return from.copy(contours = from.contours.zip(to.contours) { a, b ->
        require(a.closed == b.closed && a.nodes.size == b.nodes.size) { "Path topology must match" }
        a.copy(nodes = a.nodes.zip(b.nodes) { p, q ->
            Node(interpolate(p.at, q.at), interpolate(p.from, q.from), interpolate(p.to, q.to))
        })
    })
}

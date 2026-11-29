package com.aevix.editor

import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.abs
import kotlin.math.ceil

private enum class VectorMode(val title: String, val hint: String) {
    PEN("Pen", "Tap to add an anchor. Drag to shape the curve."),
    ANCHOR("Anchors", "Tap an anchor, then drag it or either Bézier handle."),
    FREEHAND("Freehand", "Drag to draw a new open path."),
}

internal enum class VectorControl { ANCHOR, INCOMING, OUTGOING }
internal enum class BooleanPath { UNION, INTERSECT, DIFFERENCE, XOR }

private fun Point.bounded() = Point(x.coerceIn(-16_384f, 16_384f), y.coerceIn(-16_384f, 16_384f))

internal fun moveVectorControl(node: Node, control: VectorControl, destination: Point): Node {
    val point = destination.bounded()
    return when (control) {
        VectorControl.ANCHOR -> {
            val dx = point.x - node.at.x
            val dy = point.y - node.at.y
            node.copy(at = point, from = Point(node.from.x + dx, node.from.y + dy).bounded(),
                to = Point(node.to.x + dx, node.to.y + dy).bounded())
        }
        VectorControl.INCOMING -> node.copy(from = point)
        VectorControl.OUTGOING -> node.copy(to = point)
    }
}

internal fun smoothVectorNode(anchor: Point, outgoing: Point) =
    Node(anchor, Point(2f * anchor.x - outgoing.x, 2f * anchor.y - outgoing.y).bounded(), outgoing.bounded())

internal fun combineContours(first: Contour, second: Contour, operation: BooleanPath): List<Contour> {
    require(first.closed && second.closed) { "Boolean operations require closed contours" }
    val a = vectorPath(VectorArt(contours = listOf(first)))
    val b = vectorPath(VectorArt(contours = listOf(second)))
    require(a.op(b, Path.Op.valueOf(operation.name))) { "Path operation failed" }
    return flattenedContours(a)
}

private fun flattenedContours(path: Path): List<Contour> {
    val measure = PathMeasure(path, false)
    val result = mutableListOf<Contour>()
    var totalNodes = 0
    do {
        val length = measure.length
        if (length <= 0f) continue
        val closed = measure.isClosed
        val steps = ceil(length / 1.25f).toInt().coerceIn(2, 512)
        val points = FloatArray(2)
        val nodes = (0..(if (closed) steps - 1 else steps)).mapNotNull {
            if (!measure.getPosTan(it * length / steps, points, null)) null else Node(Point(points[0], points[1]).bounded())
        }
        if (nodes.isNotEmpty()) {
            totalNodes += nodes.size
            result += Contour(nodes, closed)
        }
        require(result.size <= 64 && totalNodes <= 4096) { "Path result is too complex" }
    } while (measure.nextContour())
    return result
}

private data class VectorDraft(val art: VectorArt, val contour: Int = 0, val anchor: Int = -1) {
    val selectedContour get() = art.contours.getOrNull(contour)
    val selectedNode get() = selectedContour?.nodes?.getOrNull(anchor)

    fun replaceContour(next: Contour): VectorDraft {
        val paths = art.contours.toMutableList()
        if (contour in paths.indices) paths[contour] = next
        else if (paths.size < 64) paths += next
        else return this
        return copy(art = art.copy(contours = paths))
    }

    fun append(node: Node, newContour: Boolean = false): VectorDraft {
        if (art.contours.sumOf { it.nodes.size } >= 4096) return this
        val target = if (newContour || selectedContour?.closed == true) copy(contour = art.contours.size) else this
        val path = target.selectedContour ?: Contour(emptyList(), closed = false)
        val next = target.replaceContour(path.copy(nodes = path.nodes + node))
        return if (next == target) this else next.copy(anchor = path.nodes.size)
    }

    fun editNode(edit: (Node) -> Node): VectorDraft {
        val path = selectedContour ?: return this
        if (anchor !in path.nodes.indices) return this
        val nodes = path.nodes.toMutableList()
        nodes[anchor] = edit(nodes[anchor])
        return replaceContour(path.copy(nodes = nodes))
    }
}

private data class AnchorHit(val contour: Int, val node: Int, val control: VectorControl, val distance: Float)

private fun VectorDraft.hit(point: Point, radius: Float, handles: Boolean): AnchorHit? {
    if (handles) {
        selectedNode?.let { node ->
            val handle = listOf(VectorControl.INCOMING to node.from, VectorControl.OUTGOING to node.to)
                .filter { (_, position) -> position != node.at }
                .map { (control, position) -> AnchorHit(contour, anchor, control, point.distanceSquared(position)) }
                .minByOrNull(AnchorHit::distance)
            if (handle != null && handle.distance < radius * radius && handle.distance < point.distanceSquared(node.at)) return handle
        }
    }
    var nearest: AnchorHit? = null
    art.contours.forEachIndexed { contourIndex, path ->
        path.nodes.forEachIndexed { index, node ->
            val distance = point.distanceSquared(node.at)
            if (distance < (nearest?.distance ?: radius * radius)) {
                nearest = AnchorHit(contourIndex, index, VectorControl.ANCHOR, distance)
            }
        }
    }
    return nearest
}

private fun Point.distanceSquared(other: Point): Float {
    val dx = x - other.x
    val dy = y - other.y
    return dx * dx + dy * dy
}

@Composable
internal fun VectorDialog(scene: Scene, layer: Layer?, dismiss: () -> Unit, apply: (Layer) -> Unit) {
    val defaultSide = minOf(scene.width, scene.height) * .72f
    val base = remember(scene.id, layer?.id) {
        layer ?: Layer(name = "Vector path", kind = Kind.VECTOR, width = defaultSide, height = defaultSide,
            outUs = scene.durationUs, color = 0x3842E0CD, vector = VectorArt(strokeWidth = 4f, strokeColor = Accent.toArgb()))
    }
    var draft by remember(base.id) { mutableStateOf(VectorDraft(base.vector)) }
    var mode by remember(base.id) { mutableStateOf(VectorMode.PEN) }
    var undo by remember(base.id) { mutableStateOf(emptyList<VectorDraft>()) }
    var redo by remember(base.id) { mutableStateOf(emptyList<VectorDraft>()) }
    var message by remember(base.id) { mutableStateOf<String?>(null) }
    val art = draft.art
    val contour = draft.selectedContour
    val selectedNode = draft.selectedNode
    val compactSvg = art.svgPath != null
    val viewport = remember(base) {
        val bounds = RectF()
        @Suppress("DEPRECATION")
        vectorPath(base.vector).computeBounds(bounds, true)
        maxOf(base.width, base.height, 2f * maxOf(abs(bounds.left), abs(bounds.right), abs(bounds.top), abs(bounds.bottom))) * 1.16f
    }
    fun withinArtwork(point: Point) = Point(
        point.x.coerceIn(-base.width / 2f, base.width / 2f),
        point.y.coerceIn(-base.height / 2f, base.height / 2f),
    )

    fun record(before: VectorDraft) {
        if (before.art == draft.art) return
        undo = (undo + before).takeLast(24)
        redo = emptyList()
        message = null
    }
    fun change(next: VectorDraft) {
        val last = draft
        draft = next
        record(last)
    }

    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Base, contentColor = Ink) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).background(Panel).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Action("Cancel", onClick = dismiss)
                    Text("Vector studio", Modifier.weight(1f).padding(horizontal = 4.dp), fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Action("Apply", art.svgPath != null || art.contours.any { it.nodes.size >= 2 }, selected = true) {
                        apply(base.copy(vector = art.copy(contours = art.contours.filter { it.nodes.size >= 2 })))
                    }
                }
                Rule()
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    for (tool in VectorMode.entries) Action(tool.title, !compactSvg, mode == tool) { mode = tool }
                    Action("Undo", undo.isNotEmpty()) {
                        val next = undo.lastOrNull() ?: return@Action
                        redo = redo + draft
                        undo = undo.dropLast(1)
                        draft = next
                    }
                    Action("Redo", redo.isNotEmpty()) {
                        val next = redo.lastOrNull() ?: return@Action
                        undo = undo + draft
                        redo = redo.dropLast(1)
                        draft = next
                    }
                }
                Canvas(
                    Modifier.fillMaxWidth().weight(1f).background(Base)
                        .semantics { contentDescription = "Vector drawing surface. " + mode.hint }
                        .pointerInput(mode, viewport, compactSvg) {
                            if (compactSvg || mode == VectorMode.FREEHAND) return@pointerInput
                            detectTapGestures { pos ->
                                val scale = minOf(size.width, size.height).coerceAtLeast(1) / viewport
                                val p = Point((pos.x - size.width / 2f) / scale, (pos.y - size.height / 2f) / scale).bounded()
                                if (mode == VectorMode.PEN) change(draft.append(Node(withinArtwork(p))))
                                else draft = draft.hit(p, 16.dp.toPx() / scale, false)?.let {
                                    draft.copy(contour = it.contour, anchor = it.node)
                                } ?: draft.copy(anchor = -1)
                            }
                        }
                        .pointerInput(mode, viewport, compactSvg) {
                            if (compactSvg) return@pointerInput
                            fun scale() = minOf(size.width, size.height).coerceAtLeast(1) / viewport
                            fun point(pos: Offset) =
                                Point((pos.x - size.width / 2f) / scale(), (pos.y - size.height / 2f) / scale()).bounded()
                            var start: VectorDraft? = null
                            var hit: AnchorHit? = null
                            var last: Point? = null
                            detectDragGestures(
                                onDragStart = { down ->
                                    start = draft
                                    val at = point(down)
                                    last = at
                                    when (mode) {
                                        VectorMode.PEN -> draft = draft.append(Node(withinArtwork(at)))
                                        VectorMode.FREEHAND -> draft = draft.append(Node(withinArtwork(at)), newContour = true)
                                        VectorMode.ANCHOR -> {
                                            hit = draft.hit(at, 16.dp.toPx() / scale(), handles = true)
                                            hit?.let { draft = draft.copy(contour = it.contour, anchor = it.node) }
                                        }
                                    }
                                },
                                onDragCancel = {
                                    start?.let { draft = it }
                                    start = null
                                    hit = null
                                },
                                onDragEnd = {
                                    start?.let(::record)
                                    start = null
                                    hit = null
                                },
                            ) { pointer, _ ->
                                val before = start ?: return@detectDragGestures
                                val destination = point(pointer.position)
                                when (mode) {
                                    VectorMode.PEN -> if (draft.art != before.art) {
                                        draft = draft.editNode { node -> smoothVectorNode(node.at, destination) }
                                    }
                                    VectorMode.FREEHAND -> if (draft.art != before.art &&
                                        last?.distanceSquared(destination)?.let { it >= (2.dp.toPx() / scale()) * (2.dp.toPx() / scale()) } == true
                                    ) {
                                        val bounded = withinArtwork(destination)
                                        if (draft.selectedNode?.at != bounded) draft = draft.append(Node(bounded))
                                        last = destination
                                    }
                                    VectorMode.ANCHOR -> hit?.let { target ->
                                        draft = draft.editNode {
                                            val point = if (target.control == VectorControl.ANCHOR) withinArtwork(destination) else destination
                                            moveVectorControl(it, target.control, point)
                                        }
                                    }
                                }
                                pointer.consume()
                            }
                        },
                ) {
                    val scale = minOf(size.width, size.height).coerceAtLeast(1f) / viewport
                    val step = viewport * scale / 8f
                    var x = center.x % step
                    var y = center.y % step
                    while (x < size.width) {
                        drawLine(Line.copy(alpha = .7f), Offset(x, 0f), Offset(x, size.height))
                        x += step
                    }
                    while (y < size.height) {
                        drawLine(Line.copy(alpha = .7f), Offset(0f, y), Offset(size.width, y))
                        y += step
                    }
                    val outline = Size(base.width * scale, base.height * scale)
                    drawRect(Muted.copy(alpha = .5f), topLeft = center - Offset(outline.width / 2f, outline.height / 2f),
                        size = outline, style = Stroke(width = 1.dp.toPx()))
                    val path = vectorPath(art)
                    val margin = maxOf(2f, art.strokeWidth * 2f) * scale
                    clipRect(center.x - outline.width / 2f - margin, center.y - outline.height / 2f - margin,
                        center.x + outline.width / 2f + margin, center.y + outline.height / 2f + margin) {
                        drawIntoCanvas {
                            val canvas = it.nativeCanvas
                            canvas.save()
                            canvas.translate(center.x, center.y)
                            canvas.scale(scale, scale)
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = base.color }
                            if (art.stops.size >= 2 && base.fill in setOf(FillMode.AUTO, FillMode.LINEAR, FillMode.RADIAL)) {
                                val colors = art.stops.map(Stop::color).toIntArray()
                                val offsets = art.stops.map(Stop::offset).toFloatArray()
                                paint.shader = if (base.fill == FillMode.RADIAL) {
                                    RadialGradient(0f, 0f, maxOf(base.width, base.height) / 2f, colors, offsets, Shader.TileMode.CLAMP)
                                } else {
                                    LinearGradient(-base.width / 2, 0f, base.width / 2, 0f, colors, offsets, Shader.TileMode.CLAMP)
                                }
                            }
                            if (base.fill != FillMode.NONE && base.fill != FillMode.MEDIA) canvas.drawPath(path, paint)
                            paint.shader = null
                            paint.color = if (art.strokeWidth > 0f) art.strokeColor else Accent.toArgb()
                            paint.style = Paint.Style.STROKE
                            paint.strokeWidth = if (art.strokeWidth > 0f) art.strokeWidth else 1.dp.toPx() / scale
                            paint.strokeCap = Paint.Cap.valueOf(art.cap.name)
                            paint.strokeJoin = Paint.Join.valueOf(art.join.name)
                            if (art.dash > 0f) paint.pathEffect = DashPathEffect(floatArrayOf(art.dash, art.dash), 0f)
                            canvas.drawPath(path, paint)
                            canvas.restore()
                        }
                    }
                    fun position(point: Point) = center + Offset(point.x * scale, point.y * scale)
                    art.contours.forEachIndexed { contourIndex, segment ->
                        segment.nodes.forEachIndexed { nodeIndex, node ->
                            val selected = contourIndex == draft.contour && nodeIndex == draft.anchor
                            val origin = position(node.at)
                            if (selected) {
                                listOf(node.from, node.to).filterNot { it == node.at }.forEach { tangent ->
                                    val end = position(tangent)
                                    drawLine(Accent.copy(alpha = .75f), origin, end, 1.dp.toPx())
                                    drawCircle(Base, 5.dp.toPx(), end)
                                    drawCircle(Accent, 5.dp.toPx(), end, style = Stroke(1.5.dp.toPx()))
                                }
                            }
                            drawCircle(if (selected) Accent else Ink, (if (selected) 5 else 3).dp.toPx(), origin)
                        }
                    }
                }
                Rule()
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 180.dp).background(Panel).verticalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Text(message ?: if (compactSvg) "Convert this SVG to edit individual anchors." else mode.hint,
                        color = Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
                    if (compactSvg) {
                        Action("Convert SVG to anchors") {
                            runCatching { flattenedContours(vectorPath(art)) }.onSuccess {
                                change(VectorDraft(art.copy(contours = it, svgPath = null)))
                                message = "SVG curves were sampled into straight segments."
                            }.onFailure { message = it.message }
                        }
                    } else {
                        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            Action("New path", art.contours.size < 64) {
                                draft = draft.copy(contour = art.contours.size, anchor = -1)
                                mode = VectorMode.PEN
                            }
                            if (art.contours.isNotEmpty()) Choice(
                                if (contour == null) "Paths" else "Path " + (draft.contour + 1),
                                art.contours.indices.map { "Path " + (it + 1) },
                            ) { draft = draft.copy(contour = it, anchor = -1) }
                            Action(if (contour?.closed == true) "Open path" else "Close path",
                                contour != null && (contour.closed || contour.nodes.size >= 3)) {
                                contour?.let { change(draft.replaceContour(it.copy(closed = !it.closed))) }
                            }
                            Choice(if (art.fillRule == FillRule.NONZERO) "Nonzero" else "Even–odd", listOf("Nonzero", "Even–odd")) {
                                change(draft.copy(art = art.copy(fillRule = FillRule.entries[it])))
                            }
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            if (selectedNode != null && contour != null) {
                                Action("Smooth anchor", contour.nodes.size >= 2) {
                                    val prior = contour.nodes.getOrNull(draft.anchor - 1) ?: contour.nodes.last().takeIf { contour.closed }
                                    val next = contour.nodes.getOrNull(draft.anchor + 1) ?: contour.nodes.first().takeIf { contour.closed }
                                    val from = prior?.at ?: selectedNode.at
                                    val to = next?.at ?: selectedNode.at
                                    change(draft.editNode { anchor -> smoothVectorNode(anchor.at,
                                        Point(anchor.at.x + (to.x - from.x) / 4f, anchor.at.y + (to.y - from.y) / 4f)) })
                                    mode = VectorMode.ANCHOR
                                }
                                Action("Corner") { change(draft.editNode { Node(it.at) }) }
                                Action("Delete anchor") {
                                    val nodes = contour.nodes.filterIndexed { index, _ -> index != draft.anchor }
                                    if (nodes.isEmpty()) {
                                        change(VectorDraft(art.copy(contours = art.contours.filterIndexed { index, _ -> index != draft.contour })))
                                    } else change(draft.replaceContour(contour.copy(nodes = nodes, closed = contour.closed && nodes.size >= 3))
                                        .copy(anchor = draft.anchor.coerceAtMost(nodes.lastIndex)))
                                }
                                Action("Split path", !contour.closed && draft.anchor in 1..<contour.nodes.lastIndex &&
                                    art.contours.size < 64 && art.contours.sumOf { it.nodes.size } < 4096) {
                                    val left = contour.copy(nodes = contour.nodes.take(draft.anchor + 1))
                                    val right = contour.copy(nodes = contour.nodes.drop(draft.anchor))
                                    val next = draft.replaceContour(left)
                                    change(next.copy(art = next.art.copy(contours = next.art.contours + right), anchor = -1))
                                }
                            }
                            if (art.contours.size == 2 && art.contours.none { it.closed }) {
                                Action("Join paths") {
                                    change(VectorDraft(art.copy(contours = listOf(Contour(art.contours.flatMap(Contour::nodes), false)))))
                                }
                            }
                            if (art.contours.size == 2 && art.contours.all { it.closed }) {
                                Choice("Combine paths", BooleanPath.entries.map { it.name.lowercase().replaceFirstChar(Char::titlecase) }) { index ->
                                    runCatching { combineContours(art.contours[0], art.contours[1], BooleanPath.entries[index]) }
                                        .onSuccess {
                                            change(VectorDraft(art.copy(contours = it)))
                                            message = "Combined path uses sampled anchors."
                                        }
                                        .onFailure { message = it.message }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

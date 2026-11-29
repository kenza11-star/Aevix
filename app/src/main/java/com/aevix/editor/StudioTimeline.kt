package com.aevix.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal fun layerTint(kind: Kind): Color = when (kind) {
    Kind.SHAPE, Kind.VECTOR -> Color(0xFF57C7D3)
    Kind.IMAGE, Kind.VIDEO -> Color(0xFF9EAEF5)
    Kind.AUDIO -> Color(0xFFED91B7)
    Kind.TEXT -> Color(0xFFF6C17F)
    Kind.NULL -> Color(0xFFADC0CA)
    Kind.SOLID -> Color(0xFF82D5A9)
}

private const val CURSOR_FRACTION = .37f

@Composable
internal fun StudioTimeline(scene: Scene, session: EditorSession, multi: Boolean, onSelect: (String) -> Unit,
                            onMulti: (String?) -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    var span by rememberSaveable { mutableFloatStateOf(1.3f) }
    val duration = scene.durationUs
    val time = session.playhead
    val window = maxOf(1f, duration * span)
    val layers = scene.layers.asReversed()
    val anchor = 86.dp
    val startFrame = scene.rate.time(1)
    Column(modifier.background(Base), verticalArrangement = Arrangement.Top) {
        Row(Modifier.fillMaxWidth().height(35.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(anchor).fillMaxHeight().background(Panel), contentAlignment = Alignment.CenterStart) {
                Box(Modifier.fillMaxSize().clickable { if (multi) session.selectAllLayers() else onMulti(null) }
                    .semantics { contentDescription = if (multi) "Select all layers" else "Multi-select layers" }
                    .padding(start = 9.dp), contentAlignment = Alignment.CenterStart) {
                    Meta(if (multi) "All" else "LAYERS", color = if (multi) Accent else Muted)
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                val stateTime by rememberUpdatedState(time)
                val stateWindow by rememberUpdatedState(window)
                Canvas(Modifier.matchParentSize().semantics { contentDescription = "Timeline ruler" }
                    .pointerInput(duration) {
                        detectTapGestures { session.seek((stateTime + (it.x - size.width * CURSOR_FRACTION) / size.width * stateWindow).roundToLong()) }
                    }
                    .pointerInput(duration) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var position = stateTime.toDouble()
                            var travel = 0f
                            var dragging = false
                            do {
                                val event = awaitPointerEvent()
                                val pan = event.calculatePan().x
                                travel += pan
                                val zoom = event.calculateZoom()
                                if (abs(travel) > viewConfiguration.touchSlop || abs(zoom - 1f) > .008f) dragging = true
                                if (dragging) {
                                    if (abs(zoom - 1f) > .002f) span = (span / zoom).coerceIn(.025f, 4f)
                                    position = (position - pan / size.width * stateWindow).coerceIn(0.0, duration.toDouble())
                                    session.seek(position.roundToLong())
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }) {
                    val interval = tickStep(window.toLong())
                    val anchorX = size.width * CURSOR_FRACTION
                    val from = (time - window * CURSOR_FRACTION).roundToLong().coerceAtLeast(0)
                    val first = from / interval * interval
                    for (i in 0..48) {
                        val tick = first + i * interval
                        if (tick > duration) break
                        val x = anchorX + (tick - time) / window * size.width
                        if (x > size.width) break
                        if (x >= 0) drawLine(Line, Offset(x, size.height - if (tick / interval % 4L == 0L) 12.dp.toPx() else 5.dp.toPx()), Offset(x, size.height))
                    }
                    drawLine(Accent, Offset(anchorX, 20.dp.toPx()), Offset(anchorX, size.height), 1.4.dp.toPx())
                }
                Meta(timecode(time), Modifier.offset(x = (maxWidth * CURSOR_FRACTION - 30.dp).coerceAtLeast(0.dp), y = 2.dp)
                    .background(Raised, CompactShape).padding(horizontal = 4.dp, vertical = 2.dp), Accent)
            }
            Box(Modifier.size(39.dp, 35.dp).clickable { span = if (span < .6f) 1.3f else span / 2 }
                .semantics { contentDescription = "Change timeline zoom" }, contentAlignment = Alignment.Center) {
                Glyph(Mark.FIT, Muted, Modifier.size(15.dp))
            }
        }
        Rule()
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (layers.isEmpty()) {
                Text("Add a layer to begin", modifier = Modifier.align(Alignment.Center), color = Muted, fontSize = 12.sp)
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 5.dp)) {
                items(layers, key = Layer::id) { layer ->
                    val selected = layer.id in session.selection
                    val tint = layerTint(layer.kind)
                    Row(Modifier.fillMaxWidth().height(35.dp).background(if (selected) Panel else Base),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(33.dp, 35.dp).semantics { contentDescription = if (layer.visible) "Hide ${layer.name}" else "Show ${layer.name}" }
                            .clickable { session.update(layer.id) { it.copy(visible = !it.visible) } }, contentAlignment = Alignment.Center) {
                            Glyph(if (layer.visible) Mark.EYE else Mark.HIDE, if (selected) Accent else Muted, Modifier.size(15.dp))
                        }
                        Box(Modifier.width(anchor - 33.dp).fillMaxHeight()
                            .clickable { onSelect(layer.id) }.padding(end = 4.dp), contentAlignment = Alignment.CenterStart) {
                            Text(if (layer.locked) "▣ ${layer.name}" else layer.name,
                                color = if (selected) Accent else Ink, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        ClipTrack(scene, session, layer, selected, tint, window, startFrame,
                            Modifier.weight(1f).fillMaxHeight(), onSelect, onMulti)
                        Spacer(Modifier.width(39.dp))
                    }
                    HorizontalHairline()
                }
            }
            if (!multi && session.selection.isEmpty()) {
                StudioButton(Mark.ADD, "Add layer", active = true,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp).background(Panel, CompactShape), onClick = onAdd)
            }
        }
    }
}

@Composable
private fun ClipTrack(scene: Scene, session: EditorSession, layer: Layer, selected: Boolean, tint: Color,
                      window: Float, frameUs: Long, modifier: Modifier, onSelect: (String) -> Unit, onMulti: (String?) -> Unit) {
    var drag by remember { mutableFloatStateOf(0f) }
    var vertical by remember { mutableFloatStateOf(0f) }
    var mode by remember { mutableStateOf(ClipEdit.MOVE) }
    val currentTime by rememberUpdatedState(session.playhead)
    val onTap by rememberUpdatedState(onSelect)
    val onHold by rememberUpdatedState(onMulti)
    BoxWithConstraints(modifier.semantics { contentDescription = "Timeline clip ${layer.name}" }
        .pointerInput(layer.id) { detectTapGestures(onTap = { onTap(layer.id) }, onLongPress = { onHold(layer.id) }) }
        .pointerInput(layer, selected, window, scene.durationUs) {
            detectDragGestures(onDragStart = { start ->
                drag = 0f
                vertical = 0f
                val first = size.width * (CURSOR_FRACTION + (layer.inUs - currentTime) / window)
                val last = size.width * (CURSOR_FRACTION + (layer.outUs - currentTime) / window)
                val edge = minOf(13.dp.toPx(), abs(last - first) / 3)
                mode = when {
                    selected && abs(start.x - first) < edge -> ClipEdit.TRIM_START
                    selected && abs(start.x - last) < edge -> ClipEdit.TRIM_END
                    else -> ClipEdit.MOVE
                }
            }, onDragCancel = { drag = 0f; vertical = 0f }, onDragEnd = {
                if (!layer.locked && size.width > 0) {
                    if (mode == ClipEdit.MOVE && abs(vertical) > abs(drag) && abs(vertical) >= 24.dp.toPx()) {
                        session.reorder(layer.id, -(vertical / 35.dp.toPx()).roundToInt().let { if (it != 0) it else if (vertical > 0) 1 else -1 })
                    } else if (drag != 0f) {
                        val edge = if (mode == ClipEdit.TRIM_END) layer.outUs else layer.inUs
                        val requested = edge + (drag * window / size.width).roundToLong()
                        val upper = requested.coerceIn(0L, scene.durationUs)
                        val nearest = scene.rate.frameAt(upper)
                        val floor = scene.rate.time(nearest)
                        val ceil = scene.rate.time(nearest + 1)
                        val fitted = if (upper - floor <= ceil - upper) floor else ceil
                        session.updateUnlocked(layer.id) { editClip(it, mode, fitted - edge, scene.durationUs, frameUs) }
                    }
                }
                drag = 0f
                vertical = 0f
            }) { event, amount ->
                if (!layer.locked) { event.consume(); drag += amount.x; vertical += amount.y }
            }
        }) {
        val time = session.playhead
        val left = maxWidth * (CURSOR_FRACTION + (layer.inUs - time) / window)
        val right = maxWidth * (CURSOR_FRACTION + (layer.outUs - time) / window)
        Canvas(Modifier.matchParentSize()) {
            val center = size.width * CURSOR_FRACTION
            val a = (left.toPx() + if (mode != ClipEdit.TRIM_END) drag else 0f).coerceIn(0f, size.width)
            val b = (right.toPx() + if (mode != ClipEdit.TRIM_START) drag else 0f).coerceIn(0f, size.width)
            if (b > a) {
                drawRoundRect(tint.copy(alpha = if (!layer.visible) .25f else if (selected) 1f else .72f),
                    Offset(a, 5.dp.toPx()), Size(b - a, size.height - 10.dp.toPx()), CornerRadius(3.dp.toPx()))
                if (selected && !layer.locked && b - a > 20.dp.toPx()) {
                    drawLine(Base, Offset(a + 5.dp.toPx(), 11.dp.toPx()), Offset(a + 5.dp.toPx(), size.height - 11.dp.toPx()), 2.dp.toPx())
                    drawLine(Base, Offset(b - 5.dp.toPx(), 11.dp.toPx()), Offset(b - 5.dp.toPx(), size.height - 11.dp.toPx()), 2.dp.toPx())
                }
                val keys = (layer.tracks.values + layer.effects.flatMap { it.tracks.values }).flatten().map { it.timeUs }.distinct()
                for (t in keys) {
                    val x = center + (t - time) / window * size.width + if (mode == ClipEdit.MOVE) drag else 0f
                    if (x in a..b) {
                        val half = 2.8.dp.toPx()
                        val cy = size.height - 9.dp.toPx()
                        drawPath(Path().apply { moveTo(x, cy-half); lineTo(x+half, cy); lineTo(x, cy+half); lineTo(x-half, cy); close() }, Base)
                    }
                }
            }
            drawLine(Accent, Offset(center, 0f), Offset(center, size.height), 1.3.dp.toPx())
        }
        if (right.coerceAtMost(maxWidth) - left.coerceAtLeast(0.dp) >= 42.dp && drag == 0f) {
            Text(layer.name, color = Base, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.CenterStart).offset(x = left.coerceAtLeast(0.dp) + 11.dp, y = (-2).dp)
                    .width((right.coerceAtMost(maxWidth) - left.coerceAtLeast(0.dp) - 22.dp).coerceAtLeast(1.dp)))
        }
    }
}

@Composable private fun HorizontalHairline() = Box(Modifier.fillMaxWidth().height(1.dp).background(Line.copy(alpha = .42f)))

private fun tickStep(windowUs: Long): Long = listOf(10_000L, 25_000L, 50_000L, 100_000L, 250_000L, 500_000L,
    1_000_000L, 2_000_000L, 5_000_000L, 10_000_000L, 30_000_000L, 60_000_000L).firstOrNull { it >= windowUs / 20 } ?: 120_000_000L

@Composable
internal fun MultiLayerCommands(scene: Scene, session: EditorSession) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).background(Raised), verticalAlignment = Alignment.CenterVertically) {
        Action("Select all", onClick = session::selectAllLayers)
        Action("Align X", session.selection.size > 1) { alignOrigins(scene, session, "x") }
        Action("Align Y", session.selection.size > 1) { alignOrigins(scene, session, "y") }
        Action("Group", session.selection.size > 1, onClick = session::groupSelected)
    }
}

private fun alignOrigins(scene: Scene, session: EditorSession, property: String) {
    val reference = session.selected ?: return
    val time = session.playhead
    val ids = session.selection
    session.change {
        require(scene.layers.filter { it.id in ids }.all { it.parent == reference.parent }) { "Align layers that share a parent" }
        it.copy(layers = it.layers.map { layer -> if (layer.id in ids && !layer.locked)
            layer.editValue(property, time, reference.sample(property, time)) else layer })
    }
}

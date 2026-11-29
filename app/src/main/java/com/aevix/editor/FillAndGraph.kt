package com.aevix.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val palette = listOf(0xFFF1F5FF, 0xFF141E2D, 0xFFFF7087, 0xFFF69C60, 0xFFFFD985,
    0xFF9DDB83, 0xFF55E0CB, 0xFF68CEF1, 0xFF7B8AF1, 0xFFB691E9, 0xFFF598C6, 0x00000000)

@Composable
internal fun FillPanel(session: EditorSession, layer: Layer, onImageFill: () -> Unit) {
    var stopIndex by remember { mutableIntStateOf(0) }
    val gradient = layer.fill in setOf(FillMode.LINEAR, FillMode.RADIAL) ||
        (layer.fill == FillMode.AUTO && layer.vector.stops.size >= 2)
    fun mode(fill: FillMode) {
        session.updateUnlocked(layer.id) { current ->
            val stops = if (fill in setOf(FillMode.LINEAR, FillMode.RADIAL) && current.vector.stops.size < 2) {
                listOf(Stop(0f, current.color), Stop(1f, 0xFF192B53.toInt()))
            } else current.vector.stops
            current.copy(fill = fill, vector = current.vector.copy(stops = stops))
        }
    }
    fun editStops(new: List<Stop>) = session.updateUnlocked(layer.id) { it.copy(vector = it.vector.copy(stops = new)) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        val options = if (layer.kind == Kind.TEXT) listOf(FillMode.SOLID, FillMode.NONE) else listOf(
            FillMode.SOLID, FillMode.NONE, FillMode.LINEAR, FillMode.RADIAL, FillMode.MEDIA)
        for (item in options) Action(item.name.lowercase().replaceFirstChar(Char::uppercase), !layer.locked,
            item == layer.fill || item == FillMode.SOLID && layer.fill == FillMode.AUTO && !gradient) {
            if (item == FillMode.MEDIA && (layer.fill != FillMode.MEDIA || layer.asset == null)) onImageFill() else mode(item)
        }
    }
    if (layer.fill == FillMode.MEDIA) {
        MediaWorkflow(session, layer)
        return
    }
    if (layer.fill == FillMode.NONE) {
        Meta("Transparent fill", Modifier.padding(12.dp))
        return
    }
    val stops = layer.vector.stops
    val active = stopIndex.coerceIn(0, (stops.size - 1).coerceAtLeast(0))
    val current = if (gradient && stops.isNotEmpty()) stops[active].color else layer.color
    fun apply(color: Int) {
        if (gradient && stops.isNotEmpty()) editStops(stops.mapIndexed { i, stop -> if (i == active) stop.copy(color = color) else stop })
        else session.updateUnlocked(layer.id) { it.copy(color = color) }
    }
    if (gradient && stops.size >= 2) {
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            stops.forEachIndexed { i, stop ->
                Box(Modifier.padding(3.dp).size(34.dp).background(Color(stop.color), CompactShape)
                    .border(2.dp, if (i == active) Accent else Line, CompactShape)
                    .semantics { contentDescription = "Gradient stop ${i+1}" }.clickable { stopIndex = i })
            }
            Action("Add stop", !layer.locked && stops.size < 16) {
                val gap = stops.zipWithNext().maxBy { (a,b) -> b.offset-a.offset }
                val added = Stop((gap.first.offset+gap.second.offset)*.5f, current)
                val next = (stops + added).sortedBy(Stop::offset)
                editStops(next); stopIndex = next.indexOf(added)
            }
            Action("Remove", !layer.locked && stops.size > 2) { editStops(stops.filterIndexed { i,_ -> i != active }) }
        }
        val lo = stops.getOrNull(active-1)?.let { it.offset + .001f } ?: 0f
        val hi = stops.getOrNull(active+1)?.let { it.offset - .001f } ?: 1f
        if (lo < hi) CompactValue("Position", stops[active].offset, lo..hi, !layer.locked, onCommit = { v ->
            editStops(stops.mapIndexed { i, stop -> if (i == active) stop.copy(offset = v) else stop })
        })
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (hex in palette) {
            val color = hex.toInt()
            Box(Modifier.size(33.dp).background(Color(color), CompactShape)
                .border(1.dp, if (current == color) Accent else Line, CompactShape)
                .semantics { contentDescription = "Color ${colorHex(color)}" }
                .clickable(enabled = !layer.locked) { apply(color) })
        }
    }
    SwatchValue(if (gradient) "Stop color" else "Fill color", current, !layer.locked, ::apply)
}

@Composable
internal fun SwatchValue(label: String, color: Int, enabled: Boolean, apply: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.clickable(enabled = enabled) { open = true }.padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(23.dp).background(Color(color), CompactShape).border(1.dp, Line, CompactShape))
        Text("$label  ${colorHex(color)}", color = Ink, fontSize = 11.sp, modifier = Modifier.padding(start = 7.dp))
    }
    if (open) {
        var input by remember { mutableStateOf(colorHex(color)) }
        val parsed = runCatching { parseColor(input) }.getOrNull()
        val current = parsed ?: color
        AlertDialog(onDismissRequest = { open = false }, title = { Text(label) }, text = {
            Column {
                Box(Modifier.fillMaxWidth().height(42.dp).background(Color(current), CompactShape).border(1.dp, Line, CompactShape))
                LabelField("Hex · #AARRGGBB", input, Modifier.fillMaxWidth()) { input = it.take(9) }
                Slider(value = (current ushr 24) / 255f, onValueChange = { alpha ->
                    input = colorHex((current and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24))
                }, modifier = Modifier.semantics { contentDescription = "Color alpha" })
            }
        }, confirmButton = { TextButton({ parsed?.let(apply); open = false }, enabled = parsed != null) { Text("Apply") } },
            dismissButton = { TextButton({ open = false }) { Text("Cancel") } })
    }
}

@Composable
internal fun InlineGraph(key: Key, keys: List<Key>, time: Long, modifier: Modifier, close: () -> Unit, apply: (Curve) -> Unit) {
    var draft by remember(key.timeUs, key.curve) { mutableStateOf(key.curve) }
    val next = keys.firstOrNull { it.timeUs > key.timeUs }
    val progress = if (next == null) 0f else ((time - key.timeUs).toFloat() / (next.timeUs - key.timeUs)).coerceIn(0f,1f)
    val scaleMin = minOf(-.2f, draft.y1-.1f, draft.y2-.1f)
    val scaleMax = maxOf(1.2f, draft.y1+.1f, draft.y2+.1f)
    val yMin by rememberUpdatedState(scaleMin)
    val yMax by rememberUpdatedState(scaleMax)
    val commit by rememberUpdatedState(apply)
    Column(modifier.padding(horizontal = 7.dp)) {
        Row(Modifier.fillMaxWidth().height(37.dp), verticalAlignment = Alignment.CenterVertically) {
            Meta("EASING", Modifier.weight(1f), Accent)
            Choice("Presets", easings.map { it.name }) { i -> commit(easings[i].curve) }
            StudioButton(Mark.CLOSE, "Close easing graph", onClick = close)
        }
        Canvas(Modifier.fillMaxWidth().weight(1f).background(Base, CompactShape)
            .semantics { contentDescription = "Cubic Bézier easing graph" }.pointerInput(key.timeUs, draft.hold) {
                var active = 1
                var start = draft
                var bottom = 0f
                var top = 1f
                fun position(x: Float, y: Float) = Offset(x*size.width,(1-(y-bottom)/(top-bottom))*size.height)
                detectDragGestures(onDragStart = { point ->
                    start = draft
                    bottom = yMin
                    top = yMax
                    val first = (position(start.x1,start.y1)-point).getDistanceSquared()
                    val second = (position(start.x2,start.y2)-point).getDistanceSquared()
                    active = if (first <= second) 1 else 2
                }, onDragCancel = { draft = start }, onDragEnd = { commit(draft) }) { event, _ ->
                    if (!draft.hold) {
                        event.consume()
                        val x = (event.position.x / size.width).coerceIn(0f,1f)
                        val y = (bottom + (1-event.position.y/size.height)*(top-bottom)).coerceIn(-8f,8f)
                        draft = if (active == 1) draft.copy(x1=x,y1=y) else draft.copy(x2=x,y2=y)
                    }
                }
            }) {
            fun pt(x: Float, y: Float) = Offset(x * size.width, (1-(y-scaleMin)/(scaleMax-scaleMin))*size.height)
            for (i in 0..8) {
                val x = size.width * i / 8
                drawLine(Line.copy(alpha=.48f), Offset(x,0f), Offset(x,size.height))
            }
            for (i in 0..4) {
                val y = size.height * i / 4
                drawLine(Line.copy(alpha=.48f), Offset(0f,y), Offset(size.width,y))
            }
            val curve = Path()
            for (i in 0..100) {
                val x = i/100f
                val point = pt(x,draft.at(x))
                if (i==0) curve.moveTo(point.x,point.y) else curve.lineTo(point.x,point.y)
            }
            drawPath(curve,Accent,style=Stroke(2.dp.toPx()))
            if (!draft.hold) {
                for ((endpoint,handle) in listOf(pt(0f,0f) to pt(draft.x1,draft.y1), pt(1f,1f) to pt(draft.x2,draft.y2))) {
                    drawLine(Muted,endpoint,handle,1.dp.toPx())
                    drawCircle(Ink,4.dp.toPx(),handle)
                }
            }
            drawCircle(Color(0xFFFFC584),3.dp.toPx(),pt(progress,draft.at(progress)))
        }
        Meta(if (next != null) "${timecode(key.timeUs)} → ${timecode(next.timeUs)}" else "Add a later key to create a segment",
            Modifier.padding(vertical = 5.dp))
    }
}

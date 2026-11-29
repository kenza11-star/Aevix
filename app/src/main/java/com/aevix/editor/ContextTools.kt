package com.aevix.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.roundToLong

@Composable
internal fun LayerToolGrid(layer: Layer, onTool: (StudioTool) -> Unit, onVector: () -> Unit) {
    val options = buildList {
        add(StudioTool.MOVE)
        if (layer.kind == Kind.TEXT) add(StudioTool.TEXT)
        if (layer.kind in setOf(Kind.VIDEO, Kind.IMAGE, Kind.AUDIO)) add(StudioTool.MEDIA)
        if (layer.kind in setOf(Kind.SOLID, Kind.SHAPE, Kind.VECTOR, Kind.TEXT)) {
            add(StudioTool.FILL)
            add(StudioTool.BORDER)
        }
        if (layer.kind != Kind.NULL && layer.kind != Kind.AUDIO) add(StudioTool.BLEND)
        if (layer.kind == Kind.SHAPE || layer.kind == Kind.VECTOR) add(StudioTool.GEOMETRY)
        if (layer.kind != Kind.NULL && layer.kind != Kind.AUDIO) add(StudioTool.EFFECTS)
        add(StudioTool.TIMING)
        add(StudioTool.LINKS)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 7.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { item ->
                    ToolTile(item.icon, item.title, modifier = Modifier.weight(1f)) { onTool(item) }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (layer.kind == Kind.VECTOR) Action("Open path editor", !layer.locked, onClick = onVector)
    }
}

private val propertyName = mapOf(
    "x" to "X", "y" to "Y", "sx" to "Scale X", "sy" to "Scale Y", "rotation" to "Angle", "skew" to "Skew",
    "opacity" to "Opacity", "width" to "Width", "height" to "Height", "anchorX" to "Pivot X", "anchorY" to "Pivot Y",
    "stroke" to "Stroke", "corner" to "Radius", "trim" to "Draw", "gain" to "Gain", "pan" to "Pan",
)

@Composable
internal fun ContextToolPanel(scene: Scene, session: EditorSession, layer: Layer, tool: StudioTool,
                              onImageFill: () -> Unit, onVector: () -> Unit) {
    var property by rememberSaveable { mutableStateOf(when(tool) {
        StudioTool.BLEND -> "opacity"; StudioTool.GEOMETRY -> "width"; StudioTool.BORDER -> "stroke"
        StudioTool.TIMING -> "gain"
        else -> "x"
    }) }
    var graph by rememberSaveable { mutableStateOf(false) }
    var aspect by rememberSaveable { mutableStateOf(false) }
    val time = session.playhead
    val keys = layer.tracks[property].orEmpty()
    val key = keys.firstOrNull { it.timeUs == time }
    val segment = keys.lastOrNull { it.timeUs <= time } ?: keys.firstOrNull()
    fun track(values: List<Key>) = session.updateUnlocked(layer.id) {
        it.copy(tracks = if (values.isEmpty()) it.tracks - property else it.tracks + (property to values))
    }
    val animated = tool in setOf(StudioTool.MOVE, StudioTool.BLEND, StudioTool.GEOMETRY, StudioTool.BORDER) ||
        tool == StudioTool.TIMING && layer.kind in setOf(Kind.AUDIO,Kind.VIDEO)
    Row(Modifier.fillMaxSize().background(Panel)) {
        if (animated) Column(Modifier.width(42.dp).fillMaxHeight().background(Base).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            StudioButton(Mark.KEY, if (key != null) "Remove keyframe" else "Add keyframe", !layer.locked, key != null) {
                if (key == null) track(keys.setKey(Key(time, layer.sample(property, time).coerceIn(propertyLimits.getValue(property)))))
                else track(keys.filterNot { it.timeUs == time })
            }
            StudioButton(Mark.GRAPH, "Easing graph", keys.isNotEmpty() && !layer.locked, graph) { graph = !graph }
            StudioButton(Mark.PREVIOUS, "Previous keyframe", keys.any { it.timeUs < time }) {
                keys.lastOrNull { it.timeUs < time }?.let { session.seek(it.timeUs) }
            }
            StudioButton(Mark.NEXT, "Next keyframe", keys.any { it.timeUs > time }) {
                keys.firstOrNull { it.timeUs > time }?.let { session.seek(it.timeUs) }
            }
        }
        if (graph && segment != null && animated) {
            InlineGraph(segment, keys, time, Modifier.fillMaxHeight().weight(1f), close = { graph = false }) {
                track(keys.setKey(segment.copy(curve = it)))
            }
        } else Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 3.dp)) {
            @Composable fun PropertyOptions(fields: List<String>) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    for (p in fields) Action(propertyName.getValue(p), selected = property == p) { property = p }
                }
            }
            @Composable fun AnimatedValue() {
                if (property !in propertyLimits) return
                val paired = if (aspect) when (property) {
                    "sx" -> "sy"; "sy" -> "sx"; "width" -> "height"; "height" -> "width"; else -> null
                } else null
                val original = layer.sample(property, time)
                val other = paired?.let { layer.sample(it, time) } ?: 0f
                fun change(target: Layer, value: Float): Layer {
                    val edited = target.editValue(property, time, value)
                    return if (paired != null && original != 0f) edited.editValue(paired, time, other * value / original) else edited
                }
                CompactValue(propertyName.getValue(property), original, propertyLimits.getValue(property), !layer.locked,
                    onCommit = { value -> session.updateUnlocked(layer.id) { change(it, value) } },
                    live = { value ->
                        if (session.beginLayerGesture(layer.id)) session.previewLayerGesture { change(it, value) }
                    }, end = { session.finishLayerGesture() })
            }
            when (tool) {
                StudioTool.MOVE -> {
                    PropertyOptions(listOf("x","y","rotation","sx","sy","anchorX","anchorY","skew"))
                    when (property) {
                        "x", "y" -> MovePad(layer, scene, session)
                        "rotation" -> RotationPad(layer, session)
                    }
                    AnimatedValue()
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Action(if (aspect) "Linked axes" else "Link axes", selected = aspect) { aspect = !aspect }
                        Choice("Repeat · ${layer.repeat.name.lowercase()}", Repeat.entries.map { it.name }, !layer.locked) { i ->
                            session.updateUnlocked(layer.id) { it.copy(repeat = Repeat.entries[i]) }
                        }
                        Action("Reset transform", !layer.locked) {
                            session.updateUnlocked(layer.id) { it.copy(x = 0f, y = 0f, sx = 1f, sy = 1f, rotation = 0f, anchorX = 0f,
                                anchorY = 0f, skew = 0f, tracks = it.tracks - setOf("x","y","sx","sy","rotation","anchorX","anchorY","skew")) }
                        }
                    }
                }
                StudioTool.GEOMETRY -> {
                    val fields = buildList {
                        addAll(listOf("width","height"))
                        if (layer.shape in setOf("rectangle","rounded") && layer.kind == Kind.SHAPE) add("corner")
                        add("trim")
                    }
                    PropertyOptions(fields)
                    if (property in fields) AnimatedValue()
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Action(if (aspect) "Keep ratio" else "Lock ratio", selected = aspect) { aspect = !aspect }
                        if (layer.kind == Kind.VECTOR) Action("Edit path", !layer.locked, onClick = onVector)
                        else Choice(shapes.firstOrNull { it.id == layer.shape }?.label ?: "Shape", shapes.map { it.label }, !layer.locked) { i ->
                            session.updateUnlocked(layer.id) { it.copy(shape = shapes[i].id) }
                        }
                    }
                }
                StudioTool.BLEND -> {
                    AnimatedValue()
                    Choice("Blend · ${layer.blend.name.lowercase()}", Blend.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) }, !layer.locked) { i ->
                        session.updateUnlocked(layer.id) { it.copy(blend = Blend.entries[i]) }
                    }
                }
                StudioTool.BORDER -> {
                    AnimatedValue()
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        SwatchValue("Stroke color", layer.vector.strokeColor, !layer.locked) { c ->
                            session.updateUnlocked(layer.id) { it.copy(vector = it.vector.copy(strokeColor = c)) }
                        }
                        Choice("Cap · ${layer.vector.cap.name.lowercase()}", StrokeCap.entries.map { it.name }, !layer.locked) { i ->
                            session.updateUnlocked(layer.id) { it.copy(vector = it.vector.copy(cap = StrokeCap.entries[i])) }
                        }
                        Choice("Join · ${layer.vector.join.name.lowercase()}", StrokeJoin.entries.map { it.name }, !layer.locked) { i ->
                            session.updateUnlocked(layer.id) { it.copy(vector = it.vector.copy(join = StrokeJoin.entries[i])) }
                        }
                    }
                    CompactValue("Dash length", layer.vector.dash, 0f..100f, !layer.locked, onCommit = { v ->
                        session.updateUnlocked(layer.id) { it.copy(vector = it.vector.copy(dash = v)) }
                    })
                    CompactValue("Shadow blur", layer.shadow.radius, 0f..64f, !layer.locked, onCommit = { radius ->
                        session.updateUnlocked(layer.id) { it.copy(shadow = it.shadow.copy(radius = radius)) }
                    })
                    if (layer.shadow.radius > 0f) {
                        SwatchValue("Shadow color", layer.shadow.color, !layer.locked) { c ->
                            session.updateUnlocked(layer.id) { it.copy(shadow = it.shadow.copy(color = c)) }
                        }
                        CompactValue("Shadow X", layer.shadow.dx, -128f..128f, !layer.locked, onCommit = { x ->
                            session.updateUnlocked(layer.id) { it.copy(shadow = it.shadow.copy(dx = x)) }
                        })
                        CompactValue("Shadow Y", layer.shadow.dy, -128f..128f, !layer.locked, onCommit = { y ->
                            session.updateUnlocked(layer.id) { it.copy(shadow = it.shadow.copy(dy = y)) }
                        })
                    }
                }
                StudioTool.FILL -> FillPanel(session, layer, onImageFill)
                StudioTool.TIMING -> {
                    val frame = scene.rate.time(1)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Action("Trim in to cursor", !layer.locked && time < layer.outUs) {
                            session.updateUnlocked(layer.id) { editClip(it, ClipEdit.TRIM_START, time - it.inUs, scene.durationUs, frame) }
                        }
                        Action("Trim out to cursor", !layer.locked && time > layer.inUs) {
                            session.updateUnlocked(layer.id) { editClip(it, ClipEdit.TRIM_END, time - it.outUs, scene.durationUs, frame) }
                        }
                        Action("Split", !layer.locked && time in layer.inUs + 1..<layer.outUs) { session.change { it.split(layer.id, time) } }
                    }
                    Meta("${timecode(layer.inUs)}  —  ${timecode(layer.outUs)}")
                    if (layer.kind in setOf(Kind.AUDIO, Kind.VIDEO)) {
                        CompactValue("Speed ×", layer.speed, .05f..8f, !layer.locked, onCommit = { speed ->
                            session.updateUnlocked(layer.id) { it.copy(speed = speed) }
                        })
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            Action("Reverse", !layer.locked, layer.reverse) { session.updateUnlocked(layer.id) { it.copy(reverse = !it.reverse) } }
                            Action("Freeze", !layer.locked, layer.freeze) { session.updateUnlocked(layer.id) { it.copy(freeze = !it.freeze) } }
                            Action("Mute", !layer.locked, layer.muted) { session.updateUnlocked(layer.id) { it.copy(muted = !it.muted) } }
                        }
                        PropertyOptions(listOf("gain","pan"))
                        if (property in setOf("gain","pan")) AnimatedValue()
                        CompactValue("Fade in (s)", layer.fadeInUs / 1_000_000f, 0f..(scene.durationUs / 1_000_000f), !layer.locked,
                            onCommit = { v -> session.updateUnlocked(layer.id) { it.copy(fadeInUs = (v*1_000_000).roundToLong()) } })
                        CompactValue("Fade out (s)", layer.fadeOutUs / 1_000_000f, 0f..(scene.durationUs / 1_000_000f), !layer.locked,
                            onCommit = { v -> session.updateUnlocked(layer.id) { it.copy(fadeOutUs = (v*1_000_000).roundToLong()) } })
                    }
                }
                StudioTool.LINKS -> {
                    val others = scene.layers.filterNot { it.id == layer.id }
                    var rename by remember(layer.name) { mutableStateOf(layer.name) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LabelField("Layer name", rename, Modifier.weight(1f)) { rename = it.take(120) }
                        Action("Rename", !layer.locked && rename.isNotBlank() && rename != layer.name) {
                            session.updateUnlocked(layer.id) { it.copy(name = rename.trim()) }
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Action(if (layer.locked) "Unlock" else "Lock", selected = layer.locked) {
                            session.update(layer.id) { it.copy(locked = !it.locked) }
                        }
                        Action(if (layer.visible) "Hide layer" else "Show layer") { session.update(layer.id) { it.copy(visible = !it.visible) } }
                        Action("Raise", !layer.locked) { session.reorder(layer.id, 1) }
                        Action("Lower", !layer.locked) { session.reorder(layer.id, -1) }
                    }
                    Choice("Parent · ${others.find { it.id == layer.parent }?.name ?: "None"}", listOf("None") + others.map(Layer::name), !layer.locked) { i ->
                        session.updateUnlocked(layer.id) { it.copy(parent = others.getOrNull(i - 1)?.id) }
                    }
                    val mattes = others.filter { it.kind != Kind.NULL && it.kind != Kind.AUDIO }
                    Choice("Matte · ${mattes.find { it.id == layer.clip }?.name ?: "None"}", listOf("None") + mattes.map(Layer::name), !layer.locked) { i ->
                        session.updateUnlocked(layer.id) { it.copy(clip = mattes.getOrNull(i - 1)?.id) }
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
internal fun CompactValue(label: String, value: Float, bounds: ClosedFloatingPointRange<Float>, enabled: Boolean,
                           onCommit: (Float) -> Unit, live: ((Float) -> Unit)? = null, end: (() -> Unit)? = null) {
    var changing by remember { mutableStateOf(false) }
    var valueOnTrack by remember { mutableFloatStateOf(value.coerceIn(bounds)) }
    var numeric by remember { mutableStateOf(false) }
    val readout = if (changing) valueOnTrack else value
    Row(Modifier.fillMaxWidth().heightIn(min = 33.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Muted, fontSize = 11.sp, modifier = Modifier.width(72.dp))
        Slider(if (changing) valueOnTrack else value.coerceIn(bounds), {
            changing = true
            valueOnTrack = it
            live?.invoke(it)
        }, modifier = Modifier.weight(1f).semantics { contentDescription = label }, valueRange = bounds,
            enabled = enabled, onValueChangeFinished = {
                changing = false
                if (live == null) onCommit(valueOnTrack) else end?.invoke()
            })
        Text(number(readout), color = if (enabled) Accent else Muted, fontSize = 12.sp,
            modifier = Modifier.clickable(enabled = enabled) { numeric = true }.padding(horizontal = 7.dp, vertical = 11.dp).widthIn(min = 40.dp))
    }
    if (numeric) {
        var input by remember { mutableStateOf(number(readout)) }
        val parsed = input.toFloatOrNull()?.takeIf { it in bounds }
        AlertDialog({ numeric = false }, title = { Text(label) }, text = {
            LabelField(label, input, Modifier.fillMaxWidth(), numeric = true) { input = it.take(16) }
        }, confirmButton = { TextButton({ parsed?.let(onCommit); numeric = false }, enabled = parsed != null) { Text("Set") } },
            dismissButton = { TextButton({ numeric = false }) { Text("Cancel") } })
    }
}

private fun number(value: Float) = "%.2f".format(Locale.ROOT, value).trimEnd('0').trimEnd('.')

@Composable
private fun MovePad(layer: Layer, scene: Scene, session: EditorSession) {
    val current by rememberUpdatedState(layer)
    Box(Modifier.fillMaxWidth().height(63.dp).background(Base, CompactShape).pointerInput(layer.id) {
        var x = 0f
        var y = 0f
        var time = 0L
        var canEdit = false
        detectDragGestures(onDragStart = {
            time = session.playhead
            x = current.sample("x", time)
            y = current.sample("y", time)
            canEdit = session.beginLayerGesture(layer.id)
        }, onDragEnd = { if (canEdit) session.finishLayerGesture() }, onDragCancel = { if (canEdit) session.finishLayerGesture(false) }) { event, drag ->
            if (!canEdit) return@detectDragGestures
            event.consume()
            val ratio = scene.width.toFloat() / size.width
            x += drag.x * ratio
            y += drag.y * ratio
            session.previewLayerGesture { it.editValue("x",time,x).editValue("y",time,y) }
        }
    }, contentAlignment = Alignment.Center) {
        Glyph(Mark.MOVE, Accent, Modifier.align(Alignment.CenterStart).padding(start = 8.dp).size(16.dp))
        Meta("Drag to move  ·  ${number(layer.sample("x",session.playhead))}, ${number(layer.sample("y",session.playhead))}")
    }
}

@Composable
private fun RotationPad(layer: Layer, session: EditorSession) {
    val time = session.playhead
    val angle = layer.sample("rotation",time)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        val gestureTime by rememberUpdatedState(time)
        Canvas(Modifier.size(73.dp).background(Base, CompactShape)
            .semantics { contentDescription = "Rotation dial" }.pointerInput(layer.id) {
                var canEdit = false
                detectDragGestures(onDragStart = { canEdit = session.beginLayerGesture(layer.id) },
                    onDragEnd = { if (canEdit) session.finishLayerGesture() },
                    onDragCancel = { if (canEdit) session.finishLayerGesture(false) }) { event, _ ->
                    if (!canEdit) return@detectDragGestures
                    event.consume()
                    val delta = event.position - Offset(size.width/2f,size.height/2f)
                    val heading = Math.toDegrees(atan2(delta.y.toDouble(),delta.x.toDouble())).toFloat()+90f
                    session.previewLayerGesture { it.editValue("rotation", gestureTime, heading) }
                }
            }) {
            val rad = size.minDimension * .36f
            drawCircle(Line,rad,center,style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            val turn = Math.toRadians((angle - 90f).toDouble())
            val end = center + Offset(kotlin.math.cos(turn).toFloat(),kotlin.math.sin(turn).toFloat()) * rad
            drawLine(Accent,center,end,2.dp.toPx())
            drawCircle(Accent,3.dp.toPx(),end)
        }
        Meta("${number(angle)}°", Modifier.padding(start = 12.dp), Accent)
    }
}

package com.aevix.editor

import android.graphics.Matrix
import android.os.Build
import android.os.PowerManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt

private data class CanvasPose(val center: Offset, val fitted: Float, val scale: Float) {
    fun world(point: Offset) = (point - center) / scale
    fun screen(x: Float, y: Float) = center + Offset(x * scale, y * scale)
}

private fun pose(w: Float, h: Float, scene: Scene, zoom: Float, panX: Float, panY: Float): CanvasPose {
    val fitted = minOf(w / scene.width, h / scene.height).coerceAtLeast(.001f)
    return CanvasPose(Offset(w * .5f + panX * scene.width * fitted, h * .5f + panY * scene.height * fitted), fitted, fitted * zoom)
}

private fun isShown(layer: Layer, time: Long) = layer.visible && time in layer.inUs..<layer.outUs && layer.kind !in setOf(Kind.AUDIO, Kind.NULL)

@Composable
internal fun StudioMonitor(scene: Scene, session: EditorSession, modifier: Modifier, onSelect: (String) -> Unit) {
    val context = LocalContext.current
    val native = remember(context, session.store) { PreviewSurface(context, session.store) }
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var panX by rememberSaveable { mutableFloatStateOf(0f) }
    var panY by rememberSaveable { mutableFloatStateOf(0f) }
    var guides by rememberSaveable { mutableStateOf(false) }
    var checker by rememberSaveable { mutableStateOf(true) }
    var positionMode by rememberSaveable { mutableStateOf(true) }
    var warnings by remember { mutableStateOf<List<String>>(emptyList()) }
    var showWarnings by remember { mutableStateOf(false) }
    var thermal by remember { mutableIntStateOf(0) }
    val selectedQuality = session.previewQuality
    val quality = if (!session.adaptive) selectedQuality else when {
        thermal >= 3 -> PreviewQuality.LITE
        thermal >= 2 && selectedQuality == PreviewQuality.HIGH -> PreviewQuality.BALANCED
        else -> selectedQuality
    }
    val time = session.playhead
    val revision = session.assetRevision
    fun fit() { zoom = 1f; panX = 0f; panY = 0f }
    DisposableEffect(native) {
        native.onWarnings = { warnings = it }
        onDispose { native.dispose() }
    }
    DisposableEffect(context, session.adaptive) {
        if (Build.VERSION.SDK_INT >= 29 && session.adaptive) {
            val power = context.getSystemService(PowerManager::class.java)
            val listener = PowerManager.OnThermalStatusChangedListener { thermal = it }
            thermal = power.currentThermalStatus
            power.addThermalStatusListener(context.mainExecutor, listener)
            onDispose { power.removeThermalStatusListener(listener) }
        } else onDispose {}
    }
    LaunchedEffect(native, scene, time, quality, zoom, panX, panY, checker, revision) {
        native.submit(scene, time, quality, floatArrayOf(zoom, panX, panY, if (checker) 1f else 0f))
    }
    val latestScene by rememberUpdatedState(scene)
    val latestTime by rememberUpdatedState(time)
    val selected by rememberUpdatedState(session.selected)
    val choose by rememberUpdatedState(onSelect)
    Column(modifier.background(Base)) {
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Box(Modifier.weight(1f).fillMaxHeight().clipToBounds().background(Color(0xFF0F1520))
                .semantics { contentDescription = "Canvas preview" }
                .pointerInput(scene.id) {
                    detectTapGestures(onDoubleTap = { fit() }, onTap = { point ->
                        val snapshot = latestScene
                        val clock = latestTime
                        val view = pose(size.width.toFloat(), size.height.toFloat(), snapshot, zoom, panX, panY)
                        val world = view.world(point)
                        val matrices = LayerMatrices(snapshot.layers.associateBy(Layer::id), clock)
                        val hit = snapshot.layers.asReversed().firstOrNull { l ->
                            if (!isShown(l, clock)) return@firstOrNull false
                            val inverse = Matrix()
                            if (!matrices.of(l).invert(inverse)) return@firstOrNull false
                            val local = floatArrayOf(world.x, world.y).also(inverse::mapPoints)
                            kotlin.math.abs(local[0]) <= l.sample("width", clock) / 2 &&
                                kotlin.math.abs(local[1]) <= l.sample("height", clock) / 2
                        }
                        if (hit != null) choose(hit.id)
                    })
                }.pointerInput(scene.id, positionMode) {
                    if (!positionMode) {
                        detectTransformGestures { _, pan, factor, _ ->
                            val snapshot = latestScene
                            val v = pose(size.width.toFloat(), size.height.toFloat(), snapshot, zoom, panX, panY)
                            zoom = (zoom * factor).coerceIn(.35f, 8f)
                            panX = (panX + pan.x / (snapshot.width * v.fitted)).coerceIn(-2f, 2f)
                            panY = (panY + pan.y / (snapshot.height * v.fitted)).coerceIn(-2f, 2f)
                        }
                        return@pointerInput
                    }
                    var moving: Layer? = null
                    var starting = Offset.Zero
                    var accumulated = Offset.Zero
                    var transformTime = 0L
                    var parentInverse: Matrix? = null
                    var scaling = false
                    var center = Offset.Zero
                    fun finish(commit: Boolean) {
                        if (moving != null) session.finishLayerGesture(commit)
                        moving = null
                    }
                    detectDragGestures(onDragStart = { point ->
                        accumulated = Offset.Zero
                        starting = point
                        val snapshot = latestScene
                        transformTime = latestTime
                        val layer = selected
                        if (positionMode && layer != null && !layer.locked && isShown(layer, transformTime)) {
                            val view = pose(size.width.toFloat(), size.height.toFloat(), snapshot, zoom, panX, panY)
                            val byId = snapshot.layers.associateBy(Layer::id)
                            val matrices = LayerMatrices(byId, transformTime)
                            val world = view.world(point)
                            val matrix = matrices.of(layer)
                            val inverse = Matrix()
                            if (matrix.invert(inverse)) {
                                val limitX = layer.sample("width", transformTime) / 2
                                val limitY = layer.sample("height", transformTime) / 2
                                val corners = floatArrayOf(-limitX, -limitY, limitX, -limitY, limitX, limitY, -limitX, limitY, 0f, 0f)
                                matrix.mapPoints(corners)
                                val local = floatArrayOf(world.x, world.y).also(inverse::mapPoints)
                                scaling = (0..3).any { i -> (view.screen(corners[2*i], corners[2*i+1]) - point).getDistance() <= 18.dp.toPx() }
                                center = view.screen(corners[8], corners[9])
                                val inside = kotlin.math.abs(local[0]) <= limitX && kotlin.math.abs(local[1]) <= limitY
                                if ((scaling || inside) && session.beginLayerGesture(layer.id)) {
                                    moving = layer
                                    parentInverse = byId[layer.parent]?.let { parent ->
                                        Matrix().takeIf { matrices.of(parent).invert(it) }
                                    }
                                }
                            }
                        }
                    }, onDragCancel = { finish(false) }, onDragEnd = { finish(true) }) { motion, delta ->
                        motion.consume()
                        val snapshot = latestScene
                        val view = pose(size.width.toFloat(), size.height.toFloat(), snapshot, zoom, panX, panY)
                        val layer = moving
                        if (layer == null) {
                            panX = (panX + delta.x / (snapshot.width * view.fitted)).coerceIn(-2f, 2f)
                            panY = (panY + delta.y / (snapshot.height * view.fitted)).coerceIn(-2f, 2f)
                        } else {
                            accumulated += delta
                            if (scaling) {
                                val span = (starting - center).getDistance().coerceAtLeast(1f)
                                val multiplier = ((starting + accumulated - center).getDistance() / span).coerceIn(.02f, 20f)
                                session.previewLayerGesture { it.editValue("sx", transformTime, layer.sample("sx", transformTime) * multiplier)
                                    .editValue("sy", transformTime, layer.sample("sy", transformTime) * multiplier) }
                            } else {
                                val shift = floatArrayOf(accumulated.x / view.scale, accumulated.y / view.scale)
                                parentInverse?.mapVectors(shift)
                                session.previewLayerGesture { it.editValue("x", transformTime, layer.sample("x", transformTime) + shift[0])
                                    .editValue("y", transformTime, layer.sample("y", transformTime) + shift[1]) }
                            }
                        }
                    }
                }) {
                AndroidView(factory = { native }, modifier = Modifier.fillMaxSize())
                Canvas(Modifier.matchParentSize()) {
                    val view = pose(size.width, size.height, scene, zoom, panX, panY)
                    if (guides) {
                        val w = scene.width * view.scale * .8f
                        val h = scene.height * view.scale * .8f
                        drawRect(Accent.copy(alpha = .55f), view.center - Offset(w / 2, h / 2), Size(w,h), style = Stroke(1.dp.toPx()))
                    }
                    val matrices = LayerMatrices(scene.layers.associateBy(Layer::id), time)
                    for (layer in scene.layers.filter { it.id in session.selection && isShown(it, time) }) {
                        val w = layer.sample("width", time) / 2
                        val h = layer.sample("height", time) / 2
                        val outline = floatArrayOf(-w,-h, w,-h, w,h,-w,h)
                        matrices.of(layer).mapPoints(outline)
                        val points = (0..3).map { view.screen(outline[2*it], outline[2*it+1]) }
                        points.indices.forEach { i -> drawLine(Accent, points[i], points[(i+1)%4], 1.25.dp.toPx()) }
                        if (!layer.locked) points.forEach { drawCircle(Base, 4.dp.toPx(), it); drawCircle(Accent, 3.dp.toPx(), it) }
                    }
                }
                if (warnings.isNotEmpty() || scene.diagnostics.isNotEmpty()) {
                    Box(Modifier.align(Alignment.TopStart).padding(5.dp).background(Base, CompactShape)) {
                        Action("Warnings", selected = true) { showWarnings = true }
                    }
                }
            }
            Column(Modifier.width(38.dp).fillMaxHeight().background(Panel), horizontalAlignment = Alignment.CenterHorizontally) {
                StudioButton(Mark.FIT, "Fit preview", onClick = ::fit)
                StudioButton(Mark.GRID, "Safe guides", active = guides) { guides = !guides }
                StudioButton(Mark.MOVE, if (positionMode) "Switch to pan and zoom" else "Switch to layer editing", active = positionMode) { positionMode = !positionMode }
                Spacer(Modifier.weight(1f))
                if (zoom != 1f) Meta("${(zoom * 100).roundToInt()}%")
                StudioButton(Mark.ADD, "Zoom preview") { zoom = if (zoom >= 4f) 1f else zoom * 1.5f }
            }
        }
        Row(Modifier.fillMaxWidth().height(42.dp).background(Base), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            StudioButton(Mark.UNDO, "Undo", session.canUndo, onClick = session::undo)
            StudioButton(Mark.REDO, "Redo", session.canRedo, onClick = session::redo)
            Spacer(Modifier.width(4.dp))
            StudioButton(Mark.PREVIOUS, "Previous frame", time > 0) { session.step(-1) }
            StudioButton(if (session.playing) Mark.PAUSE else Mark.PLAY, if (session.playing) "Pause" else "Play", active = true, onClick = session::play)
            StudioButton(Mark.NEXT, "Next frame") { session.step(1) }
            StudioButton(Mark.BLEND, "Transparency grid", active = checker) { checker = !checker }
            Meta("F${scene.rate.frameAt(time)}", Modifier.padding(end = 8.dp))
        }
    }
    if (showWarnings) AlertDialog(onDismissRequest = { showWarnings = false }, title = { Text("Preview warnings") },
        text = { Text((warnings + scene.diagnostics).distinct().take(8).joinToString("\n")) },
        confirmButton = { TextButton(onClick = { showWarnings = false }) { Text("Done") } })
}

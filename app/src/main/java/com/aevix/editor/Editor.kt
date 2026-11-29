package com.aevix.editor

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key as KeyboardKey
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlin.math.roundToInt

internal enum class StudioTool(val title: String, val icon: Mark) {
    MOVE("Transform", Mark.MOVE), FILL("Fill", Mark.FILL), BORDER("Stroke / shadow", Mark.STROKE), BLEND("Blend", Mark.BLEND),
    GEOMETRY("Geometry", Mark.SHAPE), TIMING("Timing", Mark.TIME), EFFECTS("Effects", Mark.EFFECT),
    TEXT("Text", Mark.TEXT), MEDIA("Media", Mark.IMAGE), LINKS("Links", Mark.CHAIN),
}

@Composable
internal fun Editor(scene: Scene, session: EditorSession) {
    val context = LocalContext.current
    var tool by rememberSaveable { mutableStateOf<StudioTool?>(null) }
    var sheet by rememberSaveable { mutableStateOf("") }
    var multi by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var template by remember { mutableStateOf<Scene?>(null) }
    var fontTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var fillTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val media = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list ->
        if (list.isNotEmpty()) session.importMedia(list)
    }
    val font = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = fontTarget
        fontTarget = null
        if (uri != null && id != null) session.importMedia(listOf(uri), id, font = true)
    }
    val imageFill = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = fillTarget
        fillTarget = null
        if (uri != null && id != null) session.importMedia(listOf(uri), id, fill = true)
    }
    val exchange = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(session::importFile) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        session.saveExport(if (result.resultCode == Activity.RESULT_OK) result.data?.data else null)
    }
    fun exitLevel() {
        session.finishLayerGesture()
        when {
            session.progress != null -> session.cancelExport()
            sheet.isNotEmpty() -> sheet = ""
            tool != null -> tool = null
            multi || session.selection.isNotEmpty() -> { multi = false; session.clearSelection() }
            else -> session.closeEditor()
        }
    }
    fun select(id: String) {
        session.finishLayerGesture()
        if (session.selected?.id != id || multi) tool = null
        sheet = ""
        session.select(id, multi)
    }
    BackHandler(onBack = ::exitLevel)
    val layer = session.selected
    val hasTools = layer != null && !multi && sheet != "add"
    Column(Modifier.fillMaxSize().background(Base).imePadding().onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown || !event.isCtrlPressed) false
        else when (event.key) {
            KeyboardKey.Z -> { if (event.isShiftPressed) session.redo() else session.undo(); true }
            KeyboardKey.D -> { session.duplicateLayers(); true }
            KeyboardKey.E -> { sheet = "export"; true }
            else -> false
        }
    }) {
        Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).background(if (multi) Raised else Base),
            verticalAlignment = Alignment.CenterVertically) {
            StudioButton(if (multi) Mark.CLOSE else Mark.BACK, if (multi) "Clear selection" else "Back", onClick = ::exitLevel)
            Column(Modifier.weight(1f)) {
                Text(when {
                    multi -> "${session.selection.size} selected"
                    tool != null && hasTools -> checkNotNull(tool).title
                    hasTools -> layer.name
                    else -> scene.title
                }, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (tool != null && hasTools) Meta(layer.name)
                else if (!hasTools && !multi) Meta("${scene.width} × ${scene.height}  /  ${fpsLabel(scene.rate)} fps")
            }
            if (multi) {
                StudioButton(Mark.CHAIN, "Group layers", session.selection.size >= 2) { session.groupSelected(); multi = false }
                StudioButton(Mark.COPY, "Duplicate selected layers", session.selection.isNotEmpty(), onClick = session::duplicateLayers)
                StudioButton(Mark.TRASH, "Delete selected layers", session.selection.isNotEmpty(), onClick = session::deleteLayers)
            } else {
                if (hasTools && tool == null) {
                    StudioButton(Mark.COPY, "Duplicate layer", onClick = session::duplicateLayers)
                    StudioButton(Mark.TRASH, "Delete layer", !layer.locked, onClick = session::deleteLayers)
                } else StudioButton(Mark.SHARE, "Export", session.progress == null) { sheet = "export" }
                Box {
                    StudioButton(Mark.MORE, "Project and layer commands") { menu = true }
                    DropdownMenu(menu, { menu = false }) {
                        fun item(action: () -> Unit): () -> Unit = { menu = false; action() }
                        if (layer != null) {
                            DropdownMenuItem(text = { Text("Copy properties") }, onClick = item(session::copyProperties))
                            DropdownMenuItem(text = { Text("Paste properties") }, onClick = item(session::pasteProperties))
                        }
                        DropdownMenuItem(text = { Text("Project settings") }, onClick = item { sheet = "project" })
                        DropdownMenuItem(text = { Text("Preview settings") }, onClick = item { sheet = "settings" })
                        DropdownMenuItem(text = { Text("Inspect linked media and fonts") }, onClick = item { sheet = "assets" })
                        DropdownMenuItem(text = { Text("Import XML, package or SVG") }, onClick = item { exchange.launch(arrayOf("*/*")) })
                        if (hasTools && tool == null) DropdownMenuItem(text = { Text("Export") }, onClick = item { sheet = "export" })
                    }
                }
            }
        }
        Rule()
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val split = maxWidth > 660.dp || maxWidth >= 540.dp && maxWidth > maxHeight * 1.25f
            val tray = if (sheet == "add") (maxHeight * .34f).coerceIn(120.dp, 254.dp)
                else (maxHeight * .28f).coerceIn(102.dp, 220.dp)
            val selectedTimeline = (maxHeight * .19f).coerceIn(75.dp, 135.dp)
            val tools: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.background(Panel)) {
                    val compact = hasTools || sheet == "add" || multi
                    StudioTimeline(scene, session, multi, onSelect = ::select, onMulti = {
                        session.finishLayerGesture()
                        tool = null
                        sheet = ""
                        multi = true
                        if (it != null) session.select(it)
                    }, onAdd = { tool = null; sheet = if (sheet == "add") "" else "add" },
                        modifier = if (compact) Modifier.fillMaxWidth().height(selectedTimeline) else Modifier.weight(1f).fillMaxWidth())
                    when {
                        sheet == "add" -> AddStudio(scene, session, Modifier.height(tray), onClose = { sheet = "" },
                            onMedia = { media.launch(arrayOf("image/*", "video/*", "audio/*")) },
                            onSvg = { exchange.launch(arrayOf("image/svg+xml", "application/xml")) },
                            onDraw = { sheet = "draw" },
                            onTemplate = { template = it; sheet = "" },
                            onAdded = { kind -> sheet = ""; if (kind == Kind.TEXT) tool = StudioTool.TEXT })
                        multi -> MultiLayerCommands(scene, session)
                        layer != null -> Column(Modifier.height(tray)) {
                            if (tool == null) LayerToolGrid(layer, onTool = { tool = it },
                                onVector = { sheet = "vector" })
                            else key(layer.id, tool) {
                                when (tool) {
                                    StudioTool.EFFECTS -> EffectStudio(scene, session, openBrowser = { sheet = "effects" }, modifier = Modifier.fillMaxSize())
                                    StudioTool.TEXT -> TextStudio(session, layer, onFontImport = { id ->
                                        fontTarget = id; font.launch(arrayOf("*/*"))
                                    })
                                    StudioTool.MEDIA -> MediaWorkflow(session, layer)
                                    else -> ContextToolPanel(scene, session, layer, checkNotNull(tool),
                                        onImageFill = { fillTarget = layer.id; imageFill.launch(arrayOf("image/*")) },
                                        onVector = { sheet = "vector" })
                                }
                            }
                        }
                    }
                }
            }
            if (split) Row(Modifier.fillMaxSize()) {
                StudioMonitor(scene, session, Modifier.weight(1f).fillMaxHeight(), onSelect = ::select)
                VerticalDivider(color = Line)
                tools(Modifier.weight(1f).fillMaxHeight())
            } else Column(Modifier.fillMaxSize()) {
                StudioMonitor(scene, session, Modifier.weight(if (hasTools || sheet == "add") 1f else 1.65f).fillMaxWidth(), onSelect = ::select)
                Rule()
                tools(if (hasTools || multi || sheet == "add") Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
    when (sheet) {
        "project" -> ProjectForm(scene, true, { sheet = "" }) { next -> session.change { next }; sheet = "" }
        "settings" -> SettingsDialog(session) { sheet = "" }
        "effects" -> EffectBrowser(session) { sheet = "" }
        "assets" -> SceneAssetReviewDialog(session) { sheet = "" }
        "draw", "vector" -> {
            val existing = if (sheet == "vector") layer else null
            VectorDialog(scene, existing, { sheet = "" }) {
                if (existing == null) session.add(it) else session.updateUnlocked(existing.id) { _ -> it }
                sheet = ""
            }
        }
        "export" -> ExportDialog(scene, session.playhead, { sheet = "" }) { request -> sheet = ""; session.export(request) }
    }
    template?.let { item -> TemplateSetup(item, session, { template = null }, { session.addSceneLayers(it); template = null }) }
    session.progress?.let { p ->
        AlertDialog(onDismissRequest = {}, title = { Text(tr("Exporting", "Mengekspor")) },
            text = {
                Column {
                    Text(p.stage)
                    LinearProgressIndicator(progress = { p.fraction.coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 12.dp))
                    Meta("${(p.fraction * 100).roundToInt().coerceIn(0, 100)}%", Modifier.padding(top = 8.dp))
                }
            }, confirmButton = { TextButton(onClick = session::cancelExport) { Text(tr("Cancel", "Batal")) } })
    }
    session.stagedExport?.let { (file, format) ->
        AlertDialog(onDismissRequest = session::discardExport, title = { Text(tr("Export ready", "Ekspor siap")) },
            text = {
                Column {
                    Text("${format.name.replace('_', ' ')} · ${(file.length() + 1023) / 1024} KiB")
                    Row {
                        Action(tr("Open", "Buka")) {
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file)
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, format.mime)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                                .onFailure { session.notice = "No compatible viewer is installed" }
                        }
                        Action(tr("Share", "Bagikan")) {
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file)
                            val send = Intent(Intent.ACTION_SEND).setType(format.mime).putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            send.clipData = ClipData.newUri(context.contentResolver, scene.title, uri)
                            context.startActivity(Intent.createChooser(send, scene.title))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                save.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).setType(format.mime).addCategory(Intent.CATEGORY_OPENABLE)
                    .putExtra(Intent.EXTRA_TITLE, "${scene.title.replace('/', '_')}.${format.ext}"))
            }) { Text(tr("Save file", "Simpan berkas")) } },
            dismissButton = { TextButton(onClick = session::discardExport) { Text(tr("Discard copy", "Buang salinan")) } })
    }
}
internal fun fpsLabel(rate: Rate) = if (rate.denominator == 1) rate.numerator.toString() else "%.2f".format(java.util.Locale.ROOT, rate.numerator.toDouble() / rate.denominator)
internal fun timecode(time: Long): String = "%02d:%02d.%03d".format(java.util.Locale.ROOT, time / 60_000_000, time / 1_000_000 % 60, time / 1_000 % 1000)

@Composable
private fun ExportDialog(scene: Scene, time: Long, dismiss: () -> Unit, accept: (ExportRequest) -> Unit) {
    var format by rememberSaveable { mutableStateOf(ExportFormat.MP4) }
    var width by rememberSaveable { mutableStateOf(scene.width.toString()) }
    var height by rememberSaveable { mutableStateOf(scene.height.toString()) }
    var fps by rememberSaveable { mutableStateOf(fpsLabel(scene.rate)) }
    var rate by rememberSaveable { mutableStateOf("8") }
    var quality by rememberSaveable { mutableFloatStateOf(92f) }
    var media by rememberSaveable { mutableStateOf(true) }
    val raster = format in setOf(ExportFormat.MP4, ExportFormat.HEVC, ExportFormat.PNG, ExportFormat.JPEG, ExportFormat.PNG_SEQUENCE)
    val timed = format in setOf(ExportFormat.MP4, ExportFormat.HEVC, ExportFormat.PNG_SEQUENCE)
    val encoded = format in setOf(ExportFormat.MP4, ExportFormat.HEVC)
    val settings = runCatching {
        val w = if (raster) requireNotNull(width.toIntOrNull()) else scene.width
        val h = if (raster) requireNotNull(height.toIntOrNull()) else scene.height
        require(w in 16..4096 && h in 16..4096 && w.toLong() * h <= 8_847_360)
        require(!encoded || (w % 2 == 0 && h % 2 == 0))
        val f = if (!timed) scene.rate else if (fps == "29.97") Rate(30_000, 1001) else Rate(requireNotNull(fps.toIntOrNull()))
        val bits = if (encoded) (requireNotNull(rate.toDoubleOrNull()).also { require(it in .1..100.0) } * 1_000_000).toInt() else 8_000_000
        ExportRequest(format, time, w, h, f, bits, quality.roundToInt(), media)
    }.getOrNull()
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr("Export", "Ekspor")) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Choice(format.name.replace('_', ' '), ExportFormat.entries.map { it.name.replace('_', ' ') }) { format = ExportFormat.entries[it] }
            if (raster) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabelField(tr("Width", "Lebar"), width, Modifier.weight(1f), true) { width = it.take(4) }
                LabelField(tr("Height", "Tinggi"), height, Modifier.weight(1f), true) { height = it.take(4) }
            }
            if (timed) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LabelField("FPS", fps, Modifier.weight(1f), true) { fps = it.take(5) }
                if (encoded) LabelField("Mb/s", rate, Modifier.weight(1f), true) { rate = it.take(6) }
            }
            if (format == ExportFormat.JPEG) {
                Text("${tr("JPEG quality", "Kualitas JPEG")} · ${quality.roundToInt()}")
                Slider(quality, { quality = it }, valueRange = 10f..100f)
            }
            if (format == ExportFormat.PACKAGE) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Include local media and fonts", "Sertakan media dan font lokal"), Modifier.weight(1f))
                Switch(media, { media = it })
            }
            if (format == ExportFormat.SVG) Text(tr("Exports supported vector layers at the playhead.", "Ekspor lapisan vektor yang didukung pada playhead."), color = Muted)
            if (format == ExportFormat.XML) Text(tr("Aevix XML uses its own versioned schema.", "Aevix XML memakai skema berversi sendiri."), color = Muted)
            if (encoded && settings != null) Meta("~${(settings.bitrate * scene.durationUs / 8_000_000_000_000.0).let { "%.1f".format(it) }} MB video")
            if (settings == null) Text(tr("Check dimensions, frame rate and bitrate.", "Periksa dimensi, FPS, dan bitrate."), color = ErrorInk)
        }
    }, confirmButton = { TextButton(enabled = settings != null, onClick = { settings?.let(accept) }) { Text(tr("Render", "Render")) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(tr("Cancel", "Batal")) } })
}

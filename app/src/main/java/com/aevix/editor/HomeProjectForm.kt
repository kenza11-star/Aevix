package com.aevix.editor

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class CanvasRatio(val label: String, val x: Int, val y: Int) {
    fun dimensions(shorterSide: Int): Pair<Int, Int> {
        fun side(value: Int) = (shorterSide.toDouble() * value / min(x, y) / 2.0).roundToInt() * 2
        return side(x) to side(y)
    }
}

private val canvasRatios = listOf(
    CanvasRatio("9:16", 9, 16), CanvasRatio("16:9", 16, 9), CanvasRatio("1:1", 1, 1),
    CanvasRatio("4:5", 4, 5), CanvasRatio("4:3", 4, 3), CanvasRatio("3:4", 3, 4),
    CanvasRatio("21:9", 21, 9),
)
private val resolutions = listOf(270, 360, 480, 540, 720, 1080, 1440, 2160)
private val rates = listOf("12", "15", "18", "20", "23.976", "24", "25", "29.97", "30", "48", "50", "59.94", "60")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProjectForm(project: Scene, edit: Boolean, dismiss: () -> Unit, accept: (Scene) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val projectLabel = tr("Project", "Proyek")
    val elementLabel = tr("Element", "Elemen")
    val templateLabel = tr("Template", "Templat")
    val labels = mapOf(SceneType.PROJECT to projectLabel, SceneType.ELEMENT to elementLabel, SceneType.TEMPLATE to templateLabel)
    val defaults = mapOf(
        SceneType.PROJECT to tr("New project", "Proyek baru"),
        SceneType.ELEMENT to tr("New element", "Elemen baru"),
        SceneType.TEMPLATE to tr("New template", "Templat baru"),
    )
    var type by rememberSaveable { mutableStateOf(project.type) }
    var title by rememberSaveable { mutableStateOf(if (edit) project.title else defaults.getValue(type)) }
    var width by rememberSaveable { mutableStateOf(project.width.toString()) }
    var height by rememberSaveable { mutableStateOf(project.height.toString()) }
    var ratio by rememberSaveable {
        mutableStateOf(canvasRatios.firstOrNull { it.dimensions(min(project.width, project.height)) == (project.width to project.height) }?.label.orEmpty())
    }
    var fps by rememberSaveable { mutableStateOf(project.rate.label()) }
    var customRate by rememberSaveable { mutableStateOf(fps !in rates) }
    var length by rememberSaveable { mutableStateOf((project.durationUs / 1_000_000.0).toString()) }
    var background by rememberSaveable { mutableStateOf(colorHex(project.background)) }
    var customBackground by rememberSaveable { mutableStateOf(false) }
    val valid = remember(project, type, title, width, height, fps, length, background) {
        runCatching {
            val duration = (requireNotNull(length.toDoubleOrNull()) * 1_000_000).toLong()
            require(project.layers.all { it.outUs <= duration })
            project.copy(type = type, title = title.trim(), width = requireNotNull(width.toIntOrNull()), height = requireNotNull(height.toIntOrNull()),
                rate = parseRate(fps), durationUs = duration, background = parseColor(background)).validated()
        }.getOrNull()
    }
    val codecs by produceState<List<MediaCodecInfo.CodecCapabilities>?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder }.flatMap { encoder ->
                    encoder.supportedTypes.filter { it == MediaFormat.MIMETYPE_VIDEO_AVC || it == MediaFormat.MIMETYPE_VIDEO_HEVC }
                        .mapNotNull { type -> runCatching { encoder.getCapabilitiesForType(type) }.getOrNull() }
                }
            }.getOrNull()
        }
    }
    val videoSupported = remember(valid?.width, valid?.height, valid?.rate, codecs) {
        val candidate = valid ?: return@remember null
        val encoders = codecs ?: return@remember null
        candidate.width % 2 == 0 && candidate.height % 2 == 0 && encoders.any {
            it.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) &&
                runCatching { it.videoCapabilities?.areSizeAndRateSupported(candidate.width, candidate.height,
                    candidate.rate.numerator.toDouble() / candidate.rate.denominator) == true }.getOrDefault(false)
        }
    }
    val backgrounds = listOf(
        tr("Midnight", "Gelap") to 0xFF23272B.toInt(), tr("White", "Putih") to -1,
        tr("Black", "Hitam") to 0xFF000000.toInt(), tr("Blue", "Biru") to 0xFF246BC4.toInt(),
        tr("Transparent", "Transparan") to 0,
    )
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheetState, containerColor = colors.surface,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 13.dp, topEnd = 13.dp)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(start = 18.dp, end = 18.dp, bottom = 13.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 47.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (edit) tr("Project settings", "Pengaturan proyek") else defaults.getValue(type),
                    Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Button(onClick = { valid?.let(accept) }, enabled = valid != null, shape = HomeShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(if (edit) tr("Save", "Simpan") else tr("Create", "Buat"))
                }
                IconButton(onClick = dismiss) { HomeIcon(HomeGlyph.CLOSE, tr("Close", "Tutup")) }
            }
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                if (!edit) {
                    Row(Modifier.fillMaxWidth().padding(bottom = 9.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        labels.forEach { (kind, label) ->
                            HomeFilter(label, kind == type) {
                                if (title.isBlank() || title == defaults[type]) title = defaults.getValue(kind)
                                type = kind
                            }
                        }
                    }
                }
                LabelField(tr("Name", "Nama"), title, Modifier.fillMaxWidth()) { title = it.take(120) }
                Text(tr("Aspect ratio", "Rasio aspek"), Modifier.padding(top = 12.dp, bottom = 4.dp), fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    canvasRatios.forEach { format ->
                        val shorter = min(width.toIntOrNull() ?: 720, height.toIntOrNull() ?: 720)
                        val (w, h) = format.dimensions(shorter.coerceIn(16, 2160))
                        HomeFilter(format.label, ratio == format.label) {
                            ratio = format.label
                            width = w.toString()
                            height = h.toString()
                        }
                    }
                    HomeFilter(tr("Custom", "Kustom"), ratio.isEmpty()) { ratio = "" }
                }
                Spacer(Modifier.height(5.dp))
                if (ratio.isEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LabelField(tr("Width", "Lebar"), width, Modifier.weight(1f), numeric = true) { width = it.onlyNumbers(4) }
                        LabelField(tr("Height", "Tinggi"), height, Modifier.weight(1f), numeric = true) { height = it.onlyNumbers(4) }
                    }
                } else {
                    val active = canvasRatios.first { it.label == ratio }
                    val offered = resolutions.map { size -> size to active.dimensions(size) }.filter { (_, dims) ->
                        max(dims.first, dims.second) <= 4096 && dims.first.toLong() * dims.second <= 8_847_360L
                    }
                    FormSelection(tr("Resolution", "Resolusi"), "$width × $height", offered.map { (size, dims) ->
                        "${size}p · ${dims.first} × ${dims.second}"
                    }) { index ->
                        val dims = offered[index].second
                        width = dims.first.toString()
                        height = dims.second.toString()
                    }
                }
                FormSelection(tr("Frame rate", "Laju bingkai"), "$fps fps", rates.map { "$it fps" } + tr("Custom", "Kustom")) { index ->
                    customRate = index == rates.size
                    if (!customRate) fps = rates[index]
                }
                if (customRate) LabelField("FPS", fps, Modifier.fillMaxWidth(), numeric = true) { fps = it.take(9) }
                val backgroundName = backgrounds.firstOrNull { colorHex(it.second) == background }?.first
                FormSelection(tr("Background", "Latar"), backgroundName ?: background, backgrounds.map { it.first } + tr("Custom", "Kustom"),
                    swatch = runCatching { Color(parseColor(background)) }.getOrNull()) { index ->
                    customBackground = index == backgrounds.size
                    if (!customBackground) background = colorHex(backgrounds[index].second)
                }
                if (customBackground) LabelField("#AARRGGBB", background, Modifier.fillMaxWidth()) { background = it.take(9) }
                LabelField(tr("Duration (seconds)", "Durasi (detik)"), length, Modifier.fillMaxWidth(), numeric = true) { length = it.take(10) }
                when {
                    valid == null -> Text(tr("Check the name, canvas size, frame rate, background and layer timing.",
                        "Periksa nama, ukuran kanvas, FPS, latar dan waktu lapisan."), Modifier.padding(top = 9.dp),
                        color = colors.error, fontSize = 12.sp)
                    videoSupported == false -> Text(tr("Choose a supported size and frame rate in Export to save video on this device.",
                        "Pilih ukuran dan FPS yang didukung di Ekspor untuk menyimpan video pada perangkat ini."), Modifier.padding(top = 9.dp),
                        color = colors.onSurfaceVariant, fontSize = 12.sp)
                }
            }
        }
    }
}

private fun String.onlyNumbers(maxLength: Int) = filter { it in '0'..'9' }.take(maxLength)

private fun parseRate(label: String): Rate = when (label.trim()) {
    "23.976" -> Rate(24_000, 1001)
    "29.97" -> Rate(30_000, 1001)
    "59.94" -> Rate(60_000, 1001)
    else -> {
        val segments = label.trim().split('/')
        require(segments.size in 1..2)
        Rate(segments[0].toInt(), segments.getOrNull(1)?.toInt() ?: 1)
    }
}

internal fun Rate.label(): String = when {
    denominator == 1 -> numerator.toString()
    this == Rate(24_000, 1001) -> "23.976"
    this == Rate(30_000, 1001) -> "29.97"
    this == Rate(60_000, 1001) -> "59.94"
    else -> "$numerator/$denominator"
}

@Composable
private fun FormSelection(label: String, value: String, entries: List<String>, swatch: Color? = null, select: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 47.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), fontSize = 13.sp)
        Box {
            OutlinedButton(onClick = { open = true }, shape = HomeShape, contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp)) {
                if (swatch != null) Box(Modifier.padding(end = 7.dp).size(13.dp).background(swatch, HomeShape))
                Text(value, fontSize = 12.sp)
                Text("⌄", Modifier.padding(start = 9.dp), fontSize = 14.sp)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 330.dp)) {
                entries.forEachIndexed { index, option ->
                    DropdownMenuItem(text = { Text(option, fontSize = 13.sp) }, onClick = { open = false; select(index) })
                }
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun SettingsDialog(session: EditorSession, dismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (colors.background.luminance() < .3f) {
        AlertDialog(onDismissRequest = dismiss, title = { Text(tr("Settings", "Pengaturan")) },
            text = { SettingsContent(session, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = dismiss) { Text(tr("Done", "Selesai")) } })
    } else {
        Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.matchParentSize().clickable(onClick = dismiss))
                Surface(Modifier.widthIn(max = 332.dp).fillMaxWidth(.88f).fillMaxHeight(), color = colors.surface) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(start = 17.dp, end = 12.dp, top = 8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Settings", "Pengaturan"), Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            IconButton(onClick = dismiss) { HomeIcon(HomeGlyph.CLOSE, tr("Close settings", "Tutup pengaturan")) }
                        }
                        SettingsContent(session, Modifier.verticalScroll(rememberScrollState()))
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsContent(session: EditorSession, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(tr("Preview quality", "Kualitas pratinjau"), fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            PreviewQuality.entries.forEach { quality ->
                HomeFilter(quality.name.lowercase().replaceFirstChar(Char::titlecase), quality == session.previewQuality) { session.quality(quality) }
            }
        }
        Row(Modifier.fillMaxWidth().toggleable(session.adaptive, role = Role.Switch, onValueChange = { session.quality(session.previewQuality, it) }),
            verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Adapt under thermal pressure", "Sesuaikan saat perangkat panas"), Modifier.weight(1f), fontSize = 13.sp)
            Switch(session.adaptive, onCheckedChange = null)
        }
        HorizontalDivider(color = colors.outlineVariant)
        Text(tr("Language", "Bahasa"), fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            HomeFilter("English", session.language == "en") { session.language("en") }
            HomeFilter("Indonesia", session.language == "id") { session.language("id") }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Text(tr("Local storage", "Penyimpanan lokal"), fontWeight = FontWeight.SemiBold)
        Text(tr("Save an Aevix package with media before uninstalling. Uninstalling removes your local projects.",
            "Simpan paket Aevix dengan media sebelum menghapus aplikasi. Penghapusan aplikasi juga menghapus proyek lokal."),
            color = colors.onSurfaceVariant, fontSize = 13.sp)
        HorizontalDivider(color = colors.outlineVariant)
        Text(tr("Asset credits", "Kredit aset"), fontWeight = FontWeight.SemiBold)
        Text(tr("Aevix shapes, templates and mark are original. Android supplies the default fonts.",
            "Bentuk, templat dan logo Aevix dibuat secara orisinal. Font bawaan disediakan Android."),
            color = colors.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
    }
}

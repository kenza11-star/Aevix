package com.aevix.editor

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

private val mediaKinds = setOf(Kind.IMAGE, Kind.VIDEO, Kind.AUDIO)
private val visualMediaKinds = setOf(Kind.IMAGE, Kind.VIDEO)
private val mediaFillKinds = setOf(Kind.SHAPE, Kind.VECTOR, Kind.SOLID)

internal fun replaceLayerAsset(layer: Layer, source: Layer, font: Boolean = false, fill: Boolean = false): Layer {
    val asset = requireNotNull(source.asset) { "Replacement has no local asset" }
    if (font) {
        require(layer.kind == Kind.TEXT) { "Fonts can be assigned to text layers" }
        return layer.copy(font = asset)
    }
    if (fill) {
        require(layer.kind in mediaFillKinds && source.kind == Kind.IMAGE) { "Choose a local still image for media fill" }
        return layer.copy(asset = asset, assetName = source.assetName, fill = FillMode.MEDIA)
    }
    require(layer.kind in mediaKinds && layer.kind == source.kind) { "Replacement must have the same media type" }
    return layer.copy(asset = asset, assetName = source.assetName)
}

private enum class AssetRole { MEDIA, FILL, FONT }
private data class AssetSlot(val layer: Layer, val role: AssetRole, val digest: String?)

private fun List<Layer>.assetSlots(): List<AssetSlot> = mapNotNull { layer ->
    when {
        layer.kind in mediaKinds -> AssetSlot(layer, AssetRole.MEDIA, layer.asset)
        layer.kind in mediaFillKinds && layer.fill == FillMode.MEDIA -> AssetSlot(layer, AssetRole.FILL, layer.asset)
        layer.kind == Kind.TEXT && isDigest(layer.font) -> AssetSlot(layer, AssetRole.FONT, layer.font)
        else -> null
    }
}

@Composable
private fun availableAssets(store: ProjectStore, digests: List<String>, revision: Int): Set<String>? =
    key(store, digests, revision) {
        produceState<Set<String>?>(initialValue = null) {
            value = withContext(Dispatchers.IO) {
                digests.filterTo(mutableSetOf()) { digest -> runCatching { store.assetFile(digest).isFile }.getOrDefault(false) }
            }
        }.value
    }

private fun replacementTypes(kind: Kind, fill: Boolean): Array<String> = when {
    fill -> arrayOf("image/*")
    kind == Kind.IMAGE -> arrayOf("image/*")
    kind == Kind.VIDEO -> arrayOf("video/*")
    kind == Kind.AUDIO -> arrayOf("audio/*")
    else -> arrayOf("*/*")
}

@Composable
internal fun MediaWorkflow(session: EditorSession, layer: Layer, modifier: Modifier = Modifier) {
    val fill = layer.kind in mediaFillKinds
    if (layer.kind !in mediaKinds && !fill) return
    val currentSceneId = session.scene?.id
    var targetLayerId by rememberSaveable(currentSceneId) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = targetLayerId
        targetLayerId = null
        if (uri != null && target != null && session.scene?.id == currentSceneId) {
            session.importMedia(listOf(uri), replace = target, fill = fill)
        }
    }
    val asset = layer.asset
    val revision = session.assetRevision
    val info = key(session.store, asset, revision) {
        produceState<MediaInfo?>(initialValue = null) {
            if (asset != null) value = withContext(Dispatchers.IO) {
                runCatching { probeMedia(session.store.assetFile(asset)) }.getOrNull()
            }
        }.value
    }
    val files = availableAssets(session.store, listOfNotNull(asset), revision)
    val empty = asset == null && fill && layer.fill != FillMode.MEDIA
    val missing = !empty && (asset == null || (files != null && asset !in files))
    val title = when {
        missing -> tr("Missing media", "Media hilang")
        empty -> tr("Choose fill media", "Pilih media isian")
        else -> layer.assetName ?: tr("Local media", "Media lokal")
    }
    val previewLayer = if (fill) layer.copy(kind = Kind.IMAGE) else layer
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MediaThumbnail(session.store, previewLayer, Modifier.size(48.dp), missing, revision)
            Column(Modifier.weight(1f)) {
                Text(title, color = if (missing) ErrorInk else Ink, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val detail = if (missing) layer.assetName else info?.let(::mediaDetails)
                if (!detail.isNullOrBlank()) Meta(detail)
            }
            Action(when {
                empty -> tr("Browse", "Jelajahi")
                missing -> tr("Relink", "Tautkan lagi")
                else -> tr("Replace", "Ganti")
            }, !layer.locked) {
                targetLayerId = layer.id
                picker.launch(replacementTypes(layer.kind, fill))
            }
        }
        if (layer.kind != Kind.AUDIO && !empty) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Meta(tr("Sizing", "Ukuran"), Modifier.weight(1f))
                Sizing.entries.forEach { sizing ->
                    val label = when (sizing) {
                        Sizing.FIT -> tr("Fit", "Pas")
                        Sizing.FILL -> tr("Crop", "Pangkas")
                        Sizing.STRETCH -> tr("Stretch", "Rentang")
                    }
                    Action(label, !layer.locked, layer.sizing == sizing) {
                        session.updateUnlocked(layer.id) { it.copy(sizing = sizing) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LocalMediaStrip(session: EditorSession, onSelect: (Layer) -> Unit, modifier: Modifier = Modifier) {
    val media = session.scene?.layers.orEmpty().filter { it.kind in visualMediaKinds && it.asset != null }.distinctBy(Layer::asset)
    val available = availableAssets(session.store, media.mapNotNull(Layer::asset), session.assetRevision)
    val sources = media.filter { available?.contains(it.asset) == true }
    if (sources.isEmpty()) return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Meta(tr("In this project", "Dalam proyek ini"))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(sources, key = Layer::id) { source ->
                Column(Modifier.width(76.dp).clip(CompactShape)
                    .clickable(onClickLabel = tr("Add local media", "Tambahkan media lokal")) { onSelect(source) }) {
                    MediaThumbnail(session.store, source, Modifier.fillMaxWidth().height(46.dp), revision = session.assetRevision)
                    Meta(source.assetName ?: source.name, Modifier.padding(horizontal = 3.dp, vertical = 4.dp))
                }
            }
        }
    }
}

@Composable
internal fun MediaThumbnail(store: ProjectStore, layer: Layer, modifier: Modifier = Modifier,
                            missing: Boolean = false, revision: Int = 0) {
    val asset = layer.asset
    val bitmap = key(store, asset, layer.kind, layer.mediaOffsetUs, layer.reverse, missing, revision) {
        produceState<Bitmap?>(initialValue = null) {
            if (asset != null && !missing && layer.kind in visualMediaKinds) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        val file = store.assetFile(asset)
                        if (!file.isFile) return@runCatching null
                        if (layer.kind == Kind.IMAGE) decodeImage(file, 120)
                        else VideoSource(file).use { it.frame(layer, layer.inUs, 120) }
                    }.getOrNull()
                }
            }
        }.value
    }
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    Box(modifier.clip(CompactShape).background(Raised).border(1.dp, if (missing) ErrorInk.copy(.7f) else Line, CompactShape),
        contentAlignment = Alignment.Center) {
        if (image != null) Image(image, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (layer.kind == Kind.TEXT) Text("Aa", color = if (missing) ErrorInk else Muted, fontSize = 17.sp)
        else Canvas(Modifier.size(23.dp)) {
            val ink = if (missing) ErrorInk else Muted
            val w = size.width
            val h = size.height
            val stroke = 1.25.dp.toPx()
            if (layer.kind == Kind.AUDIO) {
                listOf(.2f, .55f, .88f, .62f, .28f).forEachIndexed { index, height ->
                    val x = (index + 1) * w / 6
                    drawLine(ink, Offset(x, h * (.5f - height / 2)), Offset(x, h * (.5f + height / 2)), stroke)
                }
            } else {
                drawRect(ink, Offset(.08f * w, .16f * h), Size(.84f * w, .68f * h), style = Stroke(stroke))
                drawCircle(ink, .075f * w, Offset(.69f * w, .36f * h))
                drawLine(ink, Offset(.1f * w, .73f * h), Offset(.38f * w, .47f * h), stroke)
                drawLine(ink, Offset(.38f * w, .47f * h), Offset(.7f * w, .8f * h), stroke)
            }
        }
    }
}

private fun mediaDetails(info: MediaInfo): String = buildList {
    if (info.width > 0 && info.height > 0) add("${info.width} × ${info.height}")
    if (info.durationUs > 0L) add(String.format(Locale.ROOT, "%.2f s", info.durationUs / 1_000_000.0))
}.joinToString(" · ")

@Composable
internal fun SceneAssetReviewDialog(session: EditorSession, onDismiss: () -> Unit) {
    val scene = session.scene ?: return
    val slots = scene.layers.assetSlots()
    val available = availableAssets(session.store, slots.mapNotNull(AssetSlot::digest).distinct(), session.assetRevision)
    var targetLayerId by rememberSaveable(scene.id) { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val selected = slots.firstOrNull { it.layer.id == targetLayerId }
        targetLayerId = null
        if (uri != null && selected != null && session.scene?.id == scene.id) {
            session.importMedia(listOf(uri), replace = selected.layer.id, font = selected.role == AssetRole.FONT,
                fill = selected.role == AssetRole.FILL)
        }
    }
    val missingCount = slots.count { it.digest == null || (available != null && it.digest !in available) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(tr("Project media", "Media proyek")) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (slots.isEmpty()) Text(tr("No media or imported fonts in this project.",
                "Tidak ada media atau font impor dalam proyek ini."), color = Muted, fontSize = 13.sp)
            else if (available == null) Meta(tr("Checking local files…", "Memeriksa file lokal…"))
            else Meta(tr("${slots.size} referenced · $missingCount missing", "${slots.size} referensi · $missingCount hilang"),
                color = if (missingCount > 0) ErrorInk else Muted)
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(slots, key = { it.layer.id }) { slot ->
                    val missing = slot.digest == null || (available != null && slot.digest !in available)
                    AssetReviewRow(session, slot, missing) {
                        targetLayerId = slot.layer.id
                        picker.launch(if (slot.role == AssetRole.FONT) arrayOf("*/*") else
                            replacementTypes(slot.layer.kind, slot.role == AssetRole.FILL))
                    }
                }
                items(scene.diagnostics) { message -> Text(message, color = Muted, fontSize = 12.sp) }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(tr("Done", "Selesai")) } })
}

@Composable
private fun AssetReviewRow(session: EditorSession, slot: AssetSlot, missing: Boolean, replace: () -> Unit) {
    val layer = slot.layer
    val preview = if (slot.role == AssetRole.FILL) layer.copy(kind = Kind.IMAGE) else layer
    val fileLabel = when (slot.role) {
        AssetRole.FONT -> tr("Imported font", "Font impor")
        AssetRole.FILL -> layer.assetName ?: tr("Media fill", "Isian media")
        AssetRole.MEDIA -> layer.assetName ?: when (layer.kind) {
            Kind.AUDIO -> tr("Audio", "Audio")
            Kind.VIDEO -> tr("Video", "Video")
            else -> tr("Image", "Gambar")
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MediaThumbnail(session.store, preview, Modifier.size(42.dp), missing, session.assetRevision)
        Column(Modifier.weight(1f)) {
            Text(layer.name, color = Ink, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Meta(if (missing) tr("Missing · $fileLabel", "Hilang · $fileLabel") else fileLabel, color = if (missing) ErrorInk else Muted)
        }
        Action(if (missing) tr("Relink", "Tautkan") else tr("Replace", "Ganti"), enabled = !layer.locked, onClick = replace)
    }
}

@Composable
internal fun ImportReviewDialog(session: EditorSession) {
    val pending = session.pendingImport ?: return
    val existingIds = if (pending.mergeInto != null) session.scene?.layers.orEmpty().map(Layer::id).toSet() else emptySet()
    val incomingLayers = pending.scene?.layers.orEmpty().filterNot { it.id in existingIds }
    val slots = incomingLayers.assetSlots()
    val available = availableAssets(session.store, slots.mapNotNull(AssetSlot::digest).distinct(), session.assetRevision)
    val missing = slots.filter { it.digest == null || (available != null && it.digest !in available) }
    val dismiss = { session.pendingImport = null }
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr("Import review", "Tinjau impor")) }, text = {
        Column(Modifier.heightIn(max = 390.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pending.sourceName?.let { Text(it, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
            pending.format?.let { Meta(it) }
            if (pending.counts.isNotBlank()) Meta(pending.counts, color = Accent)
            pending.scene?.let { incoming ->
                val count = incomingLayers.size
                Text(if (pending.mergeInto == null) tr("${incoming.title} · $count layers", "${incoming.title} · $count lapisan")
                else tr("$count layers to add", "$count lapisan akan ditambahkan"), fontSize = 13.sp)
            }
            if (slots.isNotEmpty() && available == null) Meta(tr("Checking local files…", "Memeriksa file lokal…"))
            if (missing.isNotEmpty()) {
                Text(tr("${missing.size} missing dependencies", "${missing.size} dependensi hilang"), color = ErrorInk, fontSize = 13.sp)
                missing.forEach { slot ->
                    val label = if (slot.role == AssetRole.FONT) tr("font", "font") else slot.layer.assetName ?: tr("media", "media")
                    Text("${slot.layer.name} · $label", color = Muted, fontSize = 12.sp)
                }
                Text(tr("Relink these files in Project media after import.", "Tautkan file ini di Media proyek setelah impor."),
                    color = Muted, fontSize = 12.sp)
            }
            pending.messages.distinct().forEach { Text(it, color = Muted, fontSize = 13.sp) }
        }
    }, confirmButton = {
        if (pending.scene != null) TextButton(onClick = { session.acceptImport(pending) }, enabled = slots.isEmpty() || available != null) {
            Text(tr("Import", "Impor"))
        }
    }, dismissButton = { TextButton(onClick = dismiss) { Text(tr("Close", "Tutup")) } })
}

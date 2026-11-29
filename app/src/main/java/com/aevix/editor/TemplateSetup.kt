package com.aevix.editor

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val POSTCARD_IMAGE_SLOT = "588e8c88-9015-40fc-a32c-43c2c54f94e9"

private val builtInTemplates by lazy {
    val duration = 5_000_000L
    val teal = 0xFF9BDECD.toInt()
    val navy = 0xFF18384B.toInt()
    val canvas = 0xFFF6EADD.toInt()
    val ease = Curve(.28f, .1f, .24f, 1f)
    val photo = Layer(id = POSTCARD_IMAGE_SLOT, name = "Cover image", shape = "rectangle", x = 0f, y = -42f, width = 752f, height = 430f,
        color = navy, sizing = Sizing.FILL, outUs = duration,
        vector = VectorArt(stops = listOf(Stop(0f, navy), Stop(1f, 0xFF317E79.toInt()))),
        tracks = mapOf("sx" to listOf(Key(0, 1f, ease), Key(duration, 1.05f)), "sy" to listOf(Key(0, 1f, ease), Key(duration, 1.05f))))
    val postcard = Scene(id = starterId("postcard"), title = "Travel postcard", type = SceneType.TEMPLATE,
        width = 900, height = 780, durationUs = duration, background = canvas,
        layers = listOf(
            Layer(name = "Photo border", kind = Kind.SOLID, y = -42f, width = 808f, height = 482f, color = 0xFFFFFFFF.toInt(), outUs = duration),
            photo,
            Layer(name = "Stamp", shape = "ellipse", x = 311f, y = 197f, width = 114f, height = 114f, color = teal, outUs = duration,
                tracks = mapOf("rotation" to listOf(Key(0, 0f), Key(duration, 360f)))),
            Layer(name = "Title", kind = Kind.TEXT, x = -30f, y = 234f, width = 700f, height = 105f, text = "COAST JOURNAL",
                color = navy, fontSize = 56f, alignment = TextAlign.LEFT, outUs = duration,
                tracks = mapOf("y" to listOf(Key(0, 256f, ease), Key(700_000, 234f)))),
            Layer(name = "Subtitle", kind = Kind.TEXT, x = -30f, y = 312f, width = 700f, height = 45f, text = "A DAY BY THE WATER",
                color = 0xFF28665F.toInt(), fontSize = 26f, alignment = TextAlign.LEFT, letterSpacing = .12f, outUs = duration),
        ))
    listOf(postcard) + templates.map { it.create().copy(id = starterId(it.id), type = SceneType.TEMPLATE) }
}

private fun starterId(key: String) = UUID.nameUUIDFromBytes("aevix-local-starter/$key".toByteArray()).toString()

internal fun starterTemplates(): List<Scene> = builtInTemplates

internal fun starterCategory(scene: Scene): String = when (scene.title) {
    "Travel postcard" -> "Photo"
    else -> templates.firstOrNull { it.title == scene.title }?.category ?: "Project"
}

private fun isStarterImageSlot(layer: Layer): Boolean = layer.kind == Kind.SHAPE && layer.id == POSTCARD_IMAGE_SLOT

private fun isTemplateMedia(layer: Layer): Boolean = isStarterImageSlot(layer) || layer.kind in setOf(Kind.IMAGE, Kind.VIDEO, Kind.AUDIO)

internal fun replaceTemplateMedia(original: Layer, incoming: Layer): Layer {
    val expected = if (isStarterImageSlot(original)) Kind.IMAGE else original.kind
    require(isTemplateMedia(original) && incoming.kind == expected && incoming.asset != null) {
        "Choose the same media type as this slot"
    }
    return original.copy(kind = expected, asset = incoming.asset, assetName = incoming.assetName)
}

@Composable
internal fun TemplateSetup(
    source: Scene,
    session: EditorSession,
    dismiss: () -> Unit,
    onContinue: (Scene) -> Unit,
    allowSaveTemplate: Boolean = false,
) {
    MaterialTheme(colorScheme = HomeColorScheme) {
        TemplateSetupContent(source, session, dismiss, onContinue, allowSaveTemplate)
    }
}

@Composable
private fun TemplateSetupContent(
    source: Scene,
    session: EditorSession,
    dismiss: () -> Unit,
    onContinue: (Scene) -> Unit,
    allowSaveTemplate: Boolean,
) {
    var draft by remember(source) { mutableStateOf(source) }
    var title by rememberSaveable(source.id) { mutableStateOf(source.title) }
    var saveTemplate by rememberSaveable(source.id) { mutableStateOf(false) }
    var time by rememberSaveable(source.id) { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var target by rememberSaveable(source.id) { mutableStateOf<String?>(null) }
    var activeSlot by rememberSaveable(source.id) { mutableStateOf<String?>(null) }
    var replacing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var warnings by remember { mutableStateOf<List<String>>(emptyList()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) playing = false }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val layerId = target
        target = null
        if (uri == null || layerId == null) return@rememberLauncherForActivityResult
        val snapshot = draft
        val old = snapshot.layers.firstOrNull { it.id == layerId } ?: return@rememberLauncherForActivityResult
        replacing = true
        message = null
        scope.launch {
            try {
                val replacement = withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val name = resolver.displayName(uri)
                    val incoming = resolver.openInputStream(uri)?.use { importMedia(session.store, it, name, snapshot, old.inUs) }
                        ?: error("File is unavailable")
                    replaceTemplateMedia(old, incoming)
                }
                draft = draft.edit(layerId) { latest -> replacement.copy(sizing = latest.sizing) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                message = error.message ?: "Could not replace media"
            } finally {
                replacing = false
            }
        }
    }
    LaunchedEffect(source.id, playing) {
        if (playing) {
            val initial = if (time + 1 >= source.durationUs) 0L else time
            val snapshot = draft
            val clock = PreviewAudioClock()
            val audioJob = if (snapshot.layers.any { it.visible && !it.muted && it.kind in setOf(Kind.AUDIO, Kind.VIDEO) }) {
                launch(Dispatchers.IO) {
                    try {
                        playAudio(context, session.store, snapshot, initial, clock)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        withContext(Dispatchers.Main) { message = error.message ?: "Preview audio is unavailable" }
                    } finally {
                        clock.reset()
                    }
                }
            } else null
            var originNs = withFrameNanos { it }
            var originUs = initial
            var waitingForAudio = audioJob != null
            try {
                while (playing) {
                    val now = withFrameNanos { it }
                    if (waitingForAudio && clock.settled) {
                        waitingForAudio = false
                        originNs = now
                    }
                    clock.time()?.let { audioTime ->
                        originNs = now
                        originUs = audioTime
                    }
                    val timestamp = if (waitingForAudio) initial else originUs + (now - originNs) / 1_000
                    time = minOf(timestamp, source.durationUs - 1)
                    if (time == source.durationUs - 1) playing = false
                }
            } finally {
                audioJob?.cancel()
            }
        }
    }
    val mediaSlots = remember(draft.layers) { draft.layers.filter(::isTemplateMedia) }
    val textSlots = remember(draft.layers) { draft.layers.filter { it.kind == Kind.TEXT } }
    val selected = mediaSlots.firstOrNull { it.id == activeSlot } ?: mediaSlots.firstOrNull()
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = true
                    isAppearanceLightNavigationBars = true
                }
            }
        }
        Surface(Modifier.fillMaxSize(), color = colors.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = dismiss) { HomeIcon(HomeGlyph.BACK, tr("Close template", "Tutup templat")) }
                    Column(Modifier.weight(1f)) {
                        Text(tr("Template setup", "Pengaturan templat"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        HomeMeta(source.title)
                    }
                    TextButton(onClick = {
                        val kind = if (saveTemplate && allowSaveTemplate) SceneType.TEMPLATE else SceneType.PROJECT
                        onContinue(draft.copy(id = newId(), title = title.trim(), type = kind).validated())
                    }, enabled = !replacing && title.isNotBlank()) { Text(tr("Continue", "Lanjut"), fontWeight = FontWeight.SemiBold) }
                }
                HorizontalDivider(color = colors.outlineVariant)
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    BoxWithConstraints(Modifier.fillMaxWidth().clip(HomeShape).background(Color(0xFF192A38)), contentAlignment = Alignment.Center) {
                        val ratio = draft.width.toFloat() / draft.height
                        val previewWidth = minOf(maxWidth, 273.dp * ratio)
                        AndroidView(
                            modifier = Modifier.width(previewWidth).height(previewWidth / ratio),
                            factory = { PreviewSurface(it, session.store) },
                            update = { view ->
                                view.onWarnings = { warnings = it }
                                val frame = draft.rate.time(draft.rate.frameAt(time))
                                view.submit(draft, frame, PreviewQuality.LITE, floatArrayOf(1f, 0f, 0f, 1f))
                            },
                            onReset = null,
                            onRelease = { it.dispose() },
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val timelineLabel = tr("Template timeline", "Linimasa templat")
                        IconButton(onClick = { playing = !playing }) {
                            HomeIcon(if (playing) HomeGlyph.PAUSE else HomeGlyph.PLAY,
                                if (playing) tr("Pause preview", "Jeda pratinjau") else tr("Play preview", "Putar pratinjau"))
                        }
                        Slider(
                            value = time.toFloat() / source.durationUs, onValueChange = {
                                playing = false
                                time = (it * source.durationUs).toLong().coerceIn(0, source.durationUs - 1)
                            }, modifier = Modifier.weight(1f).semantics { contentDescription = timelineLabel },
                        )
                        HomeMeta("${homeDuration(time)} / ${homeDuration(source.durationUs)}", Modifier.padding(start = 9.dp))
                    }
                    if (warnings.isNotEmpty()) {
                        Text(warnings.first(), fontSize = 12.sp, color = colors.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (mediaSlots.isNotEmpty()) {
                        Text(tr("Replace media", "Ganti media"), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            mediaSlots.forEach { media ->
                                TemplateMediaSlot(media, session.store, media.id == selected?.id, enabled = !replacing) {
                                    playing = false
                                    activeSlot = media.id
                                    target = media.id
                                    val mime = when (media.kind) { Kind.VIDEO -> "video/*"; Kind.AUDIO -> "audio/*"; else -> "image/*" }
                                    picker.launch(arrayOf(mime))
                                }
                            }
                        }
                        if (selected != null && selected.kind != Kind.AUDIO) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val names = mapOf(Sizing.FIT to tr("Fit", "Pas"), Sizing.FILL to tr("Crop", "Pangkas"), Sizing.STRETCH to tr("Stretch", "Regang"))
                                names.forEach { (mode, label) ->
                                    HomeFilter(label, selected.sizing == mode) { draft = draft.edit(selected.id) { it.copy(sizing = mode) } }
                                }
                            }
                        }
                    }
                    if (replacing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    message?.let { Text(it, fontSize = 12.sp, color = colors.error) }
                    if (textSlots.isNotEmpty()) {
                        Text(tr("Customize text", "Sesuaikan teks"), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        textSlots.forEach { layer ->
                            OutlinedTextField(value = layer.text,
                                onValueChange = { value -> draft = draft.edit(layer.id) { it.copy(text = value.take(4096)) } },
                                label = { Text(layer.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                modifier = Modifier.fillMaxWidth(), singleLine = false, maxLines = 3, shape = HomeShape,
                            )
                        }
                    }
                    LabelField(tr("Name", "Nama"), title, Modifier.fillMaxWidth()) { title = it.take(120) }
                    if (allowSaveTemplate) {
                        Row(Modifier.fillMaxWidth().toggleable(saveTemplate, role = Role.Switch, onValueChange = { saveTemplate = it }),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(tr("Save to My templates", "Simpan ke Templat saya"), Modifier.weight(1f), fontSize = 13.sp)
                            Switch(saveTemplate, onCheckedChange = null)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TemplateMediaSlot(layer: Layer, store: ProjectStore, selected: Boolean, enabled: Boolean, onPick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val isStarter = isStarterImageSlot(layer)
    val media by produceState<TemplateSlotPreview?>(null, store, layer.asset, layer.kind) {
        value = withContext(Dispatchers.IO) {
            val file = layer.asset?.let { runCatching { store.assetFile(it) }.getOrNull() }
            if (file?.isFile != true) TemplateSlotPreview(null, !isStarter)
            else {
                val bitmap = runCatching {
                    when (layer.kind) {
                        Kind.IMAGE -> decodeImage(file, 160)
                        Kind.VIDEO -> VideoSource(file).use { it.frame(layer, layer.inUs, 160) }
                        else -> null
                    }
                }.getOrNull()
                TemplateSlotPreview(bitmap, false)
            }
        }
    }
    Surface(onClick = onPick, enabled = enabled, modifier = Modifier.width(116.dp), color = colors.surface,
        shape = HomeShape, border = BorderStroke(1.dp, if (selected) colors.primary else colors.outlineVariant)) {
        Column(Modifier.padding(6.dp)) {
            HomeCover(media?.bitmap, Color(layer.color), Modifier.fillMaxWidth().height(47.dp))
            Text(layer.name, Modifier.padding(top = 3.dp), color = colors.onSurface, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
            val missing = media?.missing == true
            HomeMeta(if (missing) tr("Missing · relink", "Hilang · tautkan") else layer.assetName ?: tr("Choose file", "Pilih berkas"),
                color = if (missing) colors.error else colors.onSurfaceVariant)
        }
    }
}

private data class TemplateSlotPreview(val bitmap: android.graphics.Bitmap?, val missing: Boolean)

private fun ContentResolver.displayName(uri: Uri): String = query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
    if (it.moveToFirst()) it.getString(0) else null
} ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Local media"

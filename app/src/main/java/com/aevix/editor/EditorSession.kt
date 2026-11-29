package com.aevix.editor

import android.app.Application
import android.graphics.Typeface
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EditorSession(app: Application) : AndroidViewModel(app) {
    val store = ProjectStore(File(app.filesDir, "projects"))
    private val resolver = app.contentResolver
    private val preferences = app.getSharedPreferences("settings", 0)
    private val history = History()
    private val mutations = Channel<() -> Unit>(Channel.UNLIMITED)
    private var playJob: Job? = null
    private var playbackGeneration = 0
    private var exportJob: Job? = null
    private var copied: Layer? = null
    private data class LayerGesture(val original: Scene, val layer: String)
    private var gesture: LayerGesture? = null


    var projects by mutableStateOf<List<ProjectSummary>>(emptyList())
        private set
    var deleted by mutableStateOf<List<ProjectSummary>>(emptyList())
        private set
    var loading by mutableStateOf(true)
        private set
    var scene by mutableStateOf<Scene?>(null)
        private set
    var selection by mutableStateOf<Set<String>>(emptySet())
        private set
    var playhead by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var assetRevision by mutableStateOf(0)
        private set
    var notice by mutableStateOf<String?>(null)
    var progress by mutableStateOf<ExportProgress?>(null)
        private set
    var stagedExport by mutableStateOf<Pair<File, ExportFormat>?>(null)
        private set
    var pendingImport by mutableStateOf<PendingImport?>(null)
    var previewQuality by mutableStateOf(runCatching {
        PreviewQuality.valueOf(preferences.getString("quality", "BALANCED")!!)
    }.getOrDefault(PreviewQuality.BALANCED))
        private set
    var adaptive by mutableStateOf(preferences.getBoolean("adaptive", true))
        private set
    var language by mutableStateOf(preferences.getString("language", "en") ?: "en")
        private set
    val selected get() = scene?.layers?.lastOrNull { it.id in selection }

    init {
        viewModelScope.launch {
            for (work in mutations) {
                try {
                    val rows = withContext(Dispatchers.IO) { work(); store.list() to store.listTrash() }
                    projects = rows.first
                    deleted = rows.second
                } catch (e: Exception) {
                    ensureActive()
                    notice = e.message ?: "Could not update local projects"
                } finally { loading = false }
            }
        }
        mutations.trySend({})
    }

    fun quality(quality: PreviewQuality, auto: Boolean = adaptive) {
        previewQuality = quality
        adaptive = auto
        preferences.edit().putString("quality", quality.name).putBoolean("adaptive", auto).apply()
    }
    fun language(value: String) {
        language = value
        preferences.edit().putString("language", value).apply()
    }

    fun select(id: String, multi: Boolean = false) {
        selection = if (!multi) setOf(id) else if (id in selection) selection - id else selection + id
    }
    fun seek(time: Long) {
        val current = scene ?: return
        pause()
        playhead = current.rate.time(current.rate.frameAt(time.coerceIn(0, current.durationUs - 1)))
    }
    fun step(delta: Int) {
        val current = scene ?: return
        val last = current.rate.frameCount(current.durationUs) - 1
        seek(current.rate.time((current.rate.frameAt(playhead) + delta).coerceIn(0, last)))
    }
    fun play() {
        if (playing) { pause(); return }
        val current = scene ?: return
        val initial = if (current.rate.frameAt(playhead) >= current.rate.frameCount(current.durationUs) - 1) 0 else playhead
        playing = true
        val generation = ++playbackGeneration
        playJob = viewModelScope.launch {
            val clock = SystemClock.elapsedRealtimeNanos()
            val audioClock = PreviewAudioClock()
            val audioJob = if (current.layers.any { it.visible && !it.muted && (it.kind == Kind.AUDIO || it.kind == Kind.VIDEO) }) {
                launch(Dispatchers.IO) {
                    try {
                        playAudio(getApplication(), store, current, initial, audioClock)
                    } catch (e: Exception) {
                        ensureActive()
                        withContext(Dispatchers.Main) { notice = e.message ?: "Preview audio unavailable"; pause() }
                    } finally { audioClock.reset() }
                }
            } else null
            val waitingForAudio = audioJob != null
            var fallbackClock = clock
            var fallbackOrigin = initial
            var pending = waitingForAudio
            try {
                while (playing) {
                    val nowNs = SystemClock.elapsedRealtimeNanos()
                    if (pending && audioClock.settled) {
                        fallbackClock = nowNs
                        pending = false
                    }
                    val audioTime = audioClock.time()
                    if (audioTime != null) {
                        fallbackClock = nowNs
                        fallbackOrigin = audioTime
                    }
                    val now = audioTime ?: if (pending) initial else fallbackOrigin + (nowNs - fallbackClock) / 1000
                    if (now >= current.durationUs) {
                        playhead = current.rate.time(current.rate.frameCount(current.durationUs) - 1)
                        return@launch
                    }
                    playhead = current.rate.time(current.rate.frameAt(now))
                    delay(16)
                }
            } finally {
                audioJob?.cancel()
                if (generation == playbackGeneration) playing = false
            }
        }
    }

    fun pause() {
        playbackGeneration++
        playJob?.cancel()
        playing = false
    }

    fun newProject(value: Scene) {
        val validated = runCatching { value.validated() }.getOrElse { notice = it.message ?: "Invalid project settings"; return }
        save(validated)
        enter(validated)
    }
    fun open(id: String) = task {
        val loaded = CompletableDeferred<Scene>()
        check(mutations.trySend({
            runCatching { store.load(id) }.fold(loaded::complete, loaded::completeExceptionally)
        }).isSuccess)
        enter(loaded.await())
    }
    private fun enter(project: Scene) {
        finishLayerGesture()
        pause()
        history.clear()
        scene = project
        selection = emptySet()
        playhead = 0
        updateHistory()
    }
    fun closeEditor() {
        finishLayerGesture()
        pause()
        scene = null
        selection = emptySet()
    }
    fun rename(id: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        mutations.trySend({ store.save(store.load(id).copy(title = trimmed).validated()) })
    }
    fun duplicateProject(id: String) {
        mutations.trySend({ store.save(store.load(id).let { it.copy(id = newId(), title = (it.title + " copy").take(120)) }) })
    }
    fun trash(id: String) { mutations.trySend({ store.trash(id) }) }
    fun restore(id: String) { mutations.trySend({ store.restore(id) }) }

    fun change(edit: (Scene) -> Scene) {
        finishLayerGesture()
        val original = scene ?: return
        try {
            val next = edit(original).validated()
            if (next == original) return
            pause()
            history.record(original)
            commitScene(next)
        } catch (e: Exception) { notice = e.message ?: "Invalid edit" }
    }
    fun beginLayerGesture(id: String): Boolean {
        if (gesture?.layer == id) return true
        finishLayerGesture()
        val current = scene ?: return false
        if (current.layers.none { it.id == id && !it.locked }) return false
        pause()
        gesture = LayerGesture(current, id)
        return true
    }

    fun previewLayerGesture(edit: (Layer) -> Layer) {
        val active = gesture ?: return
        val current = scene ?: return
        try {
            scene = current.edit(active.layer, edit).validated()
        } catch (error: IllegalArgumentException) {
            notice = error.message ?: "Invalid layer value"
        }
    }

    fun finishLayerGesture(commit: Boolean = true) {
        val active = gesture ?: return
        gesture = null
        val current = scene ?: return
        if (!commit) scene = active.original
        else if (current != active.original) {
            history.record(active.original)
            commitScene(current)
        }
    }

    fun clearSelection() { selection = emptySet() }

    fun selectAllLayers() { selection = scene?.layers.orEmpty().map(Layer::id).toSet() }

    fun groupSelected() {
        val id = newId()
        change { it.group(selection, id) }
        if (scene?.layers?.any { it.id == id } == true) select(id)
    }

    fun addSceneLayers(source: Scene) {
        val existing = scene?.layers.orEmpty().map(Layer::id).toSet()
        change { it.insertElement(source, playhead) }
        scene?.layers?.lastOrNull { it.id !in existing }?.let { select(it.id) }
    }

    private fun commitScene(next: Scene) {
        scene = next
        playhead = playhead.coerceIn(0, next.durationUs - 1)
        selection = selection intersect next.layers.map(Layer::id).toSet()
        save(next)
        updateHistory()
    }
    private fun save(next: Scene) { mutations.trySend({ store.save(next) }) }
    private fun updateHistory() {
        canUndo = history.canUndo
        canRedo = history.canRedo
    }
    fun undo() { finishLayerGesture(); scene?.let { if (history.canUndo) { pause(); commitScene(history.undo(it)) } } }
    fun redo() { finishLayerGesture(); scene?.let { if (history.canRedo) { pause(); commitScene(history.redo(it)) } } }
    fun update(id: String, block: (Layer) -> Layer) = change { it.edit(id, block) }
    fun updateUnlocked(id: String, block: (Layer) -> Layer) = update(id) { if (it.locked) it else block(it) }
    fun add(layer: Layer) {
        change { it.copy(layers = it.layers + layer) }
        if (scene?.layers?.any { it.id == layer.id } == true) select(layer.id)
    }
    fun duplicateLayers() {
        val current = scene ?: return
        val copies = current.layers.filter { it.id in selection }.map { it.copy(id = newId(), name = (it.name + " copy").take(120)) }
        change { it.copy(layers = it.layers + copies) }
        selection = copies.map(Layer::id).toSet() intersect scene.orEmptyLayers()
    }
    fun deleteLayers() = change { s -> s.layers.filter { it.id in selection && !it.locked }.fold(s) { p, l -> p.remove(l.id) } }
    fun reorder(id: String, steps: Int) = change { s ->
        val index = s.layers.indexOfFirst { it.id == id }
        if (index < 0 || s.layers[index].locked) s else {
            val to = (index + steps).coerceIn(s.layers.indices)
            val moved = s.layers.toMutableList()
            moved.add(to, moved.removeAt(index))
            s.copy(layers = moved)
        }
    }
    fun copyProperties() { copied = selected; if (copied != null) notice = "Properties copied" }
    fun pasteProperties() {
        val source = copied ?: return
        change { s -> s.copy(layers = s.layers.map { target ->
            if (target.id !in selection || target.locked) target else target.copy(x = source.x, y = source.y,
                sx = source.sx, sy = source.sy, rotation = source.rotation, opacity = source.opacity,
                anchorX = source.anchorX, anchorY = source.anchorY, skew = source.skew,
                tracks = source.tracks, effects = source.effects.map { it.copy(id = newId()) })
        }) }
    }

    fun addSound(sound: SoundEffect) = task {
        val current = scene ?: return@task
        val start = playhead
        val digest = withContext(Dispatchers.IO) { synthesize(sound).inputStream().use(store::putAsset) }
        if (scene?.id == current.id) add(Layer(kind = Kind.AUDIO, name = sound.title, asset = digest, assetName = "${sound.id}.wav",
            inUs = start, outUs = minOf(current.durationUs, start + sound.milliseconds * 1000L)))
    }

    fun importMedia(uris: List<Uri>, replace: String? = null, font: Boolean = false, fill: Boolean = false) = task {
        val current = scene ?: return@task
        val start = playhead
        val imported = withContext(Dispatchers.IO) {
            uris.take(32).map { uri ->
                val name = name(uri)
                resolver.openInputStream(uri)?.use { stream ->
                    if (font) {
                        val asset = store.putAsset(stream)
                        val file = store.assetFile(asset)
                        require(file.length() <= 16 * 1024 * 1024 && file.inputStream().use { stream ->
                            val tag = ByteArray(4).also(java.io.DataInputStream(stream)::readFully)
                            tag.contentEquals(byteArrayOf(0, 1, 0, 0)) || tag.decodeToString() in setOf("OTTO", "true")
                        }) { "Expected a local TTF or OTF font (16 MiB maximum)" }
                        Typeface.createFromFile(file)
                        Layer(asset = asset, assetName = name)
                    } else importMedia(store, stream, name, current, start)
                } ?: error("Cannot read $name")
            }
        }
        if (scene?.id != current.id || imported.isEmpty()) return@task
        assetRevision++
        if (replace == null) {
            change { it.copy(layers = it.layers + imported) }
            imported.lastOrNull()?.let { select(it.id) }
        } else {
            val file = imported.first()
            updateUnlocked(replace) { layer -> replaceLayerAsset(layer, file, font, fill) }
        }
    }

    fun importFile(uri: Uri) = task {
        val name = withContext(Dispatchers.IO) { name(uri) }
        val current = scene
        val result = withContext(Dispatchers.IO) {
            resolver.openInputStream(uri)?.use { input ->
                val exchange = ProjectExchange(store)
                when (name.substringAfterLast('.').lowercase()) {
                    "svg" -> {
                        val target = current ?: Scene(title = name.substringBeforeLast('.').take(120))
                        val svg = SvgCodec.read(input, target)
                        PendingImport(target.copy(layers = target.layers + svg.layers), current?.id, svg.diagnostics)
                    }
                    "aevix", "zip" -> PendingImport(exchange.readPackage(input).copy(id = newId()))
                    "json" -> PendingImport(exchange.readJson(input).copy(id = newId()))
                    "xml" -> exchange.readXml(input).let { PendingImport(it.scene?.copy(id = newId()), messages = it.diagnostics,
                        counts = "${it.supported} supported · ${it.unsupported} unsupported") }
                    else -> error("Choose an Aevix package, JSON, XML or SVG file")
                }
            } ?: error("File is unavailable")
        }
        applyOrConfirm(result.copy(format = name.substringAfterLast('.').uppercase(), sourceName = name))
    }
    fun importXml(xml: String) = task {
        val report = withContext(Dispatchers.IO) { ProjectExchange(store).readXml(xml.byteInputStream()) }
        applyOrConfirm(PendingImport(report.scene?.copy(id = newId()), messages = report.diagnostics,
            counts = "${report.supported} supported · ${report.unsupported} unsupported", format = "XML"))
    }
    private fun applyOrConfirm(value: PendingImport) {
        pendingImport = value
    }
    fun acceptImport(value: PendingImport) {
        pendingImport = null
        val incoming = value.scene ?: return
        if (value.mergeInto == null) newProject(incoming)
        else if (scene?.id == value.mergeInto) change { current ->
            // Append only the imported layers. Preserve edits made while the picker was open.
            val currentIds = current.layers.map(Layer::id).toSet()
            current.copy(layers = current.layers + incoming.layers.filter { it.id !in currentIds })
        }
    }

    fun export(request: ExportRequest) {
        finishLayerGesture()
        val current = scene ?: return
        if (exportJob?.isActive == true) return
        pause()
        discardExport()
        progress = ExportProgress("Preparing", 0f)
        exportJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val scope = this
                    Exporter(store, File(getApplication<Application>().cacheDir, "exports")).run(current, request, { p ->
                        viewModelScope.launch { progress = p }
                    }, { scope.ensureActive() })
                }
                stagedExport = result.first to request.format
                if (result.second.isNotEmpty()) notice = result.second.joinToString("\n")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) { notice = "Export canceled"; throw e }
                notice = e.message ?: "Export failed"
            } finally { progress = null }
        }
    }
    fun cancelExport() { exportJob?.cancel() }
    fun saveExport(uri: Uri?) = task {
        val file = stagedExport?.first ?: return@task
        if (uri != null) withContext(Dispatchers.IO) {
            val output = resolver.openOutputStream(uri, "wt") ?: error("No write access to destination")
            output.use { to -> file.inputStream().use { it.copyTo(to) } }
        }
        if (uri != null) {
            notice = "Export saved"
            discardExport()
        }
    }
    fun discardExport() { stagedExport?.first?.delete(); stagedExport = null }

    private fun name(uri: Uri): String = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Local file"

    private fun task(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (e: Exception) {
            ensureActive()
            notice = e.message ?: "Operation failed"
        }
    }
}

data class PendingImport(val scene: Scene?, val mergeInto: String? = null, val messages: List<String> = emptyList(), val counts: String = "", val format: String? = null, val sourceName: String? = null)
private fun Scene?.orEmptyLayers() = this?.layers.orEmpty().map(Layer::id).toSet()

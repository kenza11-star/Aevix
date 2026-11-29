package com.aevix.editor

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext

private const val MAX_EFFECTS = 12
private const val MAX_EFFECT_KEYS = 1024

internal fun reorderedEffects(effects: List<Effect>, id: String, steps: Int): List<Effect> {
    val from = effects.indexOfFirst { it.id == id }
    if (from < 0) return effects
    val to = (from + steps).coerceIn(effects.indices)
    if (to == from) return effects
    return effects.toMutableList().apply { add(to, removeAt(from)) }
}

private fun EffectParam.limit(value: Float): Float {
    val clamped = value.takeIf(Float::isFinite)?.coerceIn(min, max) ?: default
    return if (type == EffectParameterType.INTEGER) round(clamped) else clamped
}

internal fun editEffectValue(effect: Effect, parameter: EffectParam, timeUs: Long, value: Float): Effect {
    val keys = effect.tracks[parameter.id].orEmpty()
    val limited = parameter.limit(value)
    if (keys.isEmpty()) return effect.copy(params = effect.params + (parameter.id to limited))
    val key = keys.firstOrNull { it.timeUs == timeUs }
    if (key == null && keys.size >= MAX_EFFECT_KEYS) return effect
    val next = keys.setKey(key?.copy(value = limited) ?: Key(timeUs, limited))
    return effect.copy(tracks = effect.tracks + (parameter.id to next))
}

private val effectClipboards = WeakHashMap<EditorSession, MutableState<Effect?>>()

@Composable
internal fun EffectStudio(scene: Scene, session: EditorSession, openBrowser: () -> Unit, modifier: Modifier = Modifier) {
    val layer = scene.layers.lastOrNull { it.id in session.selection }
    if (layer == null) {
        Text("Select a timeline layer.", modifier.padding(12.dp), color = Muted, fontSize = 13.sp)
        return
    }
    var chosen by rememberSaveable(layer.id) { mutableStateOf<String?>(null) }
    var clipboard by remember(session) { effectClipboards.getOrPut(session) { mutableStateOf(null) } }
    fun duplicate(source: Effect) {
        val copy = source.copy(id = newId())
        session.updateUnlocked(layer.id) { target ->
            if (target.effects.size < MAX_EFFECTS) target.copy(effects = target.effects + copy) else target
        }
        chosen = copy.id
    }
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
        item(key = "stack-controls") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(layer.name, Modifier.weight(1f), color = Muted, fontSize = 12.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Action("Paste", clipboard != null && !layer.locked && layer.effects.size < MAX_EFFECTS) {
                    clipboard?.let(::duplicate)
                }
                Action("+ Add effect", !layer.locked && layer.effects.size < MAX_EFFECTS, onClick = openBrowser)
            }
            if (layer.locked || layer.effects.size == MAX_EFFECTS) {
                Text(if (layer.locked) "Unlock the layer to edit its effects." else "This layer has all $MAX_EFFECTS effect slots filled.",
                    Modifier.padding(bottom = 6.dp), color = Muted, fontSize = 12.sp)
            }
        }
        if (layer.effects.isEmpty()) item(key = "empty") {
            Text("No effects on this layer", Modifier.padding(vertical = 18.dp), color = Muted, fontSize = 13.sp)
        }
        layer.effects.forEachIndexed { index, effect ->
            item(key = effect.id) {
                val spec = Effects.find(effect.type)
                val title = spec?.title ?: effect.type
                val isOpen = chosen == effect.id
                fun edit(transform: (Effect) -> Effect) = session.updateUnlocked(layer.id) { target ->
                    target.withEffectEdit(effect.id, transform)
                }
                Row(
                    Modifier.fillMaxWidth().background(if (isOpen) Raised else Panel).padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button) {
                            chosen = if (isOpen) null else effect.id
                        }.padding(end = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (isOpen) "⌄" else "›", color = Accent, fontSize = 16.sp)
                        Column {
                            Text(title, color = Ink, fontWeight = FontWeight.Medium, fontSize = 13.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            if (spec == null) Text("Unsupported effect", color = Muted, fontSize = 11.sp)
                        }
                    }
                    Switch(effect.enabled, { on -> edit { it.copy(enabled = on) } }, enabled = !layer.locked,
                        modifier = Modifier.semantics { contentDescription = "Enable $title" })
                    Box(Modifier.semantics { contentDescription = "Effect actions for $title" }) {
                        var menu by remember { mutableStateOf(false) }
                        Action("⋯") { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Move up") }, enabled = !layer.locked && index > 0, onClick = {
                                menu = false
                                session.updateUnlocked(layer.id) { it.copy(effects = reorderedEffects(it.effects, effect.id, -1)) }
                            })
                            DropdownMenuItem(text = { Text("Move down") }, enabled = !layer.locked && index < layer.effects.lastIndex, onClick = {
                                menu = false
                                session.updateUnlocked(layer.id) { it.copy(effects = reorderedEffects(it.effects, effect.id, 1)) }
                            })
                            DropdownMenuItem(text = { Text("Copy effect") }, onClick = {
                                menu = false
                                clipboard = effect
                                session.notice = "Effect copied"
                            })
                            DropdownMenuItem(text = { Text("Duplicate effect") }, enabled = !layer.locked && layer.effects.size < MAX_EFFECTS,
                                onClick = { menu = false; duplicate(effect) })
                            DropdownMenuItem(text = { Text("Reset parameters") }, enabled = !layer.locked && spec != null, onClick = {
                                menu = false
                                edit { it.copy(params = emptyMap(), tracks = emptyMap()) }
                            })
                            DropdownMenuItem(text = { Text("Remove effect") }, enabled = !layer.locked, onClick = {
                                menu = false
                                session.updateUnlocked(layer.id) { it.copy(effects = it.effects.filterNot { fx -> fx.id == effect.id }) }
                            })
                        }
                    }
                }
                if (isOpen && spec != null) {
                    Column(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 8.dp)) {
                        for (parameter in spec.params) key(parameter.id) {
                                EffectParameterEditor(layer, effect, parameter, scene.rate, session, ::edit)
                            Rule()
                        }
                    }
                }
                Rule()
            }
        }
    }
}

private fun Layer.withEffectEdit(id: String, edit: (Effect) -> Effect): Layer =
    copy(effects = effects.map { if (it.id == id) edit(it) else it })

@Composable
private fun EffectParameterEditor(
    layer: Layer, effect: Effect, parameter: EffectParam, rate: Rate, session: EditorSession,
    edit: ((Effect) -> Effect) -> Unit,
) {
    val time = session.playhead
    val frame = rate.frameAt(time)
    val keys = effect.tracks[parameter.id].orEmpty()
    val present = keys.firstOrNull { it.timeUs == time } ?: keys.lastOrNull { rate.frameAt(it.timeUs) == frame }
    val editTime = present?.timeUs ?: time
    val value = parameter.limit(present?.value ?: evaluate(keys, time, effect.params[parameter.id] ?: parameter.default))
    val previous = keys.lastOrNull { rate.frameAt(it.timeUs) < frame }
    val next = keys.firstOrNull { rate.frameAt(it.timeUs) > frame }
    val hasSegment = present != null && keys.any { it.timeUs > present.timeUs }
    val withinLayer = time in layer.inUs..<layer.outUs
    val canKey = !layer.locked && (present != null || withinLayer && keys.size < MAX_EFFECT_KEYS)
    val canEdit = !layer.locked && (keys.isEmpty() || canKey)
    var dragging by remember { mutableStateOf(false) }
    var editingCurve by rememberSaveable(effect.id, parameter.id) { mutableStateOf(false) }
    val label = (parameter.title + " " + parameter.unit).trim()
    DisposableEffect(layer.id) {
        onDispose { if (dragging) session.finishLayerGesture(commit = false) }
    }
    CompactValue(
        label, value, parameter.min..parameter.max, canEdit,
        onCommit = { input -> edit { editEffectValue(it, parameter, editTime, input) } },
        live = { input ->
            if (!dragging) dragging = session.beginLayerGesture(layer.id)
            if (dragging) session.previewLayerGesture { target ->
                target.withEffectEdit(effect.id) { editEffectValue(it, parameter, editTime, input) }
            }
        },
        end = {
            if (dragging) session.finishLayerGesture()
            dragging = false
        },
    )
    Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        Action("‹ Key", previous != null) { previous?.let { session.seek(it.timeUs) } }
        Action(if (present == null) "◇ Add key" else "◆ Remove key", canKey, present != null) {
            edit { current ->
                val track = current.tracks[parameter.id].orEmpty()
                val changed = if (present == null) track.setKey(Key(time, value)) else track.filterNot { it.timeUs == editTime }
                current.copy(tracks = if (changed.isEmpty()) current.tracks - parameter.id else current.tracks + (parameter.id to changed))
            }
        }
        Action("Key ›", next != null) { next?.let { session.seek(it.timeUs) } }
        Action("Easing", !layer.locked && hasSegment) { editingCurve = true }
    }
    if (!withinLayer && present == null && !layer.locked) Text("Move the playhead inside this layer to add keys.",
        Modifier.padding(bottom = 6.dp), color = Muted, fontSize = 11.sp)
    if (editingCurve && present != null && hasSegment) {
        EffectEasing(present, keys, time, { editingCurve = false }) { curve ->
            edit { current ->
                val track = current.tracks[parameter.id].orEmpty()
                current.copy(tracks = current.tracks + (parameter.id to track.setKey(present.copy(curve = curve))))
            }
            editingCurve = false
        }
    }
}

@Composable
private fun EffectEasing(initial: Key, keys: List<Key>, time: Long, dismiss: () -> Unit, apply: (Curve) -> Unit) {
    var curve by remember(initial) { mutableStateOf(initial.curve) }
    AlertDialog(
        onDismissRequest = dismiss, title = { Text("Effect easing") },
        text = { InlineGraph(initial.copy(curve = curve), keys, time, Modifier.fillMaxWidth().height(220.dp), dismiss) { curve = it } },
        confirmButton = { TextButton({ apply(curve) }) { Text("Apply") } },
        dismissButton = { TextButton(dismiss) { Text("Cancel") } },
    )
}

private val featuredIds = listOf("chroma_key", "directional_blur", "duotone", "swirl", "wipe", "glow")
private val featuredEffects = featuredIds.mapNotNull(Effects::find)
private val effectCategories = Effects.all.groupBy(EffectSpec::category).toSortedMap()
private val categorySamples = mapOf(
    "Blur" to "directional_blur", "Color" to "duotone", "Distortion" to "swirl",
    "Drawing" to "outline", "Geometry" to "sphere_projection", "Light" to "glow",
    "Matte" to "chroma_key", "Motion" to "shake", "Procedural" to "halftone",
    "Repeat" to "kaleidoscope", "Transition" to "radial_wipe",
)
// Only IDs from the registry enter this cache. At 112 pixels per side it uses about 2.7 MiB.
private val previewCache = ConcurrentHashMap<String, ImageBitmap>()
private const val PREVIEW_SIZE = 112

// The same renderer and parameter defaults used by preview and export produce these samples.
private fun effectPreviews(store: ProjectStore) = channelFlow {
    withContext(Dispatchers.Default) {
        val order = (featuredEffects + categorySamples.values.mapNotNull(Effects::find) + Effects.all).distinctBy(EffectSpec::id)
        val missing = order.filter { spec ->
            val cached = previewCache[spec.id]
            if (cached != null) trySend(spec.id to cached)
            cached == null
        }
        if (missing.isEmpty()) return@withContext
        val warm = listOf(Stop(0f, 0xFF707AFF.toInt()), Stop(.48f, 0xFF5DEDD1.toInt()), Stop(1f, 0xFFFF947D.toInt()))
        val star = Layer(width = 80f, height = 80f, shape = "star-7", name = "Effect preview", x = -3f, y = 2f,
            vector = VectorArt(stops = warm, strokeWidth = 2f, strokeColor = 0xFFECF7FF.toInt()))
        val colorSample = Layer(width = 84f, height = 68f, shape = "rounded", name = "Color preview", rotation = -16f,
            vector = VectorArt(stops = warm, strokeWidth = 2f, strokeColor = 0xFFECF7FF.toInt()))
        val backdrop = Layer(kind = Kind.SOLID, color = 0xFF253557.toInt(), width = 94f, height = 24f, x = -3f, y = 21f, rotation = -25f)
        val scene = Scene(width = PREVIEW_SIZE, height = PREVIEW_SIZE, background = 0xFF141D32.toInt())
        SceneRenderer(store, NativeGpu(PREVIEW_SIZE, PREVIEW_SIZE, null), PREVIEW_SIZE, PREVIEW_SIZE, true).use { renderer ->
            for (effect in missing) {
                ensureActive()
                val source = if (effect.category == "Color" || effect.category == "Procedural") colorSample else star
                val sample = Bitmap.createBitmap(PREVIEW_SIZE, PREVIEW_SIZE, Bitmap.Config.ARGB_8888)
                try {
                    val previewScene = scene.copy(layers = listOf(backdrop, source.copy(effects = listOf(Effect(effect.id)))))
                    renderer.draw(previewScene, if (effect.id == "blink") 90_000 else 430_000, readback = sample)
                    val image = sample.asImageBitmap()
                    previewCache[effect.id] = image
                    trySend(effect.id to image)
                } catch (error: Exception) {
                    sample.recycle()
                    throw error
                }
            }
        }
    }
}.buffer(Effects.all.size)

@Composable
internal fun EffectBrowser(session: EditorSession, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("effect_browser", Context.MODE_PRIVATE) }
    var favorites by remember { mutableStateOf(preferences.getStringSet("favorites", emptySet()).orEmpty().toSet()) }
    var recent by remember {
        mutableStateOf(preferences.getString("recent", "").orEmpty().split(',').filter { Effects.find(it) != null })
    }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    var chosenId by rememberSaveable { mutableStateOf<String?>(null) }
    val chosen = chosenId?.let(Effects::find)
    val layer = session.selected
    val canAdd = layer != null && !layer.locked && layer.effects.size < MAX_EFFECTS
    val previews = remember {
        mutableStateMapOf<String, ImageBitmap>().apply {
            putAll(previewCache)
        }
    }
    var previewFailure by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    LaunchedEffect(session.store) {
        try {
            effectPreviews(session.store).collect { (id, image) -> previews[id] = image }
        } catch (error: Exception) {
            ensureActive()
            previewFailure = true
        }
    }
    LaunchedEffect(query, filter) { gridState.scrollToItem(0) }
    val candidates = when (filter) {
        "All" -> Effects.all
        "Favorites" -> Effects.all.filter { it.id in favorites }
        "Recent" -> recent.mapNotNull(Effects::find)
        else -> effectCategories[filter].orEmpty()
    }
    val terms = query.trim().split(' ').filter(String::isNotEmpty)
    val matches = candidates.filter { spec ->
        terms.all { term -> spec.title.contains(term, true) || spec.id.contains(term, true) || spec.category.contains(term, true) }
    }
    fun favorite(id: String) {
        favorites = if (id in favorites) favorites - id else favorites + id
        preferences.edit().putStringSet("favorites", favorites.toSet()).apply()
    }
    Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Base, contentColor = Ink) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).background(Panel).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Effect library", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Action("Close", onClick = onDismiss)
                }
                Rule()
                OutlinedTextField(
                    value = query, onValueChange = { query = it.take(96) },
                    label = { Text("Search effects") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp),
                    trailingIcon = { if (query.isNotEmpty()) Action("Clear") { query = "" } },
                )
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    for (tab in listOf("All", "Favorites", "Recent")) Action(tab, selected = filter == tab) { filter = tab }
                    if (filter in effectCategories) Action(filter, selected = true) { filter = "All" }
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(96.dp), modifier = Modifier.weight(1f), state = gridState,
                    contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (filter == "All" && terms.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column {
                                Text("Explore effects", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (spec in featuredEffects) {
                                        EffectTile(spec, previews[spec.id], chosenId == spec.id, Modifier.width(90.dp)) { chosenId = spec.id }
                                    }
                                }
                                Text("Categories", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
                                effectCategories.keys.chunked(2).forEach { group ->
                                    Row(Modifier.fillMaxWidth().padding(bottom = 5.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        group.forEach { name ->
                                            EffectCategoryTile(name, categorySamples[name]?.let { previews[it] }, Modifier.weight(1f)) { filter = name }
                                        }
                                        if (group.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                                Text("All effects", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                    if (previewFailure) item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("Some previews could not be rendered.", color = Muted, fontSize = 12.sp)
                    }
                    if (matches.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        val message = when {
                            terms.isNotEmpty() -> "No effects match your search."
                            filter == "Favorites" -> "Select an effect and save it as a favorite."
                            else -> "Added effects will appear here."
                        }
                        Text(message, Modifier.padding(vertical = 18.dp), color = Muted, fontSize = 13.sp)
                    }
                    items(matches, key = EffectSpec::id) { spec ->
                        EffectTile(spec, previews[spec.id], chosenId == spec.id) { chosenId = spec.id }
                    }
                }
                Rule()
                if (chosen != null) {
                    Row(
                        Modifier.fillMaxWidth().background(Panel).padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 6.dp)) {
                            Text(chosen.title, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(chosen.category, color = Muted, fontSize = 11.sp)
                        }
                        val isFavorite = chosen.id in favorites
                        Box(Modifier.semantics {
                            contentDescription = if (isFavorite) "Remove from favorites" else "Save as favorite"
                        }) {
                            Action(if (isFavorite) "★" else "☆", selected = isFavorite) { favorite(chosen.id) }
                        }
                        Action("Add effect", canAdd, selected = true) {
                            val target = session.selected ?: return@Action
                            if (target.locked || target.effects.size >= MAX_EFFECTS) return@Action
                            val newEffect = Effect(chosen.id)
                            session.updateUnlocked(target.id) { it.copy(effects = it.effects + newEffect) }
                            if (session.selected?.effects?.any { it.id == newEffect.id } != true) return@Action
                            recent = (listOf(chosen.id) + recent.filterNot { it == chosen.id }).take(16)
                            preferences.edit().putString("recent", recent.joinToString(",")).apply()
                            onDismiss()
                        }
                    }
                }
                if (!canAdd) Text(
                    when {
                        layer == null -> "Select a layer to add an effect."
                        layer.locked -> "Unlock the selected layer to add effects."
                        else -> "This layer has all $MAX_EFFECTS effect slots filled."
                    },
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = Muted, fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun EffectTile(spec: EffectSpec, preview: ImageBitmap?, selected: Boolean, modifier: Modifier = Modifier, select: () -> Unit) {
    Surface(
        onClick = select, modifier = modifier, color = if (selected) Raised else Panel, shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, if (selected) Accent else Line),
    ) {
        Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(1.38f).background(Base)) {
                if (preview != null) Image(preview, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            }
            Text(spec.title, Modifier.heightIn(min = 29.dp).padding(horizontal = 1.dp),
                color = if (selected) Accent else Ink, fontSize = 11.sp, lineHeight = 13.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun EffectCategoryTile(category: String, preview: ImageBitmap?, modifier: Modifier, select: () -> Unit) {
    Surface(onClick = select, modifier = modifier.height(48.dp), color = Raised, shape = RoundedCornerShape(4.dp)) {
        Box {
            if (preview != null) Image(preview, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, alpha = .46f)
            Text(category, Modifier.align(Alignment.CenterStart).background(Base.copy(alpha = .85f)).padding(horizontal = 9.dp, vertical = 4.dp),
                color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

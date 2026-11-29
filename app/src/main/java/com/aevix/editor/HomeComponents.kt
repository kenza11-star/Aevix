package com.aevix.editor

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal val HomeColorScheme = lightColorScheme(
    primary = Color(0xFF00685B), onPrimary = Color.White,
    primaryContainer = Color(0xFFD7EFEA), onPrimaryContainer = Color(0xFF004C42),
    background = Color(0xFFF3F6FA), onBackground = Color(0xFF191F2E),
    surface = Color(0xFFF8FAFD), onSurface = Color(0xFF191F2E),
    surfaceVariant = Color(0xFFE6EDF4), onSurfaceVariant = Color(0xFF4B5A6B),
    surfaceContainer = Color(0xFFEDF3F7), surfaceContainerHigh = Color(0xFFE7EEF5),
    outline = Color(0xFFA3B0BE), outlineVariant = Color(0xFFD7E1E9),
)

internal enum class HomeGlyph { STUDIO, LEARN, ADD, PROJECTS, TEMPLATES, SETTINGS, SORT, MORE, IMPORT, TRASH, SEARCH, BACK, CLOSE, PLAY, PAUSE, IMAGE, TEXT }

@Composable
internal fun HomeIcon(
    glyph: HomeGlyph,
    description: String?,
    modifier: Modifier = Modifier.size(21.dp),
    tint: Color = LocalContentColor.current,
) {
    Canvas(modifier.then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })) {
        scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
            val stroke = Stroke(width = 1.65f, cap = StrokeCap.Round)
            fun line(x: Float, y: Float, toX: Float, toY: Float) = drawLine(tint, Offset(x, y), Offset(toX, toY), stroke.width, StrokeCap.Round)
            fun box(x: Float, y: Float, width: Float, height: Float, radius: Float = 2f) =
                drawRoundRect(tint, Offset(x, y), Size(width, height), CornerRadius(radius), style = stroke)
            fun path(vararg points: Pair<Float, Float>, close: Boolean = false, solid: Boolean = false) {
                val p = Path().apply {
                    moveTo(points.first().first, points.first().second)
                    points.drop(1).forEach { (x, y) -> lineTo(x, y) }
                    if (close) this.close()
                }
                if (solid) drawPath(p, tint) else drawPath(p, tint, style = stroke)
            }
            when (glyph) {
                HomeGlyph.STUDIO -> {
                    path(3f to 10f, 12f to 3.5f, 21f to 10f, 19f to 10f, 19f to 20f, 5f to 20f, 5f to 10f, close = true)
                    path(10f to 20f, 10f to 14f, 14f to 14f, 14f to 20f)
                }
                HomeGlyph.LEARN -> {
                    path(3f to 9f, 12f to 4f, 21f to 9f, 12f to 14f, close = true)
                    path(6f to 11f, 6f to 16f, 12f to 19f, 18f to 16f, 18f to 11f)
                }
                HomeGlyph.ADD -> { line(5f, 12f, 19f, 12f); line(12f, 5f, 12f, 19f) }
                HomeGlyph.PROJECTS -> {
                    path(3f to 7f, 3f to 5f, 9f to 5f, 11f to 7f, 21f to 7f, 21f to 19f, 3f to 19f, close = true)
                    line(3.5f, 10f, 20.5f, 10f)
                }
                HomeGlyph.TEMPLATES -> {
                    box(3.5f, 4f, 17f, 16f)
                    line(4f, 9f, 20f, 9f)
                    line(11f, 9f, 11f, 19.5f)
                }
                HomeGlyph.SETTINGS -> {
                    listOf(6f, 12f, 18f).zip(listOf(8f, 16f, 8f)).forEach { (y, x) ->
                        line(4f, y, x - 2f, y)
                        line(x + 2f, y, 20f, y)
                        drawCircle(tint, 2f, Offset(x, y), style = stroke)
                    }
                }
                HomeGlyph.SORT -> {
                    line(5f, 6f, 18f, 6f)
                    line(5f, 12f, 15f, 12f)
                    line(5f, 18f, 11f, 18f)
                }
                HomeGlyph.MORE -> listOf(5.5f, 12f, 18.5f).forEach { drawCircle(tint, 1.55f, Offset(it, 12f)) }
                HomeGlyph.IMPORT -> {
                    path(6f to 12f, 6f to 4f, 15f to 4f, 19f to 8f, 19f to 20f, 6f to 20f, 6f to 16f)
                    path(15f to 4f, 15f to 8f, 19f to 8f)
                    line(2f, 14f, 13f, 14f)
                    path(10f to 11f, 13f to 14f, 10f to 17f)
                }
                HomeGlyph.TRASH -> {
                    line(4f, 6f, 20f, 6f)
                    path(6f to 6f, 7f to 20f, 17f to 20f, 18f to 6f)
                    path(9f to 6f, 9f to 3.5f, 15f to 3.5f, 15f to 6f)
                    line(10f, 10f, 10f, 16f)
                    line(14f, 10f, 14f, 16f)
                }
                HomeGlyph.SEARCH -> { drawCircle(tint, 5.5f, Offset(10.5f, 10.5f), style = stroke); line(15f, 15f, 20f, 20f) }
                HomeGlyph.BACK -> { path(11f to 5f, 4f to 12f, 11f to 19f); line(4f, 12f, 20f, 12f) }
                HomeGlyph.CLOSE -> { line(6f, 6f, 18f, 18f); line(6f, 18f, 18f, 6f) }
                HomeGlyph.PLAY -> path(8f to 4f, 20f to 12f, 8f to 20f, close = true, solid = true)
                HomeGlyph.PAUSE -> { line(9f, 5f, 9f, 19f); line(15f, 5f, 15f, 19f) }
                HomeGlyph.IMAGE -> {
                    box(3f, 4f, 18f, 16f)
                    drawCircle(tint, 1.6f, Offset(8f, 8.5f))
                    path(4f to 17f, 9f to 13f, 12f to 15f, 16f to 10f, 20f to 15f)
                }
                HomeGlyph.TEXT -> { line(5f, 5f, 19f, 5f); line(12f, 5f, 12f, 19f); line(9f, 19f, 15f, 19f) }
            }
        }
    }
}

@Composable
internal fun HomeMenu(description: String, icon: HomeGlyph, options: List<String>, selected: Int = -1, pick: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { HomeIcon(icon, description) }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = { Text(option, color = if (index == selected) MaterialTheme.colorScheme.primary else LocalContentColor.current) },
                    onClick = { expanded = false; pick(index) },
                )
            }
        }
    }
}

@Composable
internal fun HomeSection(title: String, action: String, onAction: () -> Unit) = HomeSection(title) {
    TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 4.dp)) { Text(action, fontSize = 12.sp) }
}

@Composable
internal fun HomeSection(title: String, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 39.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.Bold)
        trailing()
    }
}

@Composable
internal fun HomeMeta(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, modifier, fontSize = 11.sp, lineHeight = 15.sp, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun HomeOutlinedAction(
    title: String, subtitle: String, icon: HomeGlyph, modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {}, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = HomeShape, color = colors.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(HomeShape).clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(34.dp).clip(HomeShape).background(colors.primaryContainer), contentAlignment = Alignment.Center) {
                    HomeIcon(icon, null, tint = colors.onPrimaryContainer)
                }
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    HomeMeta(subtitle)
                }
            }
            trailing()
        }
    }
}

@Composable
internal fun HomeFilter(label: String, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, modifier = Modifier.semantics { selected = active }, shape = HomeShape,
        color = if (active) colors.primaryContainer else colors.surface,
        contentColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (active) colors.primaryContainer else colors.outlineVariant),
    ) {
        Text(label, Modifier.padding(horizontal = 12.dp, vertical = 9.dp), fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun HomeSearch(hint: String, query: String, setQuery: (String) -> Unit) {
    OutlinedTextField(
        value = query, onValueChange = { setQuery(it.take(120)) }, modifier = Modifier.fillMaxWidth(), singleLine = true,
        shape = HomeShape, textStyle = MaterialTheme.typography.bodyMedium,
        label = { Text(hint, fontSize = 12.sp) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        leadingIcon = { HomeIcon(HomeGlyph.SEARCH, null, Modifier.size(18.dp)) },
        trailingIcon = if (query.isBlank()) null else {{
            IconButton(onClick = { setQuery("") }) { HomeIcon(HomeGlyph.CLOSE, tr("Clear search", "Kosongkan pencarian")) }
        }},
    )
}

@Composable
internal fun HomeEmpty(title: String, detail: String, icon: HomeGlyph) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(43.dp).background(colors.surfaceVariant, HomeShape), contentAlignment = Alignment.Center) {
            HomeIcon(icon, null, tint = colors.onSurfaceVariant)
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(detail, fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant)
        }
    }
}

internal data class HomeCoverFrame(val bitmap: Bitmap?, val background: Color, val width: Int, val height: Int, val rate: Rate, val durationUs: Long)
private data class CoverKey(val store: ProjectStore, val id: String, val revision: Long)
private val homeCovers = object : LruCache<CoverKey, HomeCoverFrame>(4 * 1024 * 1024) {
    override fun sizeOf(key: CoverKey, value: HomeCoverFrame): Int = value.bitmap?.allocationByteCount ?: 256
}
@OptIn(ExperimentalCoroutinesApi::class)
private val homeRenderDispatcher = Dispatchers.IO.limitedParallelism(1)

@Composable
internal fun projectCover(row: ProjectSummary, store: ProjectStore, deleted: Boolean): State<HomeCoverFrame?> =
    produceState<HomeCoverFrame?>(null, row, store, deleted) {
        value = null
        if (row.unreadable) return@produceState
        val key = CoverKey(store, row.id, row.modifiedAt)
        value = withContext(homeRenderDispatcher) {
            homeCovers.get(key) ?: if (deleted) null else runCatching {
                renderHomeCover(store.load(row.id), store)
            }.getOrNull()?.also { homeCovers.put(key, it) }
        }
    }

@Composable
internal fun TemplateCover(scene: Scene, session: EditorSession, modifier: Modifier = Modifier, rounded: Boolean = true) {
    val cover by produceState<HomeCoverFrame?>(null, scene, session.store) {
        value = withContext(homeRenderDispatcher) {
            val key = CoverKey(session.store, scene.id, 0L)
            homeCovers.get(key) ?: renderHomeCover(scene, session.store, scene.durationUs / 2).also { homeCovers.put(key, it) }
        }
    }
    HomeCover(cover?.bitmap, cover?.background ?: Color(scene.background), modifier, rounded)
}

private fun renderHomeCover(scene: Scene, store: ProjectStore, time: Long = 0): HomeCoverFrame {
    val scale = 224f / maxOf(scene.width, scene.height)
    val width = (scene.width * scale).roundToInt().coerceAtLeast(1)
    val height = (scene.height * scale).roundToInt().coerceAtLeast(1)
    val bitmap = runCatching {
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            SceneRenderer(store, NativeGpu(width, height, null), width, height, false).use { renderer ->
                renderer.draw(scene, time, readback = result)
            }
            result
        } catch (error: Exception) {
            result.recycle()
            throw error
        }
    }.getOrNull()
    return HomeCoverFrame(bitmap, Color(scene.background), scene.width, scene.height, scene.rate, scene.durationUs)
}

@Composable
internal fun HomeCover(bitmap: Bitmap?, background: Color, modifier: Modifier, rounded: Boolean = true) {
    val backing = if (background.alpha < .5f) Color(0xFFDEF0ED) else background
    val image = remember(bitmap) { bitmap?.asImageBitmap() }
    Box(modifier.then(if (rounded) Modifier.clip(HomeShape) else Modifier).background(backing), contentAlignment = Alignment.Center) {
        if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else HomeIcon(HomeGlyph.IMAGE, null, Modifier.size(18.dp), if (backing.red + backing.green + backing.blue >= 1.65f) Color.DarkGray else Color.White)
    }
}

internal fun homeDuration(durationUs: Long): String {
    val seconds = durationUs / 1_000_000
    val remainder = (seconds % 60).toString().padStart(2, '0')
    return "${seconds / 60}:$remainder"
}

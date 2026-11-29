package com.aevix.editor

import android.graphics.Typeface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private const val MaxTextLength = 4096
private const val FontSizeProperty = "fontSize"
private data class TypefaceChoice(val id: String, val name: String)
private data class FontPreview(val family: FontFamily?, val loading: Boolean = false)

private val systemFonts = listOf(
    TypefaceChoice("sans-serif", "Sans"), TypefaceChoice("serif", "Serif"),
    TypefaceChoice("monospace", "Mono"), TypefaceChoice("sans-serif-condensed", "Condensed"),
    TypefaceChoice("sans-serif-light", "Sans Light"), TypefaceChoice("sans-serif-medium", "Sans Medium"),
    TypefaceChoice("sans-serif-black", "Sans Black"), TypefaceChoice("sans-serif-thin", "Sans Thin"),
    TypefaceChoice("sans-serif-smallcaps", "Small Caps"), TypefaceChoice("serif-monospace", "Serif Mono"),
    TypefaceChoice("cursive", "Script"), TypefaceChoice("casual", "Casual"),
)

internal fun textLayerWithSize(layer: Layer, timeUs: Long, size: Float): Layer {
    val existing = layer.tracks[FontSizeProperty].orEmpty()
    if (existing.isEmpty()) return layer.copy(fontSize = size)
    val oldKey = existing.firstOrNull { it.timeUs == timeUs }
    val key = oldKey?.copy(value = size) ?: Key(timeUs, size)
    return layer.copy(tracks = layer.tracks + (FontSizeProperty to existing.setKey(key)))
}

@Composable
internal fun TextStudio(session: EditorSession, layer: Layer, onFontImport: (String) -> Unit, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var textGesture by remember(session, layer.id) { mutableStateOf(false) }
    var sizeGesture by remember(session, layer.id) { mutableStateOf(false) }
    var library by rememberSaveable(layer.id) { mutableStateOf(false) }
    var style by rememberSaveable(layer.id) { mutableStateOf(false) }
    val importedLabel = tr("Imported font", "Font impor")
    val localFonts = session.scene?.layers.orEmpty().asSequence().filter { it.kind == Kind.TEXT && isDigest(it.font) }
        .distinctBy(Layer::font).mapIndexed { index, item ->
            val title = item.name.takeIf(String::isNotBlank) ?: (index + 1).toString()
            TypefaceChoice(item.font, "$importedLabel · $title")
        }.toList()
    val fontChoice = (systemFonts + localFonts).firstOrNull { it.id == layer.font }
        ?: TypefaceChoice(layer.font, layer.font)
    val choices = (systemFonts + localFonts + fontChoice).distinctBy(TypefaceChoice::id)
    val sample = layer.text.trim().lineSequence().firstOrNull()?.take(28).orEmpty().ifBlank { "Aa Bb Cc" }
    val font = previewFont(session.store, fontChoice.id, session.assetRevision)
    val missingFont = isDigest(layer.font) && !font.loading && font.family == null
    val sizeLimits = propertyLimits.getValue(FontSizeProperty)
    val size = layer.sample(FontSizeProperty, session.playhead).coerceIn(sizeLimits)
    val textLabel = tr("Text content", "Isi teks")
    val sizeLabel = tr("Text size", "Ukuran teks")

    fun finishText() {
        if (textGesture) {
            textGesture = false
            session.finishLayerGesture()
        }
    }
    fun finishSize() {
        if (sizeGesture) {
            sizeGesture = false
            session.finishLayerGesture()
        }
    }
    fun chooseFont(font: TypefaceChoice) {
        finishText()
        finishSize()
        session.updateUnlocked(layer.id) { it.copy(font = font.id) }
    }
    fun releaseFocus() {
        focus.clearFocus()
        finishText()
        finishSize()
    }

    DisposableEffect(session, layer.id) {
        onDispose {
            finishText()
            finishSize()
        }
    }
    LaunchedEffect(imeVisible) {
        if (!imeVisible) finishText()
    }

    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(fontChoice.name, Modifier.weight(1f), color = Ink, fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Action(tr("Fonts", "Font")) { releaseFocus(); library = true }
            Action(tr("Style", "Gaya")) { releaseFocus(); style = true }
        }
        OutlinedTextField(layer.text, { value ->
            if (!sizeGesture && session.beginLayerGesture(layer.id)) {
                textGesture = true
                val truncated = value.take(MaxTextLength)
                val text = if (value.length > MaxTextLength && truncated.lastOrNull()?.isHighSurrogate() == true) {
                    truncated.dropLast(1)
                } else truncated
                session.previewLayerGesture { it.copy(text = text) }
            }
        }, Modifier.fillMaxWidth().onFocusChanged { if (!it.hasFocus) finishText() }
            .semantics { contentDescription = textLabel }, enabled = !layer.locked,
            placeholder = { Text(tr("Enter text", "Masukkan teks")) }, minLines = 1, maxLines = 3,
            textStyle = LocalTextStyle.current.copy(fontSize = 14.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { releaseFocus() }))
        if (missingFont) {
            Text(tr("Missing font. Import a local file or choose a substitute.",
                "Font hilang. Impor file lokal atau pilih pengganti."), color = ErrorInk, fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Meta(tr("Size", "Ukuran"), Modifier.width(40.dp))
            Slider(value = size, onValueChange = { next ->
                if (!sizeGesture) {
                    focus.clearFocus()
                    finishText()
                }
                sizeGesture = session.beginLayerGesture(layer.id)
                if (sizeGesture) {
                    val frame = session.playhead
                    session.previewLayerGesture { textLayerWithSize(it, frame, next.roundToInt().toFloat()) }
                }
            }, modifier = Modifier.weight(1f).padding(horizontal = 5.dp).semantics { contentDescription = sizeLabel },
                enabled = !layer.locked, valueRange = sizeLimits, onValueChangeFinished = ::finishSize)
            Meta("${size.roundToInt()} px", Modifier.width(55.dp).padding(start = 4.dp), color = Accent)
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
            items((listOf(fontChoice) + choices).distinctBy(TypefaceChoice::id).take(6), key = TypefaceChoice::id) { choice ->
                FontCard(session, choice, sample, choice.id == layer.font, !layer.locked, Modifier.width(108.dp)) {
                    releaseFocus(); chooseFont(choice)
                }
            }
        }
    }

    if (library) FontLibraryDialog(session, choices, fontChoice, sample, !layer.locked, { library = false }, {
        library = false
        onFontImport(layer.id)
    }) { choice ->
        chooseFont(choice)
        library = false
    }
    if (style) TextStyleDialog(session, layer, size) { style = false }
}

@Composable
private fun previewFont(store: ProjectStore, id: String, revision: Int): FontPreview {
    if (!isDigest(id)) return remember(id) { FontPreview(FontFamily(Typeface.create(id, Typeface.NORMAL))) }
    return key(store, id, revision) {
        produceState(FontPreview(null, loading = true)) {
            value = withContext(Dispatchers.IO) {
                FontPreview(runCatching { FontFamily(Typeface.createFromFile(store.assetFile(id))) }.getOrNull())
            }
        }.value
    }
}

@Composable
private fun FontCard(session: EditorSession, choice: TypefaceChoice, sample: String, selected: Boolean,
                     enabled: Boolean, modifier: Modifier = Modifier, select: () -> Unit) {
    val font = previewFont(session.store, choice.id, session.assetRevision)
    val canSelect = enabled && font.family != null
    Column(modifier.background(if (selected) Accent.copy(alpha = .12f) else Raised, CompactShape)
        .border(1.dp, if (selected) Accent else Line, CompactShape)
        .clickable(enabled = canSelect, onClickLabel = tr("Choose font", "Pilih font"), onClick = select)
        .heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 5.dp), verticalArrangement = Arrangement.Center) {
        Text(sample, color = Ink, fontFamily = font.family, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Meta(if (font.family == null && !font.loading) tr("Missing font", "Font hilang") else choice.name,
            color = if (selected) Accent else Muted)
    }
}

@Composable
private fun FontLibraryDialog(session: EditorSession, fonts: List<TypefaceChoice>, current: TypefaceChoice, sample: String,
                              enabled: Boolean, dismiss: () -> Unit, import: () -> Unit, select: (TypefaceChoice) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val results = remember(fonts, query) {
        val term = query.trim()
        fonts.filter { it.name.contains(term, ignoreCase = true) || it.id.contains(term, ignoreCase = true) }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr("Font library", "Pustaka font")) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LabelField(tr("Search fonts", "Cari font"), query, Modifier.fillMaxWidth()) { query = it }
            if (results.isEmpty()) Text(tr("No fonts found", "Font tidak ditemukan"), color = Muted, fontSize = 13.sp)
            LazyColumn(Modifier.heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(results, key = TypefaceChoice::id) { choice ->
                    FontCard(session, choice, sample, choice.id == current.id, enabled, Modifier.fillMaxWidth()) { select(choice) }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = import, enabled = enabled) { Text(tr("Import font", "Impor font")) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(tr("Close", "Tutup")) } })
}

@Composable
private fun TextStyleDialog(session: EditorSession, layer: Layer, currentSize: Float, dismiss: () -> Unit) {
    val enabled = !layer.locked
    val colorText = remember(layer.color) { String.format(Locale.ROOT, "%08X", layer.color) }
    var colorInput by rememberSaveable(layer.id) { mutableStateOf(colorText) }
    val hex = colorInput.removePrefix("#")
    val color = hex.takeIf { (it.length == 6 || it.length == 8) && it.all { digit -> digit.digitToIntOrNull(16) != null } }
        ?.toLongOrNull(16)?.let { if (hex.length == 6) (it or 0xFF000000).toInt() else it.toInt() }
    fun update(edit: (Layer) -> Layer) = session.updateUnlocked(layer.id, edit)
    AlertDialog(onDismissRequest = dismiss, title = { Text(tr("Text style", "Gaya teks")) }, text = {
        Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Choice(tr("Alignment", "Perataan"), listOf(tr("Left", "Kiri"), tr("Center", "Tengah"), tr("Right", "Kanan")), enabled) { index ->
                    update { it.copy(alignment = TextAlign.entries[index]) }
                }
                Action(tr("Bold", "Tebal"), enabled, layer.bold) { update { it.copy(bold = !it.bold) } }
            }
            Meta(when (layer.alignment) {
                TextAlign.LEFT -> tr("Aligned left", "Rata kiri")
                TextAlign.CENTER -> tr("Centered", "Rata tengah")
                TextAlign.RIGHT -> tr("Aligned right", "Rata kanan")
            })
            ScalarEditor(tr("Size (px)", "Ukuran (px)"), currentSize, propertyLimits.getValue(FontSizeProperty), enabled) { value ->
                update { textLayerWithSize(it, session.playhead, value) }
            }
            ScalarEditor(tr("Width spacing (×)", "Lebar teks (×)"), layer.letterSpacing + 1f, .85f..3f, enabled) { value ->
                update { it.copy(letterSpacing = (value - 1f).coerceIn(-.15f, 2f)) }
            }
            ScalarEditor(tr("Line spacing", "Jarak baris"), layer.lineHeight, .5f..4f, enabled) { value ->
                update { it.copy(lineHeight = value) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(24.dp).background(Color(color ?: layer.color), CompactShape).border(1.dp, Line, CompactShape))
                OutlinedTextField(value = colorInput, onValueChange = { colorInput = it.take(9) },
                    modifier = Modifier.weight(1f), enabled = enabled, singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    label = { Text(tr("RGB or ARGB hex", "Heksadesimal RGB/ARGB"), fontSize = 10.sp) })
                Action(tr("Apply", "Terapkan"), enabled && color != null && color != layer.color) {
                    color?.let { updated -> update { it.copy(color = updated) } }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(tr("Done", "Selesai")) } })
}

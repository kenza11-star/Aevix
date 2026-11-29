package com.aevix.editor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale

internal fun colorHex(color: Int): String = "#%08X".format(Locale.ROOT, color)
internal fun parseColor(text: String): Int {
    val value = text.trim().removePrefix("#")
    require(value.length == 6 || value.length == 8)
    return value.toLong(16).toInt() or (if (value.length == 6) 0xFF000000.toInt() else 0)
}

@Composable
internal fun ScalarEditor(label: String, value: Float, range: ClosedFloatingPointRange<Float>, enabled: Boolean,
                          onCommit: (Float) -> Unit) {
    val limited = value.coerceIn(range)
    var slider by remember(limited) { mutableFloatStateOf(limited) }
    var draft by remember(value) { mutableStateOf("%.3f".format(Locale.ROOT, value).trimEnd('0').trimEnd('.')) }
    val parsed = draft.toFloatOrNull()?.takeIf { it in range }
    val localizedLabel = label
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (enabled) {
            LabelField(localizedLabel, draft, Modifier.weight(1f), true) { draft = it.take(16) }
            Action("Set", parsed != null && parsed != limited) { parsed?.let(onCommit) }
        } else Meta("$localizedLabel · $draft")
    }
    if (enabled) {
        Slider(slider, { slider = it }, onValueChangeFinished = { onCommit(slider) }, valueRange = range,
            modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).semantics { contentDescription = localizedLabel })
    }
}


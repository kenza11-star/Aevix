package com.aevix.editor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

class MainActivity : ComponentActivity() {
    private val session by viewModels<EditorSession>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val darkBars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = darkBars, navigationBarStyle = darkBars)
        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                session.finishLayerGesture()
                session.pause()
            }
        })
        setContent {
            val light = session.scene == null
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
            Aevix(session)
        }
    }
}

internal val Base = Color(0xFF161D2C)
internal val Panel = Color(0xFF202B3C)
internal val Raised = Color(0xFF2A394B)
internal val Line = Color(0xFF3B4A5C)
internal val Accent = Color(0xFF55E0CB)
internal val Ink = Color(0xFFEDF4FC)
internal val Muted = Color(0xFFB0BED1)
internal val ErrorInk = Color(0xFFFF9A9F)
internal val CompactShape = RoundedCornerShape(5.dp)
internal val LocalLanguage = compositionLocalOf { "en" }

@Composable internal fun tr(en: String, id: String): String = if (LocalLanguage.current == "id") id else en

@Composable
private fun Aevix(session: EditorSession) {
    val dashboardState = rememberSaveableStateHolder()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(session.notice) {
        val message = session.notice ?: return@LaunchedEffect
        snackbar.showSnackbar(message, duration = SnackbarDuration.Long)
        if (session.notice == message) session.notice = null
    }
    CompositionLocalProvider(LocalLanguage provides session.language) {
        MaterialTheme(
            colorScheme = if (session.scene == null) HomeColorScheme else darkColorScheme(primary = Accent, onPrimary = Base, primaryContainer = Color(0xFF214B4B), onPrimaryContainer = Ink, outlineVariant = Line, background = Base, onBackground = Ink,
                surface = Panel, onSurface = Ink, surfaceVariant = Raised, onSurfaceVariant = Muted, outline = Line, error = ErrorInk),
            shapes = Shapes(extraSmall = CompactShape, small = CompactShape, medium = RoundedCornerShape(9.dp)),
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    val current = session.scene
                    if (current == null) dashboardState.SaveableStateProvider("dashboard") { Dashboard(session) }
                    else key(current.id) { Editor(current, session) }
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(12.dp))
                }
            }
            if (session.pendingImport != null) ImportReviewDialog(session)
        }
    }
}

@Composable
internal fun Action(label: String, enabled: Boolean = true, selected: Boolean = false, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, shape = CompactShape,
        modifier = Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)) {
        Text(label, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
internal fun Primary(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, shape = CompactShape, modifier = Modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 15.dp, vertical = 8.dp)) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable internal fun Rule() = HorizontalDivider(color = Line, thickness = 1.dp)
@Composable internal fun Meta(label: String, modifier: Modifier = Modifier, color: Color = Muted) {
    Text(label, modifier, color = color, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun LabelField(label: String, value: String, modifier: Modifier = Modifier, numeric: Boolean = false,
                        singleLine: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, modifier, label = { Text(label, fontSize = 12.sp) }, singleLine = singleLine,
        textStyle = MaterialTheme.typography.bodySmall,
        keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text))
}

@Composable
internal fun Choice(label: String, options: List<String>, enabled: Boolean = true, select: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Action(label, enabled) { open = true }
        DropdownMenu(open, { open = false }, modifier = Modifier.heightIn(max = 380.dp)) {
            options.forEachIndexed { i, title ->
                DropdownMenuItem(text = { Text(title, fontSize = 14.sp) }, onClick = { open = false; select(i) })
            }
        }
    }
}

@Composable
internal fun Section(label: String) {
    Text(label, Modifier.padding(top = 13.dp, bottom = 5.dp), color = Ink, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
}

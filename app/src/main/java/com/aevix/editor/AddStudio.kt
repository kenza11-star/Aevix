package com.aevix.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class AddType(val title: String, val mark: Mark) {
    SHAPES("Shapes", Mark.SHAPE), MEDIA("Media", Mark.IMAGE), TEXT("Text", Mark.TEXT),
    SOUND("Audio", Mark.TIME), OBJECTS("Objects", Mark.MULTI), TEMPLATES("Templates", Mark.COPY), PATH("Paths", Mark.STROKE)
}

@Composable
internal fun AddStudio(scene: Scene, session: EditorSession, modifier: Modifier, onClose: () -> Unit,
                       onMedia: () -> Unit, onSvg: () -> Unit, onDraw: () -> Unit, onTemplate: (Scene)->Unit, onAdded: (Kind)->Unit) {
    var tab by rememberSaveable { mutableStateOf(AddType.SHAPES) }
    fun create(kind: Kind, name: String, shape: String = "rectangle") {
        val span = minOf(scene.width,scene.height) * .3f
        val text = kind == Kind.TEXT
        val solid = kind == Kind.SOLID
        val layer = Layer(kind = kind, name = name, shape = shape, width = if (solid) scene.width.toFloat()
            else if (text) scene.width*.80f else span, height = if(solid) scene.height.toFloat() else if(text) span*.6f else span,
            inUs = session.playhead, outUs = scene.durationUs, color = if (text) -1 else Accent.toArgb(), text = if (text) "" else "Aevix")
        session.add(layer)
        onAdded(kind)
    }
    Column(modifier.fillMaxWidth().background(Panel)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                for (choice in AddType.entries) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        StudioButton(choice.mark, choice.title, active = choice == tab, modifier = Modifier.width(51.dp)) { tab = choice }
                        Text(choice.title, color = if (choice == tab) Accent else Muted, fontSize = 9.sp)
                    }
                }
            }
            StudioButton(Mark.CLOSE, "Close add layer", onClick = onClose)
        }
        Spacer(Modifier.height(5.dp))
        Rule()
        when (tab) {
            AddType.SHAPES -> LazyColumn(Modifier.fillMaxSize(), contentPadding=PaddingValues(5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(shapes.chunked(5)) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        row.forEach { shape ->
                            Column(Modifier.weight(1f).height(58.dp).background(Raised, CompactShape)
                                .semantics { contentDescription = shape.label }.clickable { create(Kind.SHAPE, shape.label, shape.id) },
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                ShapeSample(shape.id, Ink, Modifier.size(28.dp))
                                Text(shape.label, fontSize = 8.sp, maxLines = 1)
                            }
                        }
                        repeat(5-row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            AddType.MEDIA -> Column(Modifier.padding(7.dp)) {
                Action("Browse device", onClick = onMedia)
                LocalMediaStrip(session, onSelect = { source ->
                    val duration = source.outUs - source.inUs
                    session.add(source.copy(id = newId(), parent = null, clip = null, inUs = session.playhead,
                        outUs = (session.playhead + duration).coerceAtMost(scene.durationUs), tracks = emptyMap()))
                    onAdded(source.kind)
                })
            }
            AddType.TEXT -> Row(Modifier.padding(6.dp)) {
                ToolTile(Mark.TEXT, "Text layer", modifier = Modifier.width(95.dp)) { create(Kind.TEXT, "Text") }
            }
            AddType.OBJECTS -> Row(Modifier.padding(6.dp), horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                ToolTile(Mark.FILL, "Solid", modifier = Modifier.width(74.dp)) { create(Kind.SOLID, "Solid") }
                ToolTile(Mark.MOVE, "Null", modifier = Modifier.width(74.dp)) { create(Kind.NULL, "Null control") }
            }
            AddType.PATH -> Row(Modifier.padding(6.dp), horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                ToolTile(Mark.STROKE, "Draw path", modifier = Modifier.width(90.dp), onClick = onDraw)
                ToolTile(Mark.ADD, "Import SVG", modifier = Modifier.width(90.dp), onClick = onSvg)
            }
            AddType.SOUND -> LazyColumn(Modifier.fillMaxSize()) {
                item { Action("Import audio", onClick = onMedia) }
                items(sounds, key = SoundEffect::id) { sound ->
                    Action(sound.title) { session.addSound(sound); onAdded(Kind.AUDIO) }
                }
            }
            AddType.TEMPLATES -> LazyColumn(Modifier.fillMaxSize()) {
                items(starterTemplates(), key = Scene::id) { item ->
                    Action(item.title) { onTemplate(item) }
                }
            }
        }
    }
}

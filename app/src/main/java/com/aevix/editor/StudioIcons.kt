package com.aevix.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class Mark {
    BACK, ADD, SHARE, SETTINGS, MORE, UNDO, REDO, PLAY, PAUSE, PREVIOUS, NEXT, FIT, GRID, EYE, HIDE, LOCK, UNLOCK,
    COPY, TRASH, SPLIT, MULTI, CHAIN, ALIGN, FILL, STROKE, BLEND, MOVE, SHAPE, EFFECT, TIME, TEXT, IMAGE, GRAPH, KEY, CHECK, CLOSE,
}

@Composable
internal fun Glyph(mark: Mark, color: Color, modifier: Modifier = Modifier.size(21.dp)) {
    Canvas(modifier) {
        val unit = size.width / 24f
        fun p(x: Int, y: Int) = Offset(x * unit, y * unit)
        fun line(vararg coords: Int) {
            for (i in 0 until coords.size - 2 step 2) {
                drawLine(color, p(coords[i], coords[i+1]), p(coords[i+2], coords[i+3]), 1.55f * unit, StrokeCap.Round)
            }
        }
        fun ring(x: Int, y: Int, r: Int) = drawCircle(color, r * unit, p(x,y), style = Stroke(1.5f * unit))
        fun dot(x: Int, y: Int, r: Float = 1.4f) = drawCircle(color, r * unit, p(x,y))
        fun box(x: Int, y: Int, w: Int, h: Int) = drawRect(color, p(x,y), Size(w * unit, h * unit), style = Stroke(1.5f * unit))
        fun triangle(x: Int, y: Int, far: Int) {
            val path = Path().apply { moveTo(x * unit, y * unit); lineTo(far * unit, 12 * unit); lineTo(x * unit, (24-y)*unit); close() }
            drawPath(path, color)
        }
        when (mark) {
            Mark.BACK -> { line(11,5,4,12,11,19); line(4,12,21,12) }
            Mark.ADD -> { line(5,12,19,12); line(12,5,12,19) }
            Mark.SHARE -> { line(5,13,5,20,19,20,19,13); line(12,16,12,4); line(7,9,12,4,17,9) }
            Mark.SETTINGS -> { line(5,7,19,7); line(5,12,19,12); line(5,17,19,17); dot(8,7); dot(15,12); dot(10,17) }
            Mark.MORE -> { dot(5,12); dot(12,12); dot(19,12) }
            Mark.UNDO -> { line(9,6,4,11,9,16); line(4,11,15,11,19,14,19,19) }
            Mark.REDO -> { line(15,6,20,11,15,16); line(20,11,9,11,5,14,5,19) }
            Mark.PLAY -> triangle(8,5,19)
            Mark.PAUSE -> { box(8,5,2,14); box(14,5,2,14) }
            Mark.PREVIOUS -> { triangle(17,6,7); line(5,6,5,18) }
            Mark.NEXT -> { triangle(7,6,17); line(19,6,19,18) }
            Mark.FIT -> { line(5,9,5,5,9,5); line(15,5,19,5,19,9); line(19,15,19,19,15,19); line(9,19,5,19,5,15) }
            Mark.GRID -> { box(5,5,14,14); line(5,12,19,12); line(12,5,12,19) }
            Mark.EYE, Mark.HIDE -> { line(3,12,7,8,12,6,17,8,21,12,17,16,12,18,7,16,3,12); dot(12,12,2.3f)
                if (mark == Mark.HIDE) line(5,20,20,5)
            }
            Mark.LOCK, Mark.UNLOCK -> { box(6,11,12,9); line(9,11,9,7,11,4,15,4,17,7); if(mark == Mark.LOCK) line(17,7,17,11); dot(12,15) }
            Mark.COPY -> { box(8,8,11,12); line(15,5,5,5,5,16) }
            Mark.TRASH -> { line(5,6,19,6); line(8,6,8,20,16,20,16,6); line(10,4,14,4) }
            Mark.SPLIT -> { box(4,7,6,10); box(14,7,6,10); line(12,3,12,21) }
            Mark.MULTI -> { box(5,5,9,9); box(11,11,8,8) }
            Mark.CHAIN -> { line(10,8,12,6,18,6,20,9,20,12,16,14); line(14,16,12,18,6,18,4,15,4,12,8,10); line(9,15,15,9) }
            Mark.ALIGN -> { line(5,5,5,19); box(8,7,9,3); box(8,14,12,3) }
            Mark.FILL -> { line(4,10,11,3,19,11,11,19,4,12,4,10); line(5,12,17,12); dot(20,17) }
            Mark.STROKE -> { box(5,5,13,13); line(9,20,20,20,20,9) }
            Mark.BLEND -> { ring(9,12,5); ring(15,12,5) }
            Mark.MOVE -> { line(12,3,12,21); line(3,12,21,12); line(8,7,12,3,16,7); line(8,17,12,21,16,17) }
            Mark.SHAPE -> { line(12,4,20,12,12,20,4,12,12,4); box(10,10,4,4) }
            Mark.EFFECT -> { line(12,3,14,9,21,12,14,14,12,21,9,14,3,12,9,9,12,3); dot(19,5,1f) }
            Mark.TIME -> { ring(12,12,8); line(12,7,12,12,16,14) }
            Mark.TEXT -> { line(5,7,19,7); line(12,7,12,19); line(9,19,15,19) }
            Mark.IMAGE -> { box(4,5,16,14); dot(9,9); line(5,16,11,12,14,15,17,10,20,14) }
            Mark.GRAPH -> { line(5,5,5,19,20,19); line(7,16,11,14,14,8,19,6); dot(14,8) }
            Mark.KEY -> line(12,4,20,12,12,20,4,12,12,4)
            Mark.CHECK -> line(5,13,10,18,20,7)
            Mark.CLOSE -> { line(6,6,18,18); line(6,18,18,6) }
        }
    }
}

@Composable
internal fun StudioButton(mark: Mark, label: String, enabled: Boolean = true, active: Boolean = false,
                          modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.sizeIn(minWidth = 43.dp, minHeight = 42.dp)
        .semantics { contentDescription = label }
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
        Glyph(mark, when {
            !enabled -> Muted.copy(alpha = .35f)
            active -> Accent
            else -> Ink
        })
    }
}

@Composable
internal fun ToolTile(mark: Mark, label: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.height(55.dp).background(Raised.copy(alpha = .65f), CompactShape)
        .clickable(enabled, role = Role.Button, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        val tint = if (enabled) Ink else Muted.copy(alpha = .45f)
        Glyph(mark, tint, Modifier.size(17.dp))
        Text(label, color = tint, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
    }
}

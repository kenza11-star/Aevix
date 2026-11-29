package com.aevix.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class HomeLesson(
    val id: String,
    val title: Pair<String, String>,
    val summary: Pair<String, String>,
    val steps: List<Pair<String, String>>,
)

internal val homeLessons = listOf(
    HomeLesson("first", "Create your first project" to "Buat proyek pertama", "Canvas settings and the first layer" to "Pengaturan kanvas dan lapisan pertama", listOf(
        "From Studio, tap Create new. Choose Project, enter a name, and select a canvas ratio. A 9:16 canvas fits portrait video." to
            "Dari Studio, ketuk Buat baru. Pilih Proyek, beri nama, dan pilih rasio kanvas. Kanvas 9:16 sesuai dengan video potret.",
        "Choose a resolution, frame rate, and background. Tap Create to open the timeline." to
            "Pilih resolusi, laju bingkai, dan latar. Ketuk Buat untuk membuka linimasa.",
        "Tap Add layer. Choose a shape, then tap its bar in the timeline to open its tools. Use Color & Fill to change its color." to
            "Ketuk Tambah lapisan. Pilih bentuk, lalu ketuk bilahnya di linimasa untuk membuka alat. Gunakan Warna & Isi untuk mengubah warnanya.",
        "Go back to Studio and reopen your project from Recent projects. Aevix saves edits automatically." to
            "Kembali ke Studio dan buka lagi dari Proyek terbaru. Aevix menyimpan perubahan secara otomatis.",
    )),
    HomeLesson("motion", "Animate with keyframes" to "Animasikan dengan keyframe", "Position, timing, and easing" to "Posisi, durasi, dan easing", listOf(
        "Select a shape layer and open Move & Transform. Keep the playhead inside the layer's timing bar." to
            "Pilih lapisan bentuk dan buka Pindah & Transformasi. Jaga playhead di dalam bilah waktu lapisan.",
        "Set a keyframe for Position near the beginning. Move the playhead farther along the timeline and change the position." to
            "Tetapkan keyframe Posisi di dekat awal. Geser playhead lebih jauh dan ubah posisi.",
        "Play the timeline to check the movement. Open the easing graph between the two keyframes and try an ease-in-out preset." to
            "Putar linimasa untuk memeriksa gerak. Buka grafik easing di antara dua keyframe dan coba preset ease-in-out.",
    )),
    HomeLesson("template", "Adapt a template" to "Sesuaikan templat", "Replace artwork and customize text" to "Ganti media dan sesuaikan teks", listOf(
        "Open Templates and select Travel postcard. Tap Play or scrub the timeline to preview the animation." to
            "Buka Templat dan pilih Travel postcard. Ketuk Putar atau geser linimasa untuk melihat animasi.",
        "Under Replace media, tap Cover image and select a local picture. Update the title and subtitle in the text fields." to
            "Di bagian Ganti media, ketuk Cover image dan pilih gambar lokal. Ubah judul dan subjudul pada kolom teks.",
        "Tap Continue to edit the new project. You can also enable Save to My templates to keep the customized version as a reusable template." to
            "Ketuk Lanjut untuk mengedit proyek baru. Aktifkan Simpan ke Templat saya untuk menyimpan versi yang dapat digunakan kembali.",
    )),
    HomeLesson("move", "Import and back up" to "Impor dan cadangkan", "Keep a portable Aevix package" to "Simpan paket Aevix portabel", listOf(
        "In Projects, tap Import XML and choose a local XML file. Review any compatibility messages before importing." to
            "Di Proyek, ketuk Impor XML dan pilih berkas XML lokal. Tinjau pesan kompatibilitas sebelum mengimpor.",
        "To repair an imported media layer, select it and use Replace media to choose the same media type from your device." to
            "Untuk memperbaiki lapisan media hasil impor, pilih lapisannya dan gunakan Ganti media dengan jenis media yang sama dari perangkat.",
        "In the editor, open Export and choose Aevix package with media. Save the package in Files. To reopen a backup, use the import options in Projects." to
            "Di editor, buka Ekspor dan pilih paket Aevix dengan media. Simpan ke Berkas. Untuk membuka cadangan, gunakan opsi impor di Proyek.",
    )),
)

@Composable
internal fun HomeLessonRow(lesson: HomeLesson, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = HomeShape, color = colors.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            HomeLessonArt(lesson.id, Modifier.size(73.dp, 56.dp))
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(tr(lesson.title.first, lesson.title.second), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                HomeMeta(tr(lesson.summary.first, lesson.summary.second))
            }
        }
    }
}

@Composable
internal fun HomeLessonDetail(lesson: HomeLesson, back: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) { HomeIcon(HomeGlyph.BACK, tr("All tutorials", "Semua tutorial")) }
            Text(tr(lesson.title.first, lesson.title.second), Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        HomeLessonArt(lesson.id, Modifier.fillMaxWidth().height(123.dp))
        lesson.steps.forEachIndexed { index, (english, indonesian) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.size(27.dp).background(colors.primaryContainer, HomeShape), contentAlignment = Alignment.Center) {
                    Text("${index + 1}", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colors.onPrimaryContainer)
                }
                Text(tr(english, indonesian), Modifier.weight(1f).padding(start = 11.dp), fontSize = 14.sp, lineHeight = 21.sp)
            }
        }
    }
}

@Composable
private fun HomeLessonArt(id: String, modifier: Modifier) {
    val colors = when (id) {
        "first" -> Color(0xFF183547) to Color(0xFF76D1BB)
        "motion" -> Color(0xFF2F315B) to Color(0xFFB5A9FE)
        "template" -> Color(0xFF874A35) to Color(0xFFF8CD9E)
        else -> Color(0xFF18483C) to Color(0xFFAFE0B7)
    }
    Canvas(modifier.clip(HomeShape).background(colors.first)) {
        val unit = minOf(size.width, size.height) / 40f
        val left = center.x - 22 * unit
        val top = center.y - 13 * unit
        val radius = CornerRadius(1.5f * unit)
        drawRoundRect(colors.second.copy(alpha = .26f), Offset(left, top), Size(44 * unit, 26 * unit), radius)
        drawRoundRect(colors.second, Offset(left + 5 * unit, top + 5 * unit), Size(34 * unit, 8 * unit), radius)
        repeat(3) { index ->
            val x = left + (5 + 11 * index) * unit
            drawRoundRect(colors.second.copy(alpha = .5f + index * .12f), Offset(x, top + 17 * unit), Size(8 * unit, 4 * unit), radius)
        }
        if (id == "motion") drawLine(Color.White, Offset(center.x + 3 * unit, top - 3 * unit),
            Offset(center.x + 3 * unit, top + 29 * unit), strokeWidth = unit)
    }
}

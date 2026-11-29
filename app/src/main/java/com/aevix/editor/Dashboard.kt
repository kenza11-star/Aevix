package com.aevix.editor

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class HomePage { STUDIO, LEARN, PROJECTS, TEMPLATES }
private enum class ProjectShelf { PROJECTS, ELEMENTS, TEMPLATES, TRASH }

@Composable
internal fun Dashboard(session: EditorSession) {
    var page by rememberSaveable { mutableStateOf(HomePage.STUDIO) }
    var shelf by rememberSaveable { mutableStateOf(ProjectShelf.PROJECTS) }
    var query by rememberSaveable { mutableStateOf("") }
    var sortByTitle by rememberSaveable { mutableStateOf(false) }
    var category by rememberSaveable { mutableStateOf("") }
    var modal by rememberSaveable { mutableStateOf("") }
    var lessonId by rememberSaveable { mutableStateOf<String?>(null) }
    var rename by remember { mutableStateOf<ProjectSummary?>(null) }
    var templateId by rememberSaveable { mutableStateOf<String?>(null) }
    val starterScenes = remember { starterTemplates() }
    val savedTemplate by produceState<Scene?>(null, templateId, session.store) {
        value = null
        val id = templateId ?: return@produceState
        if (starterScenes.any { it.id == id }) return@produceState
        try {
            value = withContext(Dispatchers.IO) { session.store.load(id) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            session.notice = error.message ?: "Couldn't open template"
            templateId = null
        }
    }
    val draft = starterScenes.firstOrNull { it.id == templateId } ?: savedTemplate?.takeIf { it.id == templateId }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(session::importFile)
    }

    fun navigate(next: HomePage) {
        if (page != next) query = ""
        page = next
        lessonId = null
        templateId = null
    }
    fun focusShelf(next: ProjectShelf) {
        navigate(HomePage.PROJECTS)
        shelf = next
        query = ""
    }
    fun openRow(row: ProjectSummary) {
        if (row.type == SceneType.TEMPLATE) templateId = row.id else session.open(row.id)
    }

    val latest = session.projects.filter { it.type == SceneType.PROJECT }.take(5)
    val items = when (shelf) {
        ProjectShelf.PROJECTS -> session.projects.filter { it.type == SceneType.PROJECT }
        ProjectShelf.ELEMENTS -> session.projects.filter { it.type == SceneType.ELEMENT }
        ProjectShelf.TEMPLATES -> session.projects.filter { it.type == SceneType.TEMPLATE }
        ProjectShelf.TRASH -> session.deleted
    }.filter { it.title.contains(query.trim(), ignoreCase = true) }.let { rows ->
        if (sortByTitle) rows.sortedBy { it.title.lowercase() } else rows.sortedByDescending { it.modifiedAt }
    }
    val currentLesson = homeLessons.find { it.id == lessonId }
    BackHandler(enabled = currentLesson != null || page != HomePage.STUDIO) {
        if (currentLesson != null) lessonId = null else navigate(HomePage.STUDIO)
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        HomeHeader { modal = "settings" }
        if (session.loading || templateId != null && draft == null) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        key(page, currentLesson?.id) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 18.dp, top = 16.dp, end = 18.dp, bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                when (page) {
                    HomePage.STUDIO -> {
                        item {
                            HomeSection(tr("Start with a template", "Mulai dengan templat"), tr("Browse", "Jelajahi")) {
                                navigate(HomePage.TEMPLATES)
                            }
                        }
                        item {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                starterScenes.forEach { scene ->
                                    Column(Modifier.width(92.dp).clip(HomeShape).clickable(role = Role.Button) { templateId = scene.id }) {
                                        TemplateCover(scene, session, Modifier.fillMaxWidth().height(60.dp))
                                        Text(scene.title, Modifier.padding(vertical = 6.dp), fontSize = 11.sp,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                        item {
                            HomeSection(tr("Recent projects", "Proyek terbaru"), tr("View all", "Lihat semua")) {
                                focusShelf(ProjectShelf.PROJECTS)
                            }
                        }
                        if (latest.isEmpty() && !session.loading) {
                            item {
                                HomeEmpty(
                                    tr("No projects yet", "Belum ada proyek"),
                                    tr("Create a blank project or use a template to start editing.", "Buat proyek kosong atau gunakan templat untuk mulai mengedit."),
                                    HomeGlyph.PROJECTS,
                                )
                            }
                        }
                        items(latest, key = { it.id }) { row ->
                            HomeProjectRow(row, session, false, { openRow(row) }) { rename = row }
                        }
                        item {
                            HomeOutlinedAction(
                                tr("New project", "Proyek baru"), tr("Choose a canvas, frame rate and background", "Pilih kanvas, FPS, dan latar"),
                                HomeGlyph.ADD, Modifier.fillMaxWidth(),
                            ) { modal = "create" }
                        }
                        item {
                            HomeSection(tr("Learn Aevix", "Belajar Aevix"), tr("All tutorials", "Semua tutorial")) { navigate(HomePage.LEARN) }
                        }
                        item { HomeLessonRow(homeLessons.first()) { navigate(HomePage.LEARN); lessonId = homeLessons.first().id } }
                    }
                    HomePage.PROJECTS -> {
                        item {
                            HomeSection(tr("Your library", "Pustaka Anda"), trailing = {
                                HomeMenu(
                                    tr("Sort", "Urutkan"), HomeGlyph.SORT,
                                    listOf(tr("Recently edited", "Baru diedit"), tr("Name A–Z", "Nama A–Z")),
                                    selected = if (sortByTitle) 1 else 0,
                                ) { sortByTitle = it == 1 }
                            })
                        }
                        item {
                            HomeOutlinedAction(
                                tr("Import XML", "Impor XML"), tr("Open a local project file", "Buka berkas proyek lokal"),
                                HomeGlyph.IMPORT, Modifier.fillMaxWidth(),
                                trailing = {
                                    HomeMenu(tr("Import options", "Opsi impor"), HomeGlyph.MORE, listOf(
                                        tr("Choose XML file", "Pilih berkas XML"), tr("Paste XML", "Tempel XML"),
                                        tr("Open Aevix package, JSON or SVG", "Buka paket Aevix, JSON, atau SVG"),
                                    )) { i ->
                                        when (i) {
                                            0 -> documents.launch(xmlMimeTypes)
                                            1 -> modal = "xml"
                                            2 -> documents.launch(arrayOf("*/*"))
                                        }
                                    }
                                },
                            ) { documents.launch(xmlMimeTypes) }
                        }
                        item {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ProjectShelf.entries.forEach { section ->
                                    HomeFilter(
                                        when (section) {
                                            ProjectShelf.PROJECTS -> tr("Projects", "Proyek")
                                            ProjectShelf.ELEMENTS -> tr("Elements", "Elemen")
                                            ProjectShelf.TEMPLATES -> tr("My templates", "Templat saya")
                                            ProjectShelf.TRASH -> tr("Trash", "Sampah")
                                        }, shelf == section,
                                    ) { focusShelf(section) }
                                }
                            }
                        }
                        item { HomeSearch(tr("Search library", "Cari di pustaka"), query) { query = it } }
                        if (!session.loading && items.isEmpty()) {
                            item {
                                HomeEmpty(
                                    if (query.isNotBlank()) tr("No matches", "Tidak ditemukan") else when (shelf) {
                                        ProjectShelf.PROJECTS -> tr("No projects yet", "Belum ada proyek")
                                        ProjectShelf.ELEMENTS -> tr("No saved elements", "Belum ada elemen")
                                        ProjectShelf.TEMPLATES -> tr("No saved templates", "Belum ada templat")
                                        ProjectShelf.TRASH -> tr("Trash is empty", "Sampah kosong")
                                    },
                                    if (query.isNotBlank()) tr("Try a different title.", "Coba judul lain.") else when (shelf) {
                                        ProjectShelf.PROJECTS -> tr("Create a project or import one from this device.", "Buat atau impor proyek dari perangkat ini.")
                                        ProjectShelf.ELEMENTS -> tr("Choose Element in the creation sheet.", "Pilih Elemen saat membuat berkas baru.")
                                        ProjectShelf.TEMPLATES -> tr("Choose Template in the creation sheet or save a copy from the catalog.", "Pilih Templat saat membuat berkas baru atau simpan salinan dari katalog.")
                                        ProjectShelf.TRASH -> tr("Restore a deleted project from this library.", "Pulihkan proyek yang dihapus dari pustaka ini.")
                                    },
                                    if (shelf == ProjectShelf.TRASH) HomeGlyph.TRASH else HomeGlyph.PROJECTS,
                                )
                            }
                        }
                        items(items, key = { it.id }) { row ->
                            HomeProjectRow(row, session, shelf == ProjectShelf.TRASH, { openRow(row) }) { rename = row }
                        }
                    }
                    HomePage.TEMPLATES -> {
                        item {
                            HomeSection(tr("Template library", "Pustaka templat"), tr("My templates", "Templat saya")) {
                                focusShelf(ProjectShelf.TEMPLATES)
                            }
                        }
                        item { HomeSearch(tr("Search templates", "Cari templat"), query) { query = it } }
                        item {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                HomeFilter(tr("All", "Semua"), category.isEmpty()) { category = "" }
                                starterScenes.map(::starterCategory).distinct().forEach { name ->
                                    HomeFilter(name, category == name) { category = name }
                                }
                            }
                        }
                        val matches = starterScenes.filter { scene ->
                            val group = starterCategory(scene)
                            (category.isEmpty() || category == group) &&
                                (scene.title.contains(query.trim(), true) || group.contains(query.trim(), true))
                        }
                        if (matches.isEmpty()) item {
                            HomeEmpty(tr("No matching templates", "Templat tidak ditemukan"),
                                tr("Try another title or category.", "Coba judul atau kategori lain."), HomeGlyph.TEMPLATES)
                        }
                        items(matches.chunked(2)) { pair ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                pair.forEach { scene ->
                                    Surface(onClick = { templateId = scene.id }, modifier = Modifier.weight(1f),
                                        shape = HomeShape, color = MaterialTheme.colorScheme.surface,
                                        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                        Column {
                                            TemplateCover(scene, session, Modifier.fillMaxWidth().height(108.dp), rounded = false)
                                            Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
                                                Text(scene.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                HomeMeta("${starterCategory(scene)} · ${homeDuration(scene.durationUs)}")
                                            }
                                        }
                                    }
                                }
                                if (pair.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                    HomePage.LEARN -> {
                        if (currentLesson == null) {
                            item { HomeSection(tr("Aevix tutorials", "Tutorial Aevix")) }
                            items(homeLessons, key = { it.id }) { lesson -> HomeLessonRow(lesson) { lessonId = lesson.id } }
                        } else {
                            item { HomeLessonDetail(currentLesson) { lessonId = null } }
                        }
                    }
                }
            }
        }
        HomeNavigation(page, ::navigate) { modal = "create" }
    }

    if (modal == "create") {
        val start = remember {
            Scene(type = when (shelf) {
                ProjectShelf.ELEMENTS -> SceneType.ELEMENT
                ProjectShelf.TEMPLATES -> SceneType.TEMPLATE
                else -> SceneType.PROJECT
            }.takeIf { page == HomePage.PROJECTS } ?: SceneType.PROJECT)
        }
        ProjectForm(start, false, { modal = "" }) {
            modal = ""
            if (it.type == SceneType.ELEMENT) focusShelf(ProjectShelf.ELEMENTS)
            if (it.type == SceneType.TEMPLATE) focusShelf(ProjectShelf.TEMPLATES)
            session.newProject(it)
        }
    }
    if (modal == "settings") SettingsDialog(session) { modal = "" }
    if (modal == "xml") {
        var xml by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { modal = "" }, title = { Text(tr("Paste project XML", "Tempel XML proyek")) },
            text = { LabelField("XML", xml, Modifier.fillMaxWidth().heightIn(min = 110.dp, max = 340.dp), singleLine = false) { xml = it.take(1_000_000) } },
            confirmButton = { TextButton(enabled = xml.isNotBlank(), onClick = { session.importXml(xml); modal = "" }) { Text(tr("Scan", "Pindai")) } },
            dismissButton = { TextButton(onClick = { modal = "" }) { Text(tr("Cancel", "Batal")) } },
        )
    }
    rename?.let { row ->
        var title by rememberSaveable(row.id) { mutableStateOf(row.title) }
        AlertDialog(
            onDismissRequest = { rename = null }, title = { Text(tr("Rename", "Ubah nama")) },
            text = { LabelField(tr("Title", "Judul"), title) { title = it.take(120) } },
            confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = { session.rename(row.id, title); rename = null }) { Text(tr("Save", "Simpan")) } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text(tr("Cancel", "Batal")) } },
        )
    }
    draft?.let { source ->
        TemplateSetup(source, session, { templateId = null }, onContinue = { result ->
            templateId = null
            if (result.type == SceneType.TEMPLATE) focusShelf(ProjectShelf.TEMPLATES)
            session.newProject(result)
        }, allowSaveTemplate = true)
    }
}

private val xmlMimeTypes = arrayOf("application/xml", "text/xml", "text/plain", "application/octet-stream")
internal val HomeShape = RoundedCornerShape(8.dp)

@Composable
private fun HomeHeader(settings: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().height(57.dp).padding(start = 17.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(32.dp).clip(RoundedCornerShape(7.dp)).background(Color(0xFF152739)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.aevix_mark), null, Modifier.size(24.dp), tint = Color.Unspecified)
            }
            Text("Aevix", Modifier.padding(start = 9.dp).weight(1f), fontSize = 23.sp, fontWeight = FontWeight.ExtraBold)
            IconButton(onClick = settings) { HomeIcon(HomeGlyph.SETTINGS, tr("Settings", "Pengaturan")) }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun HomeNavigation(page: HomePage, onSelect: (HomePage) -> Unit, onCreate: () -> Unit) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.fillMaxWidth().height(63.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            HomeNavItem(HomeGlyph.STUDIO, tr("Studio", "Studio"), page == HomePage.STUDIO, Modifier.weight(1f)) { onSelect(HomePage.STUDIO) }
            HomeNavItem(HomeGlyph.LEARN, tr("Learn", "Belajar"), page == HomePage.LEARN, Modifier.weight(1f)) { onSelect(HomePage.LEARN) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                FilledIconButton(onClick = onCreate, modifier = Modifier.size(47.dp), shape = RoundedCornerShape(13.dp)) {
                    HomeIcon(HomeGlyph.ADD, tr("Create new", "Buat baru"), Modifier.size(24.dp))
                }
            }
            HomeNavItem(HomeGlyph.PROJECTS, tr("Projects", "Proyek"), page == HomePage.PROJECTS, Modifier.weight(1f)) { onSelect(HomePage.PROJECTS) }
            HomeNavItem(HomeGlyph.TEMPLATES, tr("Templates", "Templat"), page == HomePage.TEMPLATES, Modifier.weight(1f)) { onSelect(HomePage.TEMPLATES) }
        }
    }
}

@Composable
private fun HomeNavItem(icon: HomeGlyph, label: String, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val textColor = if (active) colors.primary else colors.onSurfaceVariant
    Column(
        modifier.fillMaxHeight().semantics { selected = active }.clickable(role = Role.Tab, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.width(39.dp).height(27.dp).clip(RoundedCornerShape(9.dp))
            .background(if (active) colors.primaryContainer else Color.Transparent), contentAlignment = Alignment.Center) {
            HomeIcon(icon, null, Modifier.size(18.dp), textColor)
        }
        Text(label, color = textColor, fontSize = 10.sp, maxLines = 1, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun HomeProjectRow(row: ProjectSummary, session: EditorSession, deleted: Boolean, open: () -> Unit, rename: () -> Unit) {
    val cover by projectCover(row, session.store, deleted)
    val colors = MaterialTheme.colorScheme
    Surface(shape = HomeShape, color = colors.surface, border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 70.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(HomeShape).clickable(enabled = !deleted && !row.unreadable, role = Role.Button, onClick = open)
                .padding(horizontal = 7.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                HomeCover(cover?.bitmap, cover?.background ?: colors.surfaceVariant, Modifier.size(72.dp, 54.dp))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(row.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val date = remember(row.modifiedAt) {
                        DateUtils.getRelativeTimeSpanString(row.modifiedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                    }
                    if (row.unreadable) HomeMeta(tr("Unreadable save", "Simpanan tidak terbaca"), color = colors.error)
                    else {
                        val type = when (row.type) {
                            SceneType.PROJECT -> tr("Project", "Proyek")
                            SceneType.ELEMENT -> tr("Element", "Elemen")
                            SceneType.TEMPLATE -> tr("Template", "Templat")
                        }
                        val metadata = cover?.let { "${it.width} × ${it.height} · ${it.rate.label()} fps · ${homeDuration(it.durationUs)}" } ?: type
                        HomeMeta(metadata)
                        HomeMeta(if (row.recovered) tr("Recovered save", "Simpanan dipulihkan") else date, color = if (row.recovered) colors.primary else colors.onSurfaceVariant)
                    }
                }
            }
            if (deleted) TextButton(onClick = { session.restore(row.id) }) { Text(tr("Restore", "Pulihkan"), fontSize = 12.sp) }
            else {
                val choices = buildList<Pair<String, () -> Unit>> {
                    if (!row.unreadable) {
                        if (row.type == SceneType.TEMPLATE) add(tr("Edit template", "Edit templat") to { session.open(row.id) })
                        add(tr("Rename", "Ubah nama") to rename)
                        add(tr("Duplicate", "Duplikat") to { session.duplicateProject(row.id) })
                    }
                    add(tr("Move to trash", "Pindah ke sampah") to { session.trash(row.id) })
                }
                HomeMenu(tr("Project actions", "Tindakan proyek"), HomeGlyph.MORE, choices.map { it.first }) { index ->
                    choices[index].second()
                }
            }
        }
    }
}

@Composable
internal fun ShapeSample(id: String, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.background(Raised, CompactShape)) {
        val path = shapePath(id, size.width * .64f, size.height * .64f)
        drawIntoCanvas {
            val canvas = it.nativeCanvas
            canvas.save()
            canvas.translate(center.x, center.y)
            canvas.drawPath(path, android.graphics.Paint(3).apply { this.color = color.toArgb() })
            canvas.restore()
        }
    }
}

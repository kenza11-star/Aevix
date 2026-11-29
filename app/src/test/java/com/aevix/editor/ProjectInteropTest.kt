package com.aevix.editor

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectInteropTest {
    @get:Rule val folders = TemporaryFolder()

    @Test fun damagedCurrentProjectOpensTheLastGoodRevision() {
        val home = folders.newFolder()
        val store = ProjectStore(home)
        val scene = Scene(title = "Pertama")
        store.save(scene)
        store.save(scene.copy(title = "Kedua"))
        File(home, "active/${scene.id}/scene.json").writeText("truncated")
        assertEquals(scene, store.load(scene.id))
        assertTrue(store.list().single().recovered)
        store.save(scene.copy(title = "Ketiga"))
        File(home, "active/${scene.id}/scene.json").writeText("truncated again")
        assertEquals(scene, store.load(scene.id))
    }

    @Test fun trashAndRestoreMoveTheSameProjectAndKeepPreviousRevision() {
        val root = folders.newFolder()
        val store = ProjectStore(root)
        val scene = Scene(title = "Animasi ★")
        store.save(scene)
        store.save(scene.copy(title = "Animasi ★★"))
        store.trash(scene.id)
        assertTrue(store.list().isEmpty())
        assertEquals(scene.id, store.listTrash().single().id)
        ProjectStore(root).restore(scene.id)
        assertEquals("Animasi ★★", store.load(scene.id).title)
        File(root, "active/${scene.id}/scene.json").writeText("")
        assertEquals(scene, store.load(scene.id))
    }

    @Test fun packageIncludesOnlyReferencedMediaAndKeepsEditableScene() {
        val store = ProjectStore(folders.newFolder())
        val digest = store.putAsset("abc".byteInputStream())
        val unused = store.putAsset("unused".byteInputStream())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", digest)
        val scene = sceneWithAnimation(digest)
        val bytes = ByteArrayOutputStream().also { ProjectExchange(store).writePackage(scene, it) }
        val receiver = ProjectStore(folders.newFolder())
        assertEquals(scene, ProjectExchange(receiver).readPackage(bytes.toByteArray().inputStream()))
        assertEquals("abc", receiver.assetFile(digest).readText())
        assertFalse(receiver.assetFile(unused).exists())
    }

    @Test fun packagesCanLeaveMediaForLaterRelinkingWithoutChangingAnimation() {
        val store = ProjectStore(folders.newFolder())
        val digest = store.putAsset("abc".byteInputStream())
        val scene = sceneWithAnimation(digest)
        val bytes = ByteArrayOutputStream().also { ProjectExchange(store).writePackage(scene, it, includeMedia = false) }
        val receiver = ProjectStore(folders.newFolder())
        val imported = ProjectExchange(receiver).readPackage(bytes.toByteArray().inputStream())
        assertFalse(receiver.assetFile(digest).exists())
        val replacement = receiver.putAsset("replacement".byteInputStream())
        assertEquals(scene.layers[1].copy(asset = replacement), imported.relink(scene.layers[1].id, replacement).layers[1])
    }

    @Test fun packagesRejectTraversalAndAlteredMediaWithoutInstallingIt() {
        val store = ProjectStore(folders.newFolder())
        val exchange = ProjectExchange(store)
        assertThrows(IllegalArgumentException::class.java) {
            exchange.readPackage(zip("../outside" to "attack").inputStream())
        }
        val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val scene = sceneWithAnimation(digest)
        val payload = ByteArrayOutputStream().also { exchange.writeJson(scene, it) }.toString(Charsets.UTF_8.name())
        val manifest = """{"schema":1,"projectId":"${scene.id}","projectSha256":"${payload.byteInputStream().sha256()}","assets":[{"digest":"$digest","bytes":3}]}"""
        assertThrows(IllegalArgumentException::class.java) {
            exchange.readPackage(zip("manifest.json" to manifest, "project.json" to payload, "assets/$digest" to "xyz").inputStream())
        }
        assertFalse(store.assetFile(digest).exists())
    }

    @Test fun packagesRejectZipSymlinksAndTruncatedDirectories() {
        val exchange = ProjectExchange(ProjectStore(folders.newFolder()))
        val bytes = ByteArrayOutputStream().also { exchange.writePackage(Scene(), it) }.toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            exchange.readPackage(bytes.copyOf(bytes.size - 6).inputStream())
        }
        val symlink = bytes.copyOf()
        val central = (0..symlink.size - 46).first { index ->
            symlink[index] == 0x50.toByte() && symlink[index + 1] == 0x4b.toByte() &&
                symlink[index + 2] == 1.toByte() && symlink[index + 3] == 2.toByte()
        }
        symlink[central + 5] = 3
        symlink[central + 41] = 0xa0.toByte()
        assertThrows(IllegalArgumentException::class.java) { exchange.readPackage(symlink.inputStream()) }
    }

    @Test fun packageCarriesTheFontReferencedByAnEditableTextLayer() {
        val store = ProjectStore(folders.newFolder())
        val font = store.putAsset("fixture font bytes".byteInputStream())
        val text = Layer(kind = Kind.TEXT, font = font, text = "Keterangan")
        val scene = Scene(layers = listOf(text))
        val bytes = ByteArrayOutputStream().also { ProjectExchange(store).writePackage(scene, it) }
        val receiver = ProjectStore(folders.newFolder())
        assertEquals(scene, ProjectExchange(receiver).readPackage(bytes.toByteArray().inputStream()))
        assertEquals("fixture font bytes", receiver.assetFile(font).readText())
    }

    @Test fun packagePreviewIsBoundedAndCannotReplaceTheEditableProject() {
        val exchange = ProjectExchange(ProjectStore(folders.newFolder()))
        val scene = Scene(title = "Judul")
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jr4sAAAAASUVORK5CYII=",
        )
        val archive = ByteArrayOutputStream().also { exchange.writePackage(scene, it, previewPng = png) }.toByteArray()
        val contents = ZipInputStream(archive.inputStream()).use { input ->
            buildMap { while (true) put((input.nextEntry ?: break).name, input.readBytes()) }
        }
        assertArrayEquals(png, contents.getValue("preview.png"))
        assertEquals(scene, exchange.readPackage(archive.inputStream()))
        val oversized = png.copyOf().apply { this[17] = 1 }
        assertThrows(IllegalArgumentException::class.java) {
            exchange.writePackage(scene, ByteArrayOutputStream(), previewPng = oversized)
        }
    }

    @Test fun nativeJsonRequiresProjectIdentityAndSchema() {
        val exchange = ProjectExchange(ProjectStore(folders.newFolder()))
        assertThrows(IllegalArgumentException::class.java) { exchange.readJson("{}".byteInputStream()) }
    }

    @Test fun nativeXmlRoundTripsUnicodeAndReportsPreservedExtensions() {
        val exchange = ProjectExchange(ProjectStore(folders.newFolder()))
        val scene = sceneWithAnimation(null)
        val exported = ByteArrayOutputStream().also { exchange.writeXml(scene, it) }.toString(Charsets.UTF_8.name())
        assertEquals(scene, exchange.readXml(exported.byteInputStream()).scene)
        val extension = exported.replace("</aevix-scene>", "<extra flag=\"now\">keep &amp; edit</extra></aevix-scene>")
        val partial = exchange.readXml(extension.byteInputStream())
        assertTrue(partial.requiresConfirmation)
        assertTrue(partial.diagnostics.any { "extra" in it })
        assertEquals(extension, partial.scene?.sourceXml)
        assertEquals(scene.layers, partial.scene?.layers)
    }

    @Test fun foreignXmlProducesNoMisleadingProjectAndDtdIsRejected() {
        val exchange = ProjectExchange(ProjectStore(folders.newFolder()))
        val source = "<foreign><layer /></foreign>"
        val foreign = exchange.readXml(source.byteInputStream())
        assertNull(foreign.scene)
        assertEquals(source, foreign.originalXml)
        assertThrows(IllegalArgumentException::class.java) {
            exchange.readXml("""<!DOCTYPE aevix-scene SYSTEM "file:///etc/hostname"><aevix-scene/>""".byteInputStream())
        }
    }

    @Test fun xmlTreatsDtdMarkersInProjectStringsAsData() {
        val exchange = ProjectExchange(ProjectStore(folders.newFolder()))
        val scene = Scene(layers = listOf(Layer(text = "<!DOCTYPE test> & ]]> Lampu")))
        val bytes = ByteArrayOutputStream().also { exchange.writeXml(scene, it) }
        assertEquals(scene, exchange.readXml(bytes.toByteArray().inputStream()).scene)
    }

    @Test fun svgMapsViewBoxAndNestedTransformsIntoCenteredEditableLayers() {
        val svg = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">
              <g transform="translate(10 20)" fill="#f00">
                <rect x="10" y="10" width="20" height="10"/>
              </g>
              <path d="M10 90 L90 90" stroke="#123456" fill="none"/>
              <script>ignored()</script>
            </svg>
        """.trimIndent()
        val result = SvgCodec.read(svg.byteInputStream(), Scene(width = 100, height = 100))
        val rectangle = result.layers.first()
        assertEquals(-20f, rectangle.x, 0.001f)
        assertEquals(-15f, rectangle.y, 0.001f)
        assertEquals(20f, rectangle.width, 0.001f)
        assertEquals(10f, rectangle.height, 0.001f)
        assertEquals(0xFFFF0000.toInt(), rectangle.color)
        assertEquals(2, result.layers.size)
        assertTrue(result.diagnostics.any { "script" in it })
    }

    @Test fun svgEditableQuadraticBoundsMatchTheRenderedCurve() {
        val svg = """
            <svg viewBox="0 0 100 100"><path d="M0 0 Q50 100 100 0"/></svg>
        """.trimIndent()
        val result = SvgCodec.read(svg.byteInputStream(), Scene(width = 100, height = 100)).layers.single()
        assertEquals(50f, result.height, 0.001f)
        assertEquals(-25f, result.y, 0.001f)
        assertEquals(1, result.vector.contours.size)
        assertEquals(2, result.vector.contours.single().nodes.size)
    }

    @Test fun svgExportKeepsVectorPlacementAndStrokeAndDisclosesOtherLayers() {
        val source = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 200">
              <path d="M20 30 Q40 5 70 30 T120 30" fill="none" stroke="#abcdef" stroke-width="3"/>
            </svg>
        """.trimIndent()
        val scene = Scene(width = 200, height = 200, background = 0)
        val layer = SvgCodec.read(source.byteInputStream(), scene).layers.single()
        val exported = ByteArrayOutputStream()
        val diagnostics = SvgCodec.write(scene.copy(layers = listOf(layer, Layer(kind = Kind.VIDEO))), exported)
        assertTrue(diagnostics.any { "VIDEO" in it })
        val result = SvgCodec.read(exported.toByteArray().inputStream(), scene).layers.single()
        assertEquals(layer.x, result.x, 0.001f)
        assertEquals(layer.y, result.y, 0.001f)
        assertEquals(layer.vector.strokeWidth, result.vector.strokeWidth, 0.001f)
        assertEquals(layer.vector.strokeColor, result.vector.strokeColor)
    }

    private fun sceneWithAnimation(digest: String?): Scene {
        val parent = Layer(kind = Kind.NULL)
        val media = Layer(
            kind = Kind.IMAGE, parent = parent.id, name = "Pemandangan 雲",
            asset = digest, assetName = "rembulan.png",
            tracks = mapOf("opacity" to listOf(Key(0, 0.2f, Curve(0.15f, 0.6f, 0.5f, 1f)), Key(90_000, 1f))),
            effects = listOf(Effect(type = "original-fixture", raw = "<raw property=\"raw\"/>")),
        )
        return Scene(title = "Sesudah & sebelum 🌙", rate = Rate(30_000, 1001), layers = listOf(parent, media))
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { archive ->
            entries.forEach { (name, contents) ->
                archive.putNextEntry(ZipEntry(name))
                archive.write(contents.toByteArray())
                archive.closeEntry()
            }
        }
    }.toByteArray()
}

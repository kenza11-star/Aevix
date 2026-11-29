package com.aevix.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TextMediaRenderTest {
    private val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "text-media-${newId()}")
    private val store = ProjectStore(File(directory, "projects"))

    @After fun clean() { directory.deleteRecursively() }

    @Test fun missingPackageImageRelinksAndExportsWithItsOriginalEffect() {
        val missingDigest = "a".repeat(64)
        val layer = Layer(name = "Relink me", kind = Kind.IMAGE, asset = missingDigest, assetName = "missing.png",
            width = 64f, height = 64f, inUs = 100_000, outUs = 400_000,
            tracks = mapOf("x" to listOf(Key(100_000, -10f), Key(300_000, 10f))),
            effects = listOf(Effect("invert", params = mapOf("amount" to 1f))))
        val authored = Scene(width = 128, height = 128, durationUs = 500_000, background = 0, layers = listOf(layer))
        val exchange = ProjectExchange(store)
        val archive = ByteArrayOutputStream().also { exchange.writePackage(authored, it, includeMedia = false) }
        val imported = exchange.readPackage(archive.toByteArray().inputStream())
        val request = ExportRequest(ExportFormat.PNG, 250_000, 128, 128, imported.rate)
        val exporter = Exporter(store, File(directory, "output"))

        assertFalse(store.assetFile(missingDigest).exists())
        assertThrows(IllegalStateException::class.java) { exporter.run(imported, request, {}, {}) }

        val image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val png = ByteArrayOutputStream()
        try { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, png)) } finally { image.recycle() }
        val replacement = png.toByteArray().inputStream().use { importMedia(store, it, "replacement.png", imported, request.time) }
        store.save(imported.edit(layer.id) { replaceLayerAsset(it, replacement) })
        val reopened = store.load(imported.id)
        assertEquals(layer.copy(asset = replacement.asset, assetName = "replacement.png"), reopened.layers.single())

        val file = exporter.run(reopened, request, {}, {}).first
        val frame = checkNotNull(BitmapFactory.decodeFile(file.path))
        try {
            assertEquals(Color.CYAN, frame.getPixel(64, 64))
            assertEquals(Color.TRANSPARENT, frame.getPixel(0, 0))
        } finally { frame.recycle() }
    }

    @Test fun multilingualTextEditsAndFontSizeReachRenderedPixels() {
        val layer = Layer(kind = Kind.TEXT, text = "Selamat pagi\nمرحبا", color = Color.WHITE,
            width = 256f, height = 116f, fontSize = 16f, bold = false, outUs = 500_000,
            tracks = mapOf("fontSize" to listOf(Key(0, 16f))))
        val scene = Scene(width = 320, height = 120, durationUs = 500_000, background = 0, layers = listOf(layer))
        val frame = Bitmap.createBitmap(scene.width, scene.height, Bitmap.Config.ARGB_8888)
        val time = 200_000L
        try {
            SceneRenderer(store, NativeGpu(scene.width, scene.height, null), scene.width, scene.height, true).use { renderer ->
                fun pixels(current: Scene): IntArray {
                    assertTrue(renderer.draw(current, time, readback = frame).isEmpty())
                    return IntArray(frame.width * frame.height).also { output ->
                        frame.getPixels(output, 0, frame.width, 0, 0, frame.width, frame.height)
                    }
                }
                val initial = pixels(scene)
                val latinRows = initial.take(frame.width * (frame.height / 2))
                val arabicRows = initial.drop(frame.width * (frame.height / 2))
                assertTrue(latinRows.any { Color.alpha(it) > 0 })
                assertTrue(arabicRows.any { Color.alpha(it) > 0 })
                val edited = pixels(scene.edit(layer.id) { it.copy(text = "Selamat malam\nسلام") })
                assertFalse(latinRows == edited.take(frame.width * (frame.height / 2)))
                assertFalse(arabicRows == edited.drop(frame.width * (frame.height / 2)))
                val larger = pixels(scene.edit(layer.id) { textLayerWithSize(it, time, 28f) })
                assertTrue(larger.count { Color.alpha(it) > 0 } > initial.count { Color.alpha(it) > 0 })
            }
        } finally { frame.recycle() }
    }
}

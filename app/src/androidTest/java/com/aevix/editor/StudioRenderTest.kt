package com.aevix.editor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StudioRenderTest {
    @Test fun authoredPositionKeysSurviveSaveAndReopenAndDrivePngExport() {
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, newId())
        val store = ProjectStore(folder)
        val clip = Layer(shape="rectangle", width=24f, height=20f, color=Color.GREEN, outUs=1_000_000)
        val blank = Scene(width=96,height=72,background=0,durationUs=1_000_000)
        try {
            store.save(blank)
            val animation = clip.copy(tracks=mapOf("x" to listOf(Key(0,-22f))))
                .editValue("x", 600_000, 22f)
            store.save(blank.copy(layers=listOf(animation)))
            val reopened = store.load(blank.id)
            assertEquals(animation.tracks, reopened.layers.single().tracks)
            val export = Exporter(store, File(folder,"exports"))
            val options = ExportRequest(ExportFormat.PNG, 0L, 96, 72, reopened.rate)
            val first = export.run(reopened, options, {}, {}).first
            val last = export.run(reopened, options.copy(time=600_000), {}, {}).first
            val a = android.graphics.BitmapFactory.decodeFile(first.path)
            val b = android.graphics.BitmapFactory.decodeFile(last.path)
            try {
                assertTrue(Color.green(a.getPixel(26,36)) > 220)
                assertEquals(0, Color.alpha(a.getPixel(70,36)))
                assertEquals(0, Color.alpha(b.getPixel(26,36)))
                assertTrue(Color.green(b.getPixel(70,36)) > 220)
            } finally {
                a.recycle()
                b.recycle()
            }
        } finally { folder.deleteRecursively() }
    }

    @Test fun radialAndOutlineAreVisibleInTheActualRenderer() {
        val outline = Layer(shape = "rectangle", width = 64f, height = 48f, fill = FillMode.NONE, corner = .65f,
            vector = VectorArt(strokeWidth = 4f, strokeColor = Color.GREEN), outUs = 1_000_000)
        val target = Scene(width = 96, height = 72, background = 0, durationUs = 1_000_000, layers = listOf(outline))
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, newId())
        val store = ProjectStore(folder)
        val bitmap = Bitmap.createBitmap(96,72,Bitmap.Config.ARGB_8888)
        try {
            SceneRenderer(store, NativeGpu(96,72,null),96,72,true).use { render ->
                render.draw(target,0L,readback=bitmap)
                assertEquals(0, Color.alpha(bitmap.getPixel(48,36)))
                assertTrue(Color.green(bitmap.getPixel(48,12)) > 180)
                assertEquals(0, Color.alpha(bitmap.getPixel(16,12)))
                val radial = outline.copy(fill = FillMode.RADIAL, vector = VectorArt(stops =
                    listOf(Stop(0f, Color.RED), Stop(1f, Color.BLUE))))
                render.draw(target.copy(layers=listOf(radial)),0L,readback=bitmap)
                assertTrue(Color.red(bitmap.getPixel(48,36)) > 200)
                assertTrue(Color.blue(bitmap.getPixel(73,36)) > 150)
            }
        } finally {
            bitmap.recycle()
            folder.deleteRecursively()
        }
    }
}

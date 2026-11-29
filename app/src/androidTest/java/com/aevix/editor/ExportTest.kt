package com.aevix.editor

import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExportTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val directory = File(app.cacheDir, "export-test-${newId()}")
    private val store = ProjectStore(File(directory, "projects"))
    private val output = File(directory, "output")
    private val duration = 400_000L
    private val scene = Scene(width = 320, height = 240, durationUs = duration, rate = Rate(10), background = 0,
        layers = listOf(Layer(kind = Kind.SHAPE, shape = "rectangle", width = 60f, height = 40f, color = 0xFFFF0000.toInt(),
            outUs = duration, tracks = mapOf("x" to listOf(Key(0, -45f), Key(300_000, 45f))))))

    @After fun clean() { directory.deleteRecursively() }

    @Test fun pngHasKnownPixelsAndRetainsTransparency() {
        val p = Exporter(store, output).run(scene, ExportRequest(ExportFormat.PNG, 0, 320, 240, scene.rate), {}, {}).first
        val bitmap = checkNotNull(BitmapFactory.decodeFile(p.path))
        try {
            assertEquals(320, bitmap.width)
            assertEquals(240, bitmap.height)
            assertEquals(0xFFFF0000.toInt(), bitmap.getPixel(115, 120))
            assertEquals(0, bitmap.getPixel(204, 120))
        } finally { bitmap.recycle() }
    }

    @Test fun h264AacExportReopensAndDecodes() {
        val pcm = makeWav(duration)
        val digest = pcm.inputStream().use(store::putAsset)
        val audio = Layer(name = "Tone", kind = Kind.AUDIO, asset = digest, outUs = duration)
        val withSound = scene.copy(layers = scene.layers + audio)
        val progress = mutableListOf<ExportProgress>()
        val movie = Exporter(store, output).run(withSound, ExportRequest(ExportFormat.MP4, 0, 320, 240, scene.rate, 600_000),
            progress::add, {}).first
        assertTrue(progress.all { it.fraction in 0f..1f })
        assertTrue(progress.zipWithNext().all { (a, b) -> a.fraction <= b.fraction })
        assertEquals(1f, progress.last().fraction)
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(movie.path)
            val tracks = (0 until extractor.trackCount).associateBy { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) }
            assertEquals(2, tracks.size)
            val stream = requireNotNull(tracks[MediaFormat.MIMETYPE_VIDEO_AVC])
            assertNotNull(tracks[MediaFormat.MIMETYPE_AUDIO_AAC])
            extractor.selectTrack(stream)
            val times = mutableListOf<Long>()
            while (extractor.sampleTime >= 0) { times += extractor.sampleTime; extractor.advance() }
            assertEquals(listOf(0L, 100_000L, 200_000L, 300_000L), times)
        } finally { extractor.release() }
        val decoder = MediaMetadataRetriever()
        try {
            decoder.setDataSource(movie.path)
            val frame = checkNotNull(decoder.getFrameAtTime(100_000, MediaMetadataRetriever.OPTION_CLOSEST))
            try {
                assertEquals(320, frame.width)
                assertEquals(240, frame.height)
                val pixel = frame.getPixel(145, 120)
                assertTrue(android.graphics.Color.red(pixel) > 165)
                assertTrue(android.graphics.Color.green(pixel) < 75)
            } finally { frame.recycle() }
        } finally { decoder.release() }
    }

    @Test fun cancelRemovesIncompleteFile() {
        assertThrows(InterruptedException::class.java) {
            Exporter(store, output).run(scene, ExportRequest(ExportFormat.PNG_SEQUENCE, 0, 64, 48, scene.rate), {},
                { throw InterruptedException("Fixture canceled") })
        }
        assertTrue(output.listFiles().orEmpty().isEmpty())
    }

    private fun makeWav(duration: Long): ByteArray {
        val frames = (duration * MIX_RATE / 1_000_000).toInt()
        val audio = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        audio.put("RIFF".toByteArray()).putInt(36 + frames * 2).put("WAVEfmt ".toByteArray()).putInt(16)
        audio.putShort(1).putShort(1).putInt(MIX_RATE).putInt(MIX_RATE * 2).putShort(2).putShort(16)
        audio.put("data".toByteArray()).putInt(frames * 2)
        repeat(frames) { audio.putShort((sin(it * 2 * PI * 440 / MIX_RATE) * 8192).toInt().toShort()) }
        return audio.array()
    }
}

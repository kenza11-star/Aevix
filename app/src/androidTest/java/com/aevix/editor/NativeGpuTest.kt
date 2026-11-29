package com.aevix.editor

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeGpuTest {
    private val canvas = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 0f, -1f)

    @Test fun readsTopDownPremultipliedPixels() {
        val input = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val output = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        input.setPixel(0, 0, Color.RED)
        input.setPixel(3, 3, Color.argb(128, 0, 255, 0))
        NativeGpu(4, 4, null).use { gpu ->
            gpu.render(0, 0f, 0, arrayOf(input), longArrayOf(1), canvas, intArrayOf(0, 0), floatArrayOf(), readback = output)
        }
        assertEquals(Color.RED, output.getPixel(0, 0))
        assertEquals(Color.argb(128, 0, 255, 0), output.getPixel(3, 3))
        assertEquals(Color.TRANSPARENT, output.getPixel(3, 0))
    }

    @Test fun appliesEffectParametersAndForwardAlphaClip() {
        val source = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val mask = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply {
            for (y in 0..3) for (x in 0..1) setPixel(x, y, Color.WHITE)
        }
        val output = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        val geometry = canvas.copyOf().apply { this[8] = 1f } + canvas.copyOf().apply {
            this[0] = 1f
            this[2] = -1f
        }
        val effects = mutableListOf<Float>()
        assertTrue(Effects.append(Effect("invert", params = mapOf("amount" to 1f)), 0, effects))
        NativeGpu(8, 4, null).use { gpu ->
            gpu.render(0, 0f, 0, arrayOf(source), longArrayOf(1), canvas, intArrayOf(0, 1), effects.toFloatArray(), readback = output)
            assertEquals(Color.CYAN, output.getPixel(0, 0))
            gpu.render(0, 0f, 0, arrayOf(source, mask), longArrayOf(1, 2), geometry,
                intArrayOf(0, 1, 1), effects.toFloatArray(), readback = output)
            assertEquals(Color.TRANSPARENT, output.getPixel(0, 0))
            assertEquals(Color.WHITE, output.getPixel(7, 0))

            val reverseOrder = geometry.copyOfRange(9, 18) + canvas.copyOf().apply { this[8] = 0f }
            gpu.render(0, 0f, 0, arrayOf(mask, source), longArrayOf(2, 1), reverseOrder,
                intArrayOf(0, 0, 1), effects.toFloatArray(), readback = output)
            assertEquals(Color.TRANSPARENT, output.getPixel(0, 0))
            assertEquals(Color.CYAN, output.getPixel(7, 0))
        }
    }

    @Test fun effectRegistryEvaluatesAnimatedParameters() {
        val effect = Effect("invert", tracks = mapOf("amount" to listOf(Key(0, 0f), Key(1_000_000, 1f))))
        val packet = mutableListOf<Float>()
        assertTrue(Effects.append(effect, 250_000, packet))
        assertEquals(4, packet.size)
        assertEquals(0.25f, packet[1], 0.0001f)

        packet.clear()
        assertTrue(Effects.append(Effect("directional_blur", params = mapOf("radius" to 18f, "angle" to 60f)),
            0, packet, pixelScale = 0.5f))
        assertEquals(9f, packet[1], 0.0001f)
        assertEquals(60f, packet[2], 0.0001f)
    }

    @Test fun defaultsRenderDistinctDeterministicPixels() {
        val width = 32
        val height = 24
        val input = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 3..<height) for (x in 4..<width) {
            val alpha = if (x < 10) 128 else 255
            val color = if (y > 12 && x > 23) Color.GREEN else Color.argb(
                alpha, x * 255 / (width - 1), y * 255 / (height - 1), (x + y) % 6 * 51,
            )
            input.setPixel(x, y, color)
        }
        fun pixels() = IntArray(width * height).also { output.getPixels(it, 0, width, 0, 0, width, height) }
        NativeGpu(width, height, null).use { gpu ->
            fun render(packet: FloatArray) = gpu.render(
                0, 0.43f, 430_000_000, arrayOf(input), longArrayOf(1), canvas,
                intArrayOf(0, packet.size / 4), packet, readback = output,
            )
            render(floatArrayOf())
            val baseline = pixels()
            for (spec in Effects.all) {
                val values = mutableListOf<Float>()
                assertTrue(Effects.append(Effect(spec.id), 430_000, values))
                val packet = values.toFloatArray()
                render(packet)
                val first = pixels()
                assertTrue("${spec.id} should change pixels", !first.contentEquals(baseline))
                render(packet)
                assertTrue("${spec.id} should repeat exactly", first.contentEquals(pixels()))
            }
        }
    }
}

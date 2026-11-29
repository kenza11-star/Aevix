package com.aevix.editor

import android.graphics.Bitmap
import android.view.Surface
import java.io.Closeable

/**
 * A fixed-size canvas with an optional preview or encoder surface. The calling thread
 * owns this EGL instance from creation to close, and the caller owns its Surface and Bitmaps.
 */
class NativeGpu(width: Int, height: Int, surface: Surface?, encoder: Boolean = false) : Closeable {
    private val owner = Thread.currentThread()
    private var handle = create(width, height, surface, encoder)

    /**
     * Each image maps to a 9-float geometry entry: origin x/y, horizontal edge x/y,
     * vertical edge x/y, opacity, Blend ordinal, and alpha-clip layer index (-1 for none).
     * Coordinates run left-to-right and top-to-bottom in fractions of the canvas.
     *
     * Effects are (opcode, a, b, c) entries. Offsets are measured in entries and include
     * the terminal offset. Each nonzero token names immutable pixel contents. Zero uploads
     * transient contents. View contains zoom, pan x/y as fractions of the fitted canvas,
     * and a checker flag, all used only for preview presentation.
     */
    fun render(
        background: Int,
        seconds: Float,
        presentationNs: Long,
        images: Array<Bitmap>,
        tokens: LongArray,
        geometry: FloatArray,
        fxOffsets: IntArray,
        fx: FloatArray,
        view: FloatArray = defaultView,
        readback: Bitmap? = null,
    ) {
        check(Thread.currentThread() === owner) { "GPU render must run on the EGL owner thread" }
        check(handle != 0L) { "GPU renderer is closed" }
        if (readback != null) {
            require(!readback.isRecycled && readback.isMutable && readback.isPremultiplied &&
                readback.config == Bitmap.Config.ARGB_8888) { "Readback needs a mutable premultiplied ARGB_8888 bitmap" }
            require(images.none { it === readback }) { "Readback bitmap cannot also be a source image" }
        }
        draw(handle, background, seconds, presentationNs, images, tokens, geometry, fxOffsets, fx, view, readback)
    }

    override fun close() {
        check(Thread.currentThread() === owner) { "GPU close must run on the EGL owner thread" }
        val current = handle
        handle = 0
        if (current != 0L) destroy(current)
    }

    private external fun create(width: Int, height: Int, surface: Surface?, encoder: Boolean): Long
    private external fun draw(
        handle: Long,
        background: Int,
        seconds: Float,
        presentationNs: Long,
        images: Array<Bitmap>,
        tokens: LongArray,
        geometry: FloatArray,
        fxOffsets: IntArray,
        fx: FloatArray,
        view: FloatArray,
        readback: Bitmap?,
    )

    private external fun destroy(handle: Long)

    private companion object {
        val defaultView = floatArrayOf(1f, 0f, 0f, 0f)
        init { System.loadLibrary("aevix") }
    }
}

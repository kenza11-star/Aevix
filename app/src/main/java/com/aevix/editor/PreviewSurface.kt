package com.aevix.editor

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.TextureView
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

class PreviewSurface(context: Context, private val store: ProjectStore) : TextureView(context), TextureView.SurfaceTextureListener {
    private data class Frame(val scene: Scene, val time: Long, val quality: PreviewQuality, val view: FloatArray)
    private val pending = AtomicReference<Frame>()
    private val queued = AtomicBoolean()
    private val thread = HandlerThread("Aevix preview").apply { start() }
    private val renderHandler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var last: Frame? = null
    private var window: Surface? = null
    private var renderer: SceneRenderer? = null
    private var size = 0 to 0
    private var disposed = false

    var onWarnings: (List<String>) -> Unit = {}

    init {
        surfaceTextureListener = this
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun submit(scene: Scene, time: Long, quality: PreviewQuality, view: FloatArray) {
        if (disposed) return
        val frame = Frame(scene, time, quality, view)
        last = frame
        pending.set(frame)
        schedule()
    }
    private fun schedule() {
        if (!queued.compareAndSet(false, true)) return
        renderHandler.post {
            try {
                val frame = pending.getAndSet(null)
                val surface = window
                if (surface != null && surface.isValid && frame != null) draw(frame, surface)
            } finally {
                queued.set(false)
                if (pending.get() != null) schedule()
            }
        }
    }
    private fun draw(frame: Frame, surface: Surface) {
        try {
            val limit = 1536f / maxOf(frame.scene.width, frame.scene.height)
            val scale = minOf(frame.quality.scale, limit)
            val dims = (frame.scene.width * scale).roundToInt().coerceAtLeast(1) to
                (frame.scene.height * scale).roundToInt().coerceAtLeast(1)
            if (dims != size || renderer == null) {
                closeRenderer()
                renderer = SceneRenderer(store, NativeGpu(dims.first, dims.second, surface), dims.first, dims.second, false)
                size = dims
            }
            val warnings = checkNotNull(renderer).draw(frame.scene, frame.time, view = frame.view)
            main.post { if (!disposed && last === frame) onWarnings(warnings) }
        } catch (e: Exception) {
            closeRenderer()
            main.post { if (!disposed && last === frame) onWarnings(listOf(e.message ?: "Preview unavailable")) }
        }
    }
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val surface = Surface(texture)
        renderHandler.post {
            closeWindow()
            window = surface
        }
        last?.let { pending.set(it); schedule() }
    }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        last?.let { pending.set(it); schedule() }
    }
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (disposed) return true
        renderHandler.post {
            closeWindow()
            texture.release()
        }
        // The render thread releases the texture after destroying its EGL surface.
        return false
    }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    fun dispose() {
        if (disposed) return
        disposed = true
        surfaceTextureListener = null
        pending.set(null)
        renderHandler.post { closeWindow(); thread.quitSafely() }
    }
    private fun closeWindow() {
        closeRenderer()
        window?.release()
        window = null
    }
    private fun closeRenderer() {
        renderer?.close()
        renderer = null
    }
}

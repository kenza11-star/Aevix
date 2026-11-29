package com.aevix.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import java.io.Closeable
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.tan

internal class LayerMatrices(private val byId: Map<String, Layer>, private val time: Long) {
    private val transforms = mutableMapOf<String, Matrix>()
    fun of(layer: Layer): Matrix = transforms.getOrPut(layer.id) {
        fun sample(key: String) = layer.sample(key, time)
        Matrix().apply {
            postTranslate(-sample("anchorX"), -sample("anchorY"))
            postScale(sample("sx").coerceIn(-24f, 24f), sample("sy").coerceIn(-24f, 24f))
            postSkew(tan(Math.toRadians(sample("skew").coerceIn(-82f, 82f).toDouble())).toFloat(), 0f)
            postRotate(sample("rotation"))
            postTranslate(sample("x"), sample("y"))
            byId[layer.parent]?.let { postConcat(of(it)) }
        }
    }
}

private val bitmapTokens = AtomicLong(1L)
private data class Sprite(val bitmap: Bitmap, val token: Long, val left: Float, val top: Float, val width: Float, val height: Float)
private data class RasterKey(
    val kind: Kind, val width: Float, val height: Float, val pixels: Int, val color: Int, val shape: String,
    val text: String, val font: String, val bold: Boolean, val size: Float, val spacing: Float, val lineHeight: Float,
    val alignment: TextAlign, val art: VectorArt, val stroke: Float, val trim: Float, val sizing: Sizing, val asset: String?,
    val fill: FillMode, val corner: Float, val shadow: LayerShadow,
)

enum class PreviewQuality(val scale: Float) { LITE(.35f), BALANCED(.625f), HIGH(1f) }

/** A frame shares code with export. The caller owns the render thread and its EGL context. */
class SceneRenderer(
    private val store: ProjectStore, private val gpu: NativeGpu,
    private val width: Int, private val height: Int, private val strict: Boolean,
) : Closeable {
    private val sprites = object : LruCache<RasterKey, Sprite>(24 * 1024 * 1024) {
        override fun sizeOf(key: RasterKey, value: Sprite) = value.bitmap.allocationByteCount
    }
    private val typefaces = LruCache<String, Typeface>(8)
    private val videos = object : LruCache<String, VideoSource>(2) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: VideoSource, newValue: VideoSource?) = oldValue.close()
    }

    fun draw(scene: Scene, time: Long, presentationNs: Long = 0,
             view: FloatArray = floatArrayOf(1f, 0f, 0f, 0f), readback: Bitmap? = null): List<String> {
        val warnings = linkedSetOf<String>()
        val byId = scene.layers.associateBy(Layer::id)
        val transforms = LayerMatrices(byId, time)
        val layers = scene.layers.filter { it.visible && time in it.inUs..<it.outUs && it.kind != Kind.NULL && it.kind != Kind.AUDIO }
        val index = layers.mapIndexed { i, layer -> layer.id to i }.toMap()
        val images = ArrayList<Bitmap>(layers.size)
        val tokens = LongArray(layers.size)
        val geometry = FloatArray(layers.size * 9)
        val offsets = IntArray(layers.size + 1)
        val passes = mutableListOf<Float>()
        val imageCap = kotlin.math.sqrt(8_388_608.0 / layers.size.coerceAtLeast(1)).toInt().coerceIn(128, 2048)
        for ((i, layer) in layers.withIndex()) {
            val w = layer.sample("width", time).coerceIn(1f, 4096f)
            val h = layer.sample("height", time).coerceIn(1f, 4096f)
            val mat = transforms.of(layer)
            val scale = minOf(width.toFloat() / scene.width, height.toFloat() / scene.height)
            val footprint = floatArrayOf(w, 0f, 0f, h)
            mat.mapVectors(footprint)
            val rasterPixels = ceil(max(max(abs(footprint[0]), abs(footprint[1])), max(abs(footprint[2]), abs(footprint[3]))) *
                scale / 64f).toInt().let { (it.coerceIn(1, 32) * 64).coerceAtMost(imageCap) }
            val sprite = try {
                raster(layer, time, w, h, rasterPixels)
            } catch (e: Exception) {
                val message = "${layer.name} · ${e.message ?: "Cannot render layer"}"
                if (strict) throw IllegalStateException(message, e)
                warnings += message
                missingSprite(w, h)
            }
            images += sprite.bitmap
            tokens[i] = sprite.token
            val points = floatArrayOf(sprite.left, sprite.top, sprite.left + sprite.width, sprite.top, sprite.left, sprite.top + sprite.height)
            mat.mapPoints(points)
            val off = i * 9
            geometry[off] = .5f + points[0] / scene.width
            geometry[off + 1] = .5f + points[1] / scene.height
            geometry[off + 2] = (points[2] - points[0]) / scene.width
            geometry[off + 3] = (points[3] - points[1]) / scene.height
            geometry[off + 4] = (points[4] - points[0]) / scene.width
            geometry[off + 5] = (points[5] - points[1]) / scene.height
            var alpha = layer.sample("opacity", time).coerceIn(0f, 1f)
            var parent = byId[layer.parent]
            while (parent != null) {
                if (!parent.visible || time !in parent.inUs..<parent.outUs) alpha = 0f
                alpha *= parent.sample("opacity", time).coerceIn(0f, 1f)
                parent = byId[parent.parent]
            }
            val clipIndex = index[layer.clip]
            geometry[off + 6] = if (layer.clip != null && clipIndex == null) 0f else alpha
            geometry[off + 7] = layer.blend.ordinal.toFloat()
            geometry[off + 8] = clipIndex?.toFloat() ?: -1f
            offsets[i] = passes.size / 4
            for (effect in layer.effects) if (effect.enabled && !Effects.append(effect, time, passes, minOf(sprite.bitmap.width / sprite.width, sprite.bitmap.height / sprite.height))) {
                val message = "${layer.name} · Unsupported effect ${effect.type}"
                if (strict) error(message)
                warnings += message
            }
        }
        offsets[layers.size] = passes.size / 4
        gpu.render(scene.background, time / 1_000_000f, presentationNs, images.toTypedArray(), tokens,
            geometry, offsets, passes.toFloatArray(), view, readback)
        return warnings.toList()
    }

    private fun raster(layer: Layer, time: Long, w: Float, h: Float, pixels: Int): Sprite {
        val stroke = layer.sample("stroke", time).coerceIn(0f, 128f)
        val trim = layer.sample("trim", time).coerceIn(0f, 1f)
        val size = layer.sample("fontSize", time).coerceIn(4f, 512f)
        val corner = layer.sample("corner", time)
        val key = RasterKey(layer.kind, w, h, pixels, layer.color, layer.shape, layer.text, layer.font, layer.bold,
            size, layer.letterSpacing, layer.lineHeight, layer.alignment, layer.vector, stroke, trim, layer.sizing, layer.asset, layer.fill, corner, layer.shadow)
        if (layer.kind != Kind.VIDEO) sprites.get(key)?.let { return it }
        val supportsStyle = layer.kind in setOf(Kind.SHAPE, Kind.VECTOR, Kind.SOLID, Kind.TEXT)
        val shadow = layer.shadow
        val spread = if (shadow.radius > 0f) shadow.radius * 2 + max(abs(shadow.dx), abs(shadow.dy)) else 0f
        val margin = if (supportsStyle) max(max(2f, stroke * 2f), spread) else 0f
        val rw = w + margin * 2
        val rh = h + margin * 2
        val factor = pixels.toFloat() / max(rw, rh)
        val bitmap = Bitmap.createBitmap(ceil(rw * factor).toInt(), ceil(rh * factor).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(bitmap.width / rw, bitmap.height / rh)
        canvas.translate(w / 2f + margin, h / 2f + margin)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = layer.color }
        when (layer.kind) {
            Kind.SOLID, Kind.VECTOR, Kind.SHAPE -> {
                val path = if (layer.kind == Kind.VECTOR) vectorPath(layer.vector) else
                    shapePath(if (layer.kind == Kind.SOLID) "rectangle" else layer.shape, w, h, corner)
                val stops = layer.vector.stops
                if (shadow.radius > 0f && layer.fill != FillMode.NONE) {
                    paint.setShadowLayer(shadow.radius, shadow.dx, shadow.dy, shadow.color)
                    val color = paint.color
                    paint.color = android.graphics.Color.BLACK
                    // DST_OUT removes the shape interior from the separate shadow pass.
                    val saved = canvas.saveLayer(null, null)
                    canvas.drawPath(path, paint)
                    paint.clearShadowLayer()
                    paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
                    canvas.drawPath(path, paint)
                    paint.xfermode = null
                    paint.color = color
                    canvas.restoreToCount(saved)
                }
                if (stops.size >= 2 && layer.fill in setOf(FillMode.AUTO, FillMode.LINEAR, FillMode.RADIAL)) {
                    val colors = stops.map(Stop::color).toIntArray()
                    val positions = stops.map(Stop::offset).toFloatArray()
                    paint.shader = if (layer.fill == FillMode.RADIAL) RadialGradient(0f, 0f, max(w, h) / 2,
                        colors, positions, Shader.TileMode.CLAMP) else LinearGradient(-w / 2, 0f, w / 2, 0f,
                        colors, positions, Shader.TileMode.CLAMP)
                }
                if (trim >= 1f && layer.fill != FillMode.NONE) {
                    if (layer.fill == FillMode.MEDIA) {
                        val bitmapFill = decodeImage(store.assetFile(requireNotNull(layer.asset) { "Relink image fill" }), pixels)
                        val save = canvas.save()
                        try {
                            canvas.clipPath(path)
                            drawMedia(canvas, bitmapFill, layer.sizing, w, h, paint)
                        } finally {
                            canvas.restoreToCount(save)
                            bitmapFill.recycle()
                        }
                    } else canvas.drawPath(path, paint)
                }
                if (stroke > 0f) {
                    paint.shader = null
                    paint.color = layer.vector.strokeColor
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = stroke
                    paint.strokeCap = Paint.Cap.valueOf(layer.vector.cap.name)
                    paint.strokeJoin = Paint.Join.valueOf(layer.vector.join.name)
                    if (layer.vector.dash > 0f) paint.pathEffect = DashPathEffect(floatArrayOf(layer.vector.dash, layer.vector.dash), 0f)
                    canvas.drawPath(trimmedPath(path, trim), paint)
                }
            }
            Kind.TEXT -> {
                val textPaint = TextPaint(paint).apply {
                    textSize = size
                    typeface = font(layer.font, layer.bold)
                    textScaleX = (1f + layer.letterSpacing).coerceIn(.85f, 3f)
                }
                val alignment = when (layer.alignment) {
                    TextAlign.LEFT -> Layout.Alignment.ALIGN_NORMAL
                    TextAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
                    TextAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
                }
                val layout = StaticLayout.Builder.obtain(layer.text, 0, layer.text.length, textPaint, w.toInt().coerceAtLeast(1))
                    .setAlignment(alignment).setLineSpacing(0f, layer.lineHeight).setIncludePad(false).build()
                canvas.translate(-w / 2f, -layout.height / 2f)
                if (layer.fill != FillMode.NONE) {
                    if (shadow.radius > 0f) textPaint.setShadowLayer(shadow.radius, shadow.dx, shadow.dy, shadow.color)
                    layout.draw(canvas)
                    textPaint.clearShadowLayer()
                }
                if (stroke > 0f) {
                    textPaint.color = layer.vector.strokeColor
                    textPaint.style = Paint.Style.STROKE
                    textPaint.strokeJoin = Paint.Join.valueOf(layer.vector.join.name)
                    textPaint.strokeWidth = stroke
                    layout.draw(canvas)
                }
            }
            Kind.IMAGE, Kind.VIDEO -> {
                val digest = requireNotNull(layer.asset) { "Relink missing media" }
                val file = store.assetFile(digest)
                require(file.isFile) { "Relink missing media" }
                val source = if (layer.kind == Kind.IMAGE) decodeImage(file, pixels)
                else (videos.get(digest) ?: VideoSource(file).also { videos.put(digest, it) }).frame(layer, time, pixels)
                try { drawMedia(canvas, source, layer.sizing, w, h, paint) }
                finally { source.recycle() }
            }
            Kind.AUDIO, Kind.NULL -> error("Nonvisual layer")
        }
        val result = Sprite(bitmap, if (layer.kind == Kind.VIDEO) 0 else bitmapTokens.getAndIncrement(), -rw / 2, -rh / 2, rw, rh)
        if (layer.kind != Kind.VIDEO) sprites.put(key, result)
        return result
    }

    private fun drawMedia(canvas: Canvas, bitmap: Bitmap, sizing: Sizing, w: Float, h: Float, paint: Paint) {
        val fit = minOf(w / bitmap.width, h / bitmap.height)
        val fill = max(w / bitmap.width, h / bitmap.height)
        val scale = if (sizing == Sizing.FILL) fill else fit
        val dw = if (sizing == Sizing.STRETCH) w else bitmap.width * scale
        val dh = if (sizing == Sizing.STRETCH) h else bitmap.height * scale
        canvas.drawBitmap(bitmap, Rect(0, 0, bitmap.width, bitmap.height), RectF(-dw / 2, -dh / 2, dw / 2, dh / 2),
            paint.apply { alpha = 255 })
    }

    private fun font(identifier: String, bold: Boolean): Typeface {
        val key = "$identifier/$bold"
        return typefaces.get(key) ?: run {
            val base = if (isDigest(identifier)) {
                val file = store.assetFile(identifier)
                require(file.isFile) { "Replace missing font" }
                Typeface.createFromFile(file)
            } else Typeface.create(identifier, Typeface.NORMAL)
            Typeface.create(base, if (bold) Typeface.BOLD else Typeface.NORMAL).also { typefaces.put(key, it) }
        }
    }

    private fun missingSprite(w: Float, h: Float): Sprite {
        val bmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF3F1927.toInt())
        val paint = Paint().apply { color = 0xFFFF839B.toInt(); strokeWidth = 2f }
        c.drawLine(0f, 0f, 32f, 32f, paint)
        c.drawLine(32f, 0f, 0f, 32f, paint)
        return Sprite(bmp, 0L, -w / 2f, -h / 2f, w, h)
    }

    override fun close() {
        videos.evictAll()
        sprites.evictAll()
        typefaces.evictAll()
        gpu.close()
    }
}

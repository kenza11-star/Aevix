package com.aevix.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.io.InputStream
import kotlin.math.max

data class MediaInfo(val kind: Kind, val width: Int = 0, val height: Int = 0, val durationUs: Long = 0, val audio: Boolean = false)

fun importMedia(store: ProjectStore, stream: InputStream, name: String, scene: Scene, startUs: Long): Layer {
    val digest = store.putAsset(stream)
    val info = probeMedia(store.assetFile(digest))
    val maxSide = max(info.width, info.height).coerceAtLeast(1)
    val side = minOf(scene.width, scene.height) * 0.85f
    val start = startUs.coerceIn(0, scene.durationUs - 1)
    val end = if (info.durationUs > 0) minOf(scene.durationUs, start + info.durationUs) else scene.durationUs
    return Layer(name = name.take(120), kind = info.kind, inUs = start, outUs = end,
        width = (info.width * side / maxSide).coerceAtLeast(1f), height = (info.height * side / maxSide).coerceAtLeast(1f),
        asset = digest, assetName = name.take(255))
}

fun probeMedia(file: File): MediaInfo {
    require(file.isFile) { "Missing media" }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
        checkImageSize(bounds.outWidth, bounds.outHeight)
        // ImageDecoder reports the dimensions after applying embedded orientation.
        if (Build.VERSION.SDK_INT >= 28) {
            var width = bounds.outWidth
            var height = bounds.outHeight
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                width = info.size.width
                height = info.size.height
                decoder.setTargetSize(1, 1)
            }
            return MediaInfo(Kind.IMAGE, width, height)
        }
        return MediaInfo(Kind.IMAGE, bounds.outWidth, bounds.outHeight)
    }

    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.path)
        var video: MediaFormat? = null
        var audio: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("video/") && video == null) video = f
            if (mime.startsWith("audio/") && audio == null) audio = f
        }
        if (video != null) {
            val width = video.getInteger(MediaFormat.KEY_WIDTH)
            val height = video.getInteger(MediaFormat.KEY_HEIGHT)
            checkImageSize(width, height)
            val rotation = if (video.containsKey(MediaFormat.KEY_ROTATION)) video.getInteger(MediaFormat.KEY_ROTATION) else 0
            val swap = rotation % 180 != 0
            return MediaInfo(Kind.VIDEO, if (swap) height else width, if (swap) width else height,
                duration(video), audio != null)
        }
        if (audio != null) return MediaInfo(Kind.AUDIO, durationUs = duration(audio), audio = true)
    } finally {
        extractor.release()
    }
    error("Unsupported image, video or audio")
}

private fun duration(format: MediaFormat): Long {
    require(format.containsKey(MediaFormat.KEY_DURATION)) { "Media duration is unavailable" }
    return format.getLong(MediaFormat.KEY_DURATION).also { require(it in 1..3_600_000_000) { "Unsupported media duration" } }
}

private fun checkImageSize(width: Int, height: Int) {
    require(width in 1..8192 && height in 1..8192 && width.toLong() * height <= 33_554_432) {
        "Media dimensions exceed the safe decode limit"
    }
}

fun decodeImage(file: File, maxSide: Int): Bitmap {
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val (w, h) = info.size.let { it.width to it.height }
            checkImageSize(w, h)
            val scale = (maxSide.toFloat() / max(w, h)).coerceAtMost(1f)
            decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        }.let(::rgba8888)
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    checkImageSize(bounds.outWidth, bounds.outHeight)
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    return checkNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
    })) { "Cannot decode image" }
}

fun rgba8888(bitmap: Bitmap): Bitmap {
    if (bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
    return checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))
}

class VideoSource(file: File) : AutoCloseable {
    private val retriever = MediaMetadataRetriever()
    private val info: MediaInfo
    init {
        try {
            info = probeMedia(file)
            check(info.kind == Kind.VIDEO)
            retriever.setDataSource(file.path)
        } catch (e: Exception) {
            retriever.release()
            throw e
        }
    }
    fun frame(layer: Layer, time: Long, maxSide: Int): Bitmap {
        val factor = (maxSide.toFloat() / max(info.width, info.height)).coerceAtMost(1f)
        val t = layer.mediaTime(time, info.durationUs)
        val bitmap = if (Build.VERSION.SDK_INT >= 27) {
            retriever.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST,
                (info.width * factor).toInt().coerceAtLeast(1), (info.height * factor).toInt().coerceAtLeast(1))
        } else {
            require(info.width.toLong() * info.height <= 2_073_600) { "Video exceeds API 26 preview decode limit" }
            retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST)
        }
        return rgba8888(checkNotNull(bitmap) { "Video frame could not be decoded" })
    }
    override fun close() = retriever.release()
}

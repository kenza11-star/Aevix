package com.aevix.editor

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

enum class ExportFormat(val ext: String, val mime: String) {
    MP4("mp4", "video/mp4"), HEVC("mp4", "video/mp4"), PNG("png", "image/png"), JPEG("jpg", "image/jpeg"),
    PNG_SEQUENCE("zip", "application/zip"), WAV("wav", "audio/wav"), PACKAGE("aevix", "application/zip"),
    XML("xml", "application/xml"), SVG("svg", "image/svg+xml"),
}

data class ExportRequest(
    val format: ExportFormat, val time: Long, val width: Int, val height: Int, val fps: Rate,
    val bitrate: Int = 8_000_000, val quality: Int = 92, val includeMedia: Boolean = true,
)
data class ExportProgress(val stage: String, val fraction: Float)

class Exporter(private val store: ProjectStore, private val temp: File) {
    fun run(scene: Scene, request: ExportRequest, progress: (ExportProgress) -> Unit, cancel: () -> Unit): Pair<File, List<String>> {
        temp.mkdirs()
        require(temp.usableSpace >= 16 * 1024 * 1024) { "Insufficient local storage for export" }
        val output = File.createTempFile("aevix-", ".${request.format.ext}", temp)
        val report = mutableListOf<String>()
        try {
            when (request.format) {
                ExportFormat.MP4, ExportFormat.HEVC -> video(scene, request, output, progress, cancel)
                ExportFormat.PNG, ExportFormat.JPEG -> {
                    val bmp = Bitmap.createBitmap(request.width, request.height, Bitmap.Config.ARGB_8888)
                    try {
                        renderer(request).use {
                            val frame = if (request.format == ExportFormat.JPEG) {
                                scene.copy(background = scene.background or 0xFF000000.toInt())
                            } else scene
                            it.draw(frame, request.time, readback = bmp)
                        }
                        output.outputStream().use { stream ->
                            val format = if (request.format == ExportFormat.PNG) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                            check(bmp.compress(format, request.quality, stream))
                        }
                    } finally { bmp.recycle() }
                }
                ExportFormat.PNG_SEQUENCE -> pngSequence(scene, request, output, progress, cancel)
                ExportFormat.WAV -> wav(scene, output, progress, cancel)
                ExportFormat.PACKAGE -> {
                    val preview = packagePreview(scene, request, cancel)
                    output.outputStream().use { ProjectExchange(store).writePackage(scene, it, request.includeMedia, preview, cancel) }
                }
                ExportFormat.XML -> output.outputStream().use { ProjectExchange(store).writeXml(scene, it) }
                ExportFormat.SVG -> output.outputStream().use { report += SvgCodec.write(scene, it, request.time) }
            }
            cancel()
            check(output.length() > 0) { "Export output is empty" }
            progress(ExportProgress("Ready", 1f))
            return output to report
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        }
    }

    private fun packagePreview(scene: Scene, request: ExportRequest, cancel: () -> Unit): ByteArray? {
        cancel()
        val scale = minOf(1f, 512f / maxOf(scene.width, scene.height))
        val width = (scene.width * scale).roundToInt().coerceAtLeast(1)
        val height = (scene.height * scale).roundToInt().coerceAtLeast(1)
        return runCatching {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                renderer(request.copy(width = width, height = height)).use { it.draw(scene, request.time, readback = bitmap) }
                java.io.ByteArrayOutputStream().use { bytes ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                    bytes.toByteArray()
                }
            } finally { bitmap.recycle() }
        }.getOrNull()
    }

    private fun renderer(request: ExportRequest) = SceneRenderer(store,
        NativeGpu(request.width, request.height, null), request.width, request.height, true)

    private fun pngSequence(scene: Scene, request: ExportRequest, output: File,
                            progress: (ExportProgress) -> Unit, cancel: () -> Unit) {
        val count = request.fps.frameCount(scene.durationUs)
        require(count <= 3_600) { "PNG sequences are capped at 3,600 frames" }
        val bmp = Bitmap.createBitmap(request.width, request.height, Bitmap.Config.ARGB_8888)
        try {
            renderer(request).use { render ->
                ZipOutputStream(output.outputStream().buffered()).use { zip ->
                    for (frame in 0L..<count) {
                        cancel()
                        if (frame % 16L == 0L) require(temp.usableSpace > 8 * 1024 * 1024) { "Storage filled while exporting" }
                        render.draw(scene, request.fps.time(frame), readback = bmp)
                        zip.putNextEntry(ZipEntry("frame-${frame.toString().padStart(5, '0')}.png"))
                        check(bmp.compress(Bitmap.CompressFormat.PNG, 100, zip))
                        zip.closeEntry()
                        progress(ExportProgress("Rendering PNG sequence", (frame + 1) * .95f / count))
                    }
                }
            }
        } finally { bmp.recycle() }
    }

    private fun video(scene: Scene, request: ExportRequest, output: File,
                      progress: (ExportProgress) -> Unit, cancel: () -> Unit) {
        require(request.width % 2 == 0 && request.height % 2 == 0) { "Video dimensions must be even" }
        val mime = if (request.format == ExportFormat.HEVC) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val fps = request.fps.numerator.toDouble() / request.fps.denominator
        val baseProfile = MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
        val constrainedProfile = MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline
        val (codecName, format) = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstNotNullOfOrNull { info ->
            if (!info.isEncoder || info.supportedTypes.none { it.equals(mime, true) }) return@firstNotNullOfOrNull null
            runCatching {
                val caps = info.getCapabilitiesForType(mime)
                val video = requireNotNull(caps.videoCapabilities)
                val profileLevel = if (request.format == ExportFormat.MP4) {
                    caps.profileLevels.filter { it.profile == baseProfile }.maxByOrNull { it.level }
                        ?: caps.profileLevels.filter { it.profile == constrainedProfile }.maxByOrNull { it.level }
                        ?: return@firstNotNullOfOrNull null
                } else null
                val candidate = MediaFormat.createVideoFormat(mime, request.width, request.height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, request.bitrate)
                    setFloat(MediaFormat.KEY_FRAME_RATE, fps.toFloat())
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    if (android.os.Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                    if (profileLevel != null) {
                        // Legacy OMX encoders reject explicit AVC profiles without a paired level.
                        setInteger(MediaFormat.KEY_PROFILE, profileLevel.profile)
                        setInteger(MediaFormat.KEY_LEVEL, profileLevel.level)
                    }
                }
                if (caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface) &&
                    video.areSizeAndRateSupported(request.width, request.height, fps) &&
                    video.bitrateRange.contains(request.bitrate) && caps.isFormatSupported(candidate)) info.name to candidate
                else null
            }.getOrNull()
        } ?: error("No encoder supports ${request.width}×${request.height} at $fps fps and this bitrate")
        val estimate = request.bitrate.toLong() * scene.durationUs / 8_000_000L
        require(temp.usableSpace > estimate * 2 + 16L * 1024 * 1024) { "Insufficient storage for video and muxing" }
        progress(ExportProgress("Preparing media", 0f))
        val mixer = AudioMixer(store, scene, cancel)
        val staging = if (mixer.hasAudio) File.createTempFile("video-", ".mp4", temp) else output
        try {
            val count = request.fps.frameCount(scene.durationUs)
            val codec = MediaCodec.createByCodecName(codecName)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val surface = codec.createInputSurface()
                try {
                    codec.start()
                    EncoderSink(codec, staging).use { sink ->
                        val frameScene = scene.copy(background = scene.background or 0xFF000000.toInt())
                        SceneRenderer(store, NativeGpu(request.width, request.height, surface, encoder = true),
                            request.width, request.height, true).use { render ->
                            for (frame in 0L..<count) {
                                cancel()
                                sink.drain(false, cancel)
                                val time = request.fps.time(frame)
                                render.draw(frameScene, time, time * 1000)
                                sink.drain(false, cancel)
                                progress(ExportProgress("Rendering and encoding", (frame + 1) * .79f / count))
                            }
                            codec.signalEndOfInputStream()
                            sink.drain(true, cancel)
                        }
                        check(sink.samples == count) { "Video encoder wrote ${sink.samples} of $count frames" }
                    }
                } finally { surface.release() }
            } finally { codec.release() }

            if (mixer.hasAudio) {
                val audio = File.createTempFile("audio-", ".m4a", temp)
                try {
                    encodeAudio(mixer, scene.durationUs, audio, progress, cancel)
                    progress(ExportProgress("Muxing", .95f))
                    mux(staging, audio, output, cancel)
                } finally { audio.delete() }
            }
            progress(ExportProgress("Validating", .98f))
            verifyVideo(output, request.width, request.height, count, mixer.hasAudio, cancel)
        } finally {
            if (staging != output) staging.delete()
        }
    }

    private fun wav(scene: Scene, output: File, progress: (ExportProgress) -> Unit, cancel: () -> Unit) {
        val mixer = AudioMixer(store, scene, cancel)
        require(mixer.hasAudio) { "The project has no audible tracks" }
        val frames = (scene.durationUs * MIX_RATE + 999_999) / 1_000_000
        val bytes = (frames * 4).toInt()
        require(temp.usableSpace > bytes + 1_048_576) { "Insufficient storage for WAV" }
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()).putInt(bytes + 36).put("WAVEfmt ".toByteArray()).putInt(16)
        header.putShort(1).putShort(2).putInt(MIX_RATE).putInt(MIX_RATE * 4).putShort(4).putShort(16)
        header.put("data".toByteArray()).putInt(bytes)
        output.outputStream().buffered().use { stream ->
            stream.write(header.array())
            var frame = 0L
            while (frame < frames) {
                cancel()
                val count = minOf(2048, frames - frame).toInt()
                val data = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN)
                data.asShortBuffer().put(mixer.mix(frame, count))
                stream.write(data.array())
                frame += count
                progress(ExportProgress("Mixing WAV", frame * .98f / frames))
            }
        }
    }
}

private class EncoderSink(private val codec: MediaCodec, path: File) : AutoCloseable {
    private val muxer = MediaMuxer(path.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var lastPts = -1L
    var samples: Long = 0
        private set

    fun drain(untilEnd: Boolean, cancel: () -> Unit) {
        var lastProgress = System.nanoTime()
        while (true) {
            cancel()
            check(System.nanoTime() - lastProgress < 12_000_000_000L) { "Encoder did not finish in time" }
            val index = codec.dequeueOutputBuffer(info, if (untilEnd) 10_000 else 0)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (untilEnd) continue
                return
            }
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                check(track == -1)
                track = muxer.addTrack(codec.outputFormat)
                muxer.start()
            }
            if (index < 0) continue
            try {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    check(track >= 0 && info.presentationTimeUs > lastPts) { "Invalid encoder track or timestamp" }
                    val buffer = requireNotNull(codec.getOutputBuffer(index))
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    muxer.writeSampleData(track, buffer, info)
                    lastPts = info.presentationTimeUs
                    samples++
                }
            } finally { codec.releaseOutputBuffer(index, false) }
            lastProgress = System.nanoTime()
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    override fun close() {
        try { if (track >= 0 && samples > 0) muxer.stop() } finally { muxer.release() }
    }
}

private fun encodeAudio(mixer: AudioMixer, duration: Long, output: File,
                        progress: (ExportProgress) -> Unit, cancel: () -> Unit) {
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, MIX_RATE, 2).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
    }
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    try {
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        EncoderSink(codec, output).use { sink ->
            val total = (duration * MIX_RATE + 999_999) / 1_000_000
            var frame = 0L
            var lastProgress = System.nanoTime()
            while (true) {
                cancel()
                check(System.nanoTime() - lastProgress < 12_000_000_000L) { "AAC encoder input stalled" }
                sink.drain(false, cancel)
                val index = codec.dequeueInputBuffer(10_000)
                if (index < 0) continue
                val pts = frame * 1_000_000L / MIX_RATE
                if (frame == total) {
                    codec.queueInputBuffer(index, 0, 0, pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                val buf = requireNotNull(codec.getInputBuffer(index)).apply { clear(); order(ByteOrder.LITTLE_ENDIAN) }
                val count = minOf(1024, total - frame, (buf.remaining() / 4).toLong()).toInt()
                check(count > 0)
                buf.asShortBuffer().put(mixer.mix(frame, count))
                codec.queueInputBuffer(index, 0, count * 4, pts, 0)
                frame += count
                lastProgress = System.nanoTime()
                progress(ExportProgress("Mixing and encoding audio", .80f + .14f * frame / total))
            }
            sink.drain(true, cancel)
            check(sink.samples > 0)
        }
    } finally { codec.release() }
}

private fun mux(video: File, audio: File, output: File, cancel: () -> Unit) {
    val inputs = listOf(MediaExtractor(), MediaExtractor())
    val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var started = false
    try {
        val tracks = inputs.zip(listOf(video, audio)).map { (extractor, file) ->
            extractor.setDataSource(file.path)
            check(extractor.trackCount == 1)
            extractor.selectTrack(0)
            muxer.addTrack(extractor.getTrackFormat(0))
        }
        muxer.start()
        started = true
        val buffer = ByteBuffer.allocateDirect(8 * 1024 * 1024)
        val info = MediaCodec.BufferInfo()
        while (true) {
            cancel()
            val index = inputs.indices.filter { inputs[it].sampleTime >= 0 }.minByOrNull { inputs[it].sampleTime } ?: break
            val src = inputs[index]
            buffer.clear()
            val size = src.readSampleData(buffer, 0)
            check(size in 0..buffer.capacity()) { "Encoded sample exceeds mux buffer" }
            info.set(0, size, src.sampleTime,
                if (src.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            buffer.position(0)
            buffer.limit(size)
            muxer.writeSampleData(tracks[index], buffer, info)
            src.advance()
        }
    } finally {
        try { if (started) muxer.stop() } finally {
            muxer.release()
            inputs.forEach(MediaExtractor::release)
        }
    }
}

private fun verifyVideo(file: File, width: Int, height: Int, frames: Long, audio: Boolean, cancel: () -> Unit) {
    val reader = MediaExtractor()
    try {
        reader.setDataSource(file.path)
        var videoTrack = -1
        var audioTrack = -1
        for (index in 0 until reader.trackCount) {
            val track = reader.getTrackFormat(index)
            val mime = track.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("video/")) {
                check(track.getInteger(MediaFormat.KEY_WIDTH) == width && track.getInteger(MediaFormat.KEY_HEIGHT) == height)
                videoTrack = index
            }
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) audioTrack = index
        }
        check(videoTrack >= 0 && (!audio || audioTrack >= 0)) { "MP4 track validation failed" }
        reader.selectTrack(videoTrack)
        var last = -1L
        var count = 0L
        while (reader.sampleTime >= 0) {
            cancel()
            check(reader.sampleTime > last)
            last = reader.sampleTime
            count++
            reader.advance()
        }
        check(count == frames) { "MP4 has $count video frames; expected $frames" }
    } finally { reader.release() }
}

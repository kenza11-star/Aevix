package com.aevix.editor

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder
import kotlin.math.roundToInt

const val MIX_RATE = 48_000
private const val MAX_PCM_BYTES = 16 * 1024 * 1024
private const val INPUT_WAIT_US = 10_000L

private data class Pcm(val samples: ShortArray, val rate: Int, val channels: Int) {
    val frames get() = samples.size / channels

    fun sample(timeUs: Long, channel: Int): Float {
        val index = timeUs * rate / 1_000_000.0
        val frame = index.toInt()
        if (frame !in 0..<frames) return 0f
        val localChannel = if (channels == 1) 0 else channel
        val a = samples[frame * channels + localChannel]
        val b = samples[minOf(frame + 1, frames - 1) * channels + localChannel]
        return a + (b - a) * (index - frame).toFloat()
    }
}

class AudioMixer(store: ProjectStore, scene: Scene, cancel: () -> Unit = {}) {
    private data class Input(val layer: Layer, val pcm: Pcm, val durationUs: Long)
    private val inputs: List<Input>

    init {
        val decoded = mutableMapOf<String, Pcm>()
        var size = 0
        inputs = scene.layers.mapNotNull { layer ->
            cancel()
            if (!layer.visible || layer.muted || layer.kind !in setOf(Kind.VIDEO, Kind.AUDIO)) return@mapNotNull null
            val file = store.assetFile(requireNotNull(layer.asset) { "Relink ${layer.name}" })
            val info = probeMedia(file)
            if (!info.audio) return@mapNotNull null
            val pcm = decoded[layer.asset] ?: decodePcm(file, MAX_PCM_BYTES - size, cancel).also {
                size += it.samples.size * 2
                decoded[layer.asset] = it
            }
            Input(layer, pcm, info.durationUs)
        }
    }
    val hasAudio get() = inputs.isNotEmpty()

    fun mix(firstFrame: Long, count: Int): ShortArray {
        val result = ShortArray(count * 2)
        for (i in 0 until count) {
            val time = (firstFrame + i) * 1_000_000 / MIX_RATE
            var left = 0f
            var right = 0f
            for ((layer, pcm, duration) in inputs) {
                if (time !in layer.inUs..<layer.outUs || layer.freeze) continue
                val local = layer.mediaOffsetUs + ((time - layer.inUs) * layer.speed.toDouble()).toLong()
                if (local >= duration) continue
                val sourceTime = if (layer.reverse) duration - 1 - local else local
                val gain = layer.sample("gain", time).coerceIn(0f, 4f) *
                    envelope(time, layer.inUs, layer.outUs, layer.fadeInUs, layer.fadeOutUs)
                val pan = layer.sample("pan", time).coerceIn(-1f, 1f)
                left += pcm.sample(sourceTime, 0) * gain * (1f - pan.coerceAtLeast(0f))
                right += pcm.sample(sourceTime, 1) * gain * (1f + pan.coerceAtMost(0f))
            }
            result[i * 2] = left.coerceIn(-32768f, 32767f).roundToInt().toShort()
            result[i * 2 + 1] = right.coerceIn(-32768f, 32767f).roundToInt().toShort()
        }
        return result
    }
}

internal fun envelope(t: Long, start: Long, end: Long, fadeIn: Long, fadeOut: Long): Float {
    val a = if (fadeIn == 0L) 1f else ((t - start).toFloat() / fadeIn).coerceIn(0f, 1f)
    val b = if (fadeOut == 0L) 1f else ((end - t).toFloat() / fadeOut).coerceIn(0f, 1f)
    return a * b
}

private fun decodePcm(file: File, budget: Int, cancel: () -> Unit): Pcm {
    require(budget > 0) { "Audio source memory budget exceeded" }
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    try {
        extractor.setDataSource(file.path)
        val index = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
        } ?: error("No audio track")
        val format = extractor.getTrackFormat(index)
        extractor.selectTrack(index)
        val codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME))).also { decoder = it }
        codec.configure(format, null, null, 0)
        codec.start()
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val info = MediaCodec.BufferInfo()
        var signalEnd = false
        val chunks = ArrayList<ShortArray>()
        var sampleCount = 0
        var lastProgress = System.nanoTime()
        while (true) {
            cancel()
            require(System.nanoTime() - lastProgress < 12_000_000_000L) { "Audio decoder stopped responding" }
            if (!signalEnd) {
                val i = codec.dequeueInputBuffer(INPUT_WAIT_US)
                if (i >= 0) {
                    val buffer = requireNotNull(codec.getInputBuffer(i))
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        signalEnd = true
                    } else {
                        codec.queueInputBuffer(i, 0, sampleSize, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                    lastProgress = System.nanoTime()
                }
            }
            val o = codec.dequeueOutputBuffer(info, INPUT_WAIT_US)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val output = codec.outputFormat
                rate = output.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = output.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                require(channels in 1..2 && rate in 8_000..192_000) { "Only mono/stereo PCM can be mixed" }
                require(!output.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
                    output.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT) { "Unsupported decoder PCM format" }
            }
            if (o < 0) continue
            try {
                if (info.size > 0) {
                    require(info.size % (2 * channels) == 0 && info.size <= budget - sampleCount * 2) {
                        "Audio source exceeds the decoded PCM budget"
                    }
                    val view = requireNotNull(codec.getOutputBuffer(o)).duplicate().order(ByteOrder.LITTLE_ENDIAN)
                    view.position(info.offset)
                    view.limit(info.offset + info.size)
                    val values = ShortArray(info.size / 2)
                    view.asShortBuffer().get(values)
                    chunks += values
                    sampleCount += values.size
                }
            } finally { codec.releaseOutputBuffer(o, false) }
            lastProgress = System.nanoTime()
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        val samples = ShortArray(sampleCount)
        var offset = 0
        chunks.forEach { it.copyInto(samples, offset); offset += it.size }
        return Pcm(samples, rate, channels)
    } finally {
        decoder?.release()
        extractor.release()
    }
}

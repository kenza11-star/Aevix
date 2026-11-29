package com.aevix.editor

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class PreviewAudioClock {
    @Volatile private var track: AudioTrack? = null
    @Volatile private var origin: Long = 0
    @Volatile var settled = false
        private set
    fun attach(audio: AudioTrack, initial: Long) { origin = initial; track = audio; settled = true }
    fun reset() { track = null; settled = true }
    fun time(): Long? = track?.let { runCatching { origin + (it.playbackHeadPosition.toLong() and 0xffffffffL) * 1_000_000 / MIX_RATE }.getOrNull() }
}

suspend fun playAudio(context: Context, store: ProjectStore, scene: Scene, initial: Long, clock: PreviewAudioClock) {
    val coroutine = currentCoroutineContext()
    val mixer = AudioMixer(store, scene) { coroutine.ensureActive() }
    if (!mixer.hasAudio) return
    val audioManager = context.getSystemService(AudioManager::class.java)
    val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setSampleRate(MIX_RATE).build()
    val focusLost = AtomicBoolean()
    val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes).setOnAudioFocusChangeListener { if (it < 0) focusLost.set(true) }.build()
    if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) error("Audio focus is unavailable")
    try {
        val minimum = AudioTrack.getMinBufferSize(MIX_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        require(minimum > 0) { "Preview audio format unsupported" }
        val audio = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(minimum * 2, 8192)).build()
        try {
            check(audio.state == AudioTrack.STATE_INITIALIZED)
            var frame = initial * MIX_RATE / 1_000_000
            val end = (scene.durationUs * MIX_RATE + 999_999) / 1_000_000
            audio.play()
            clock.attach(audio, initial)
            while (frame < end) {
                coroutine.ensureActive()
                if (focusLost.get()) error("Playback paused for audio focus")
                val count = minOf(end - frame, 1024).toInt()
                val buffer = mixer.mix(frame, count)
                val wrote = audio.write(buffer, 0, buffer.size, AudioTrack.WRITE_BLOCKING)
                check(wrote > 0 && wrote % 2 == 0) { "Preview audio write failed ($wrote)" }
                frame += wrote / 2
            }
            while ((clock.time() ?: 0) < scene.durationUs - 1_000) {
                coroutine.ensureActive()
                if (focusLost.get()) error("Playback paused for audio focus")
                kotlinx.coroutines.delay(12)
            }
        } finally {
            clock.reset()
            runCatching { audio.pause() }
            audio.release()
        }
    } finally { audioManager.abandonAudioFocusRequest(focus) }
}

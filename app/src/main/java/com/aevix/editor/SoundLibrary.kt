package com.aevix.editor

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

enum class SoundVoice { CHIME, SWEEP, IMPACT, TEXTURE }
data class SoundEffect(val id: String, val title: String, val voice: SoundVoice, val milliseconds: Int,
                       val pitch: Double, val endpoint: Double, val decay: Double)

val sounds = listOf(
    SoundEffect("ui-tick", "UI tick", SoundVoice.CHIME, 95, 1175.0, 1568.0, 30.0),
    SoundEffect("ui-confirm", "Confirm", SoundVoice.CHIME, 350, 659.0, 1047.0, 10.0),
    SoundEffect("ui-dismiss", "Dismiss", SoundVoice.CHIME, 245, 783.0, 392.0, 16.0),
    SoundEffect("glass-rim", "Glass rim", SoundVoice.CHIME, 780, 902.0, 1327.0, 6.2),
    SoundEffect("bell", "Soft bell", SoundVoice.CHIME, 1480, 523.0, 784.0, 3.1),
    SoundEffect("air-rise", "Air rise", SoundVoice.SWEEP, 780, 175.0, 1320.0, 1.3),
    SoundEffect("air-fall", "Air fall", SoundVoice.SWEEP, 700, 1360.0, 155.0, 1.7),
    SoundEffect("quick-whoosh", "Quick whoosh", SoundVoice.SWEEP, 230, 195.0, 510.0, 3.4),
    SoundEffect("slow-pass", "Slow pass", SoundVoice.SWEEP, 1400, 290.0, 455.0, .6),
    SoundEffect("sub-hit", "Sub hit", SoundVoice.IMPACT, 610, 132.0, 39.0, 7.5),
    SoundEffect("tap", "Wood tap", SoundVoice.IMPACT, 170, 515.0, 310.0, 22.0),
    SoundEffect("snap", "Bright snap", SoundVoice.IMPACT, 225, 1280.0, 540.0, 23.0),
    SoundEffect("metal-hit", "Metal hit", SoundVoice.IMPACT, 890, 834.0, 280.0, 4.8),
    SoundEffect("light-rain", "Light rain", SoundVoice.TEXTURE, 2100, 155.0, 515.0, 2.5),
    SoundEffect("low-wind", "Low wind", SoundVoice.TEXTURE, 2400, 43.0, 115.0, .8),
)

fun synthesize(sound: SoundEffect): ByteArray {
    val frames = sound.milliseconds * MIX_RATE / 1000
    val data = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
    data.put("RIFF".toByteArray()).putInt(36 + frames * 2).put("WAVEfmt ".toByteArray()).putInt(16)
    data.putShort(1).putShort(1).putInt(MIX_RATE).putInt(MIX_RATE * 2).putShort(2).putShort(16)
    data.put("data".toByteArray()).putInt(frames * 2)
    val random = java.util.Random(sound.id.hashCode().toLong())
    var filtered = 0.0
    var phase = 0.0
    repeat(frames) { index ->
        val t = index.toDouble() / MIX_RATE
        val progress = index.toDouble() / frames
        val release = ((1.0 - progress) * 12).coerceIn(0.0, 1.0)
        val attack = (t * 330).coerceIn(0.0, 1.0)
        val pitch = sound.pitch + (sound.endpoint - sound.pitch) * when (sound.voice) {
            SoundVoice.IMPACT -> 1 - exp(-t * 40)
            SoundVoice.CHIME -> 0.0
            else -> progress
        }
        phase += 2 * PI * pitch / MIX_RATE
        val noise = random.nextDouble() * 2 - 1
        filtered = .94 * filtered + .06 * noise
        val amplitude = when (sound.voice) {
            SoundVoice.CHIME -> (.54 * sin(phase) + .23 * sin(2 * PI * sound.endpoint * t) +
                .07 * sin(phase * 2.76)) * exp(-t * sound.decay)
            SoundVoice.SWEEP -> sin(progress * PI) * (filtered * 2.1 + .14 * sin(phase)) * exp(-t * sound.decay)
            SoundVoice.IMPACT -> (.73 * sin(phase) + .18 * sin(phase * 2.25) + .11 * noise) * exp(-t * sound.decay)
            SoundVoice.TEXTURE -> (filtered + .05 * sin(phase)) * sin(progress * PI) *
                (.62 + .38 * sin(2 * PI * t * sound.decay))
        }
        data.putShort((amplitude * attack * release * 28_000.0).toInt().coerceIn(-32768, 32767).toShort())
    }
    return data.array()
}

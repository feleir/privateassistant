package dev.privateassistant.app.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import dev.privateassistant.app.voice.pipeline.CuedTake
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The sounds of a hands-free recording session ([CuedRecorder]): a soft [tick] for each second of the countdown and a
 * distinct [cue] before each take, two rising notes. Played through their own short AudioTrack, not ToneGenerator,
 * because the cue must say when it ended: the take's window opens only after that ([CuedTake]), so the tone is never in
 * a take. The end is when the last sample reaches the speaker (AudioTrack's timestamp), not when it was handed over.
 * On the assistant's usage, at the volume its voice and chimes have.
 */
class CueTones {
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    private val tickSound by lazy { notes(listOf(880.0 to 45), level = 0.12f) }
    private val cueSound by lazy { notes(listOf(660.0 to 90, 990.0 to 110), level = 0.45f) }

    suspend fun tick() {
        play(tickSound)
    }

    suspend fun cue(): CuedTake.Cue = play(cueSound)

    private suspend fun play(pcm: FloatArray): CuedTake.Cue = withContext(Dispatchers.Default) {
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 4)
                .build()
        }.getOrNull()
        val startsAt = System.nanoTime()
        // Without a track there is no tone to keep out: the window may open after the time the tone would have taken.
        if (track == null) return@withContext CuedTake.Cue(startsAt, startsAt + pcm.size * NS_PER_FRAME)
        try {
            track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
            track.play()
            val stamp = AudioTimestamp()
            var presentedEnd: Long? = null
            val deadline = startsAt + pcm.size * NS_PER_FRAME + MAX_WAIT_NS
            while (track.playbackHeadPosition < pcm.size && System.nanoTime() < deadline) {
                // A frame and when it reached the speaker: the last one reaches it that much later.
                if (track.getTimestamp(stamp) && stamp.framePosition > 0) presentedEnd = stamp.nanoTime + (pcm.size - stamp.framePosition) * NS_PER_FRAME
                delay(10)
            }
            val now = System.nanoTime()
            CuedTake.Cue(startsAt, maxOf(presentedEnd ?: (now + OUTPUT_LATENCY_NS), now))
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    private companion object {
        const val RATE = 48_000
        const val NS_PER_FRAME = 1_000_000_000L / RATE

        /** When the track gives no timestamp: a typical output delay, to be on the safe side of the guard. */
        const val OUTPUT_LATENCY_NS = 100_000_000L
        const val MAX_WAIT_NS = 1_000_000_000L

        /** Sine notes ([Hz] to ms) one after the other, each faded in and out so it does not click. */
        fun notes(parts: List<Pair<Double, Int>>, level: Float): FloatArray {
            val out = ArrayList<Float>()
            for ((hz, ms) in parts) {
                val n = RATE * ms / 1000
                val fade = minOf(n / 4, RATE * 8 / 1000)
                for (i in 0 until n) {
                    val edge = when {
                        i < fade -> 0.5 - 0.5 * cos(PI * i / fade)
                        i >= n - fade -> 0.5 - 0.5 * cos(PI * (n - 1 - i) / fade)
                        else -> 1.0
                    }
                    out += (level * edge * sin(2 * PI * hz * i / RATE)).toFloat()
                }
            }
            return out.toFloatArray()
        }
    }
}

package dev.privateassistant.app.voice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

const val SAMPLE_RATE = 16000

/** Always-on wake phrase detector. Tiny (3 M parameters) so it can run continuously. */
class WakeDetector(modelDir: File, keywordsFile: File, threshold: Float) {
    private val spotter = KeywordSpotter(
        config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = File(modelDir, "encoder-epoch-12-avg-2-chunk-16-left-64.onnx").path,
                    decoder = File(modelDir, "decoder-epoch-12-avg-2-chunk-16-left-64.onnx").path,
                    joiner = File(modelDir, "joiner-epoch-12-avg-2-chunk-16-left-64.onnx").path,
                ),
                tokens = File(modelDir, "tokens.txt").path,
                modelType = "zipformer2",
                numThreads = 1,
            ),
            keywordsFile = keywordsFile.path,
            // Measured with the bundled models: the library's default boost of 1.5 misses short phrases
            // such as "hey home"; 1.0 detects them without firing on ordinary speech.
            keywordsScore = 1.0f,
            keywordsThreshold = threshold,
        ),
    )
    private var stream: OnlineStream = spotter.createStream()

    /** Feeds audio; returns true when the wake phrase was heard. */
    fun accept(samples: FloatArray): Boolean {
        stream.acceptWaveform(samples, SAMPLE_RATE)
        var detected = false
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            if (spotter.getResult(stream).keyword.isNotEmpty()) {
                spotter.reset(stream)
                detected = true
            }
        }
        return detected
    }

    fun reset() {
        stream.release()
        stream = spotter.createStream()
    }

    fun release() {
        stream.release()
        spotter.release()
    }
}

/** Finds the end of the user's sentence so recognition starts as soon as they stop talking. */
class UtteranceDetector(vadModel: File) {
    private val vad = Vad(
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = vadModel.path,
                threshold = 0.5f,
                minSilenceDuration = 0.7f,
                // Short enough that one-word commands such as "pause" count as speech.
                minSpeechDuration = 0.15f,
                windowSize = 512,
                maxSpeechDuration = 15f,
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
        ),
    )

    val speaking: Boolean get() = vad.isSpeechDetected()

    // Everything heard since listening began. Voice detection reports where speech was, but trims it
    // so tightly that first consonants are lost ("Turn off" was recognised as "Run off"), so the
    // utterance handed on is cut from this recording with a little room either side.
    private var heard = FloatArray(SAMPLE_RATE * 4)
    private var heardSize = 0

    /** Feeds audio; returns the finished utterance once the speaker has paused, else null. */
    fun accept(samples: FloatArray): FloatArray? {
        if (heardSize + samples.size > heard.size) heard = heard.copyOf(maxOf(heard.size * 2, heardSize + samples.size))
        samples.copyInto(heard, heardSize)
        heardSize += samples.size
        vad.acceptWaveform(samples)
        return take()
    }

    /** Ends the utterance now, e.g. on timeout. */
    fun finish(): FloatArray? {
        vad.flush()
        return take()
    }

    private fun take(): FloatArray? {
        if (vad.empty()) return null
        var from = Int.MAX_VALUE
        var to = 0
        while (!vad.empty()) {
            val segment = vad.front()
            from = minOf(from, segment.start.toInt())
            to = maxOf(to, segment.start.toInt() + segment.samples.size)
            vad.pop()
        }
        return widen(heard, heardSize, from, to)
    }

    fun reset() {
        vad.reset()
        heardSize = 0
    }

    fun release() = vad.release()

    companion object {
        private const val LEAD_IN = SAMPLE_RATE * 3 / 10
        private const val TAIL = SAMPLE_RATE * 2 / 10

        /** The detected span plus 0.3 s before and 0.2 s after, taken from the full recording. */
        fun widen(recording: FloatArray, size: Int, from: Int, to: Int): FloatArray {
            val start = (from - LEAD_IN).coerceIn(0, size)
            val end = (to + TAIL).coerceIn(start, size)
            return recording.copyOfRange(start, end)
        }
    }
}

class Transcriber(modelDir: File, threads: Int = 4) {
    private val recognizer = OfflineRecognizer(
        config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                moonshine = OfflineMoonshineModelConfig(
                    preprocessor = File(modelDir, "preprocess.onnx").path,
                    encoder = File(modelDir, "encode.int8.onnx").path,
                    uncachedDecoder = File(modelDir, "uncached_decode.int8.onnx").path,
                    cachedDecoder = File(modelDir, "cached_decode.int8.onnx").path,
                ),
                tokens = File(modelDir, "tokens.txt").path,
                numThreads = threads,
            ),
        ),
    )

    fun transcribe(samples: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            // Voice detection trims tightly, and the recogniser mishears words that start or end abruptly
            // ("What's" became "Quots" in testing). Half a second of silence either side fixes that.
            val pad = SAMPLE_RATE / 2
            val padded = FloatArray(samples.size + 2 * pad)
            samples.copyInto(padded, pad)
            stream.acceptWaveform(padded, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    fun release() = recognizer.release()
}

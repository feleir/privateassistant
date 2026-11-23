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
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = 15f,
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
        ),
    )

    val speaking: Boolean get() = vad.isSpeechDetected()

    /** Feeds audio; returns the finished utterance once the speaker has paused, else null. */
    fun accept(samples: FloatArray): FloatArray? {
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
        var all = FloatArray(0)
        while (!vad.empty()) {
            all += vad.front().samples
            vad.pop()
        }
        return all
    }

    fun reset() = vad.reset()

    fun release() = vad.release()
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
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    fun release() = recognizer.release()
}

package dev.privateassistant.app.voice.wake

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import java.io.File
import java.util.Locale

/**
 * The bundled wake-word model used two ways for teaching: as a small recogniser (the same encoder, decoder and
 * joiner, decoded greedily and by beam search) to hear how this user's takes come out in its pieces, and as the
 * keyword spotter the app listens with, one stream per spelling and bar, to score them. Separate instances from
 * the always-on detector's, released by [release]; about 20 MB while teaching runs.
 */
class SherpaWakeModel(private val modelDir: File, scratch: File) : WakeModel {
    private fun model() = OnlineModelConfig(
        transducer = OnlineTransducerModelConfig(
            encoder = File(modelDir, "encoder-epoch-12-avg-2-chunk-16-left-64.onnx").path,
            decoder = File(modelDir, "decoder-epoch-12-avg-2-chunk-16-left-64.onnx").path,
            joiner = File(modelDir, "joiner-epoch-12-avg-2-chunk-16-left-64.onnx").path,
        ),
        tokens = File(modelDir, "tokens.txt").path,
        modelType = "zipformer2",
        numThreads = 2,
    )

    private val features = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80)
    private val greedy = OnlineRecognizer(config = OnlineRecognizerConfig(featConfig = features, modelConfig = model(), decodingMethod = "greedy_search"))
    private val beam = OnlineRecognizer(config = OnlineRecognizerConfig(featConfig = features, modelConfig = model(), decodingMethod = "modified_beam_search", maxActivePaths = 4))

    private val spotter: KeywordSpotter = run {
        // The spotter needs a keyword file; this line can never fire (no probability is above 1) and shares no
        // first piece with a wake phrase, so it does not change the search for the spelling under test.
        scratch.mkdirs()
        val never = File(scratch, "never.txt").apply { writeText("▁QUESTION ▁QUESTION ▁QUESTION #1.01 @never\n") }
        KeywordSpotter(
            config = KeywordSpotterConfig(
                featConfig = features,
                modelConfig = model(),
                keywordsFile = never.path,
                // As the detector (WakeDetector), so scores here mean the same there.
                keywordsScore = 1.0f,
                keywordsThreshold = 0.25f,
                maxActivePaths = WakeKeywords.BEAM,
            ),
        )
    }

    override fun heard(audio: FloatArray): List<String> = listOf(greedy, beam).map { r ->
        val s = r.createStream()
        try {
            s.acceptWaveform(audio, SAMPLE_RATE)
            // Trailing silence flushes the streaming encoder's look-ahead.
            s.acceptWaveform(FloatArray(TAIL), SAMPLE_RATE)
            s.inputFinished()
            while (r.isReady(s)) r.decode(s)
            WakeVariants.fromRecognised(r.getResult(s).tokens)
        } finally {
            s.release()
        }
    }

    override fun fires(audio: FloatArray, tokens: String, threshold: Float): Boolean {
        val s = spotter.createStream("$tokens #${String.format(Locale.ROOT, "%.4f", threshold)} @wake")
        try {
            // In the microphone's 100 ms pieces, as the detector is fed, after 2 s of silence, as the detector hears a phrase
            // said in a quiet kitchen. The speech then starts 2.0-2.5 s into the stream, clear of the spotter's blind slots
            // (1.4-1.6 s and 3.0-3.2 s after silence, docs/WAKE-WORD.md).
            val padded = FloatArray(LEAD) + audio + FloatArray(TAIL)
            var i = 0
            while (i < padded.size) {
                s.acceptWaveform(padded.copyOfRange(i, minOf(i + SAMPLE_RATE / 10, padded.size)), SAMPLE_RATE)
                i += SAMPLE_RATE / 10
                while (spotter.isReady(s)) {
                    spotter.decode(s)
                    if (spotter.getResult(s).keyword.isNotEmpty()) return true
                }
            }
            return false
        } finally {
            s.release()
        }
    }

    fun release() {
        runCatching { greedy.release() }
        runCatching { beam.release() }
        runCatching { spotter.release() }
    }

    private companion object {
        const val TAIL = SAMPLE_RATE * 6 / 10
        const val LEAD = SAMPLE_RATE * 2
    }
}

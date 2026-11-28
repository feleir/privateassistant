package dev.privateassistant.app.voice

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dev.privateassistant.app.models.OfflineRecogniser
import dev.privateassistant.app.models.RecogniserFamily
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.core.WakePhraseTokenizer
import dev.privateassistant.app.voice.pipeline.SpeechSegmenter
import dev.privateassistant.app.voice.pipeline.WakeHit
import dev.privateassistant.app.voice.pipeline.WakeSpotter
import dev.privateassistant.app.voice.wake.WakeKeywords
import java.io.File

/**
 * Always-on wake phrase detector. Tiny (3 M parameters) so it can run continuously. [beam] is the keyword search's
 * width (max active paths): WakeKeywords.BEAM for listening, measured on an accented speaker's takes in
 * docs/WAKE-WORD.md (4, the library's default, lost the phrase's path for half of them; 16 costs no more CPU).
 */
class WakeDetector(modelDir: File, keywordsFile: File, threshold: Float, beam: Int = WakeKeywords.BEAM) : WakeSpotter {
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
            maxActivePaths = beam,
        ),
    )
    private var stream: OnlineStream = spotter.createStream()

    // Samples fed to the current stream; the detector's timestamps count from the stream's start.
    private var fed = 0L

    /** Feeds audio; returns where the wake phrase was when it has just been heard, else null. */
    override fun accept(samples: FloatArray): WakeHit? {
        stream.acceptWaveform(samples, SAMPLE_RATE)
        fed += samples.size
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val result = spotter.getResult(stream)
            if (result.keyword.isEmpty()) continue
            val times = result.timestamps
            val hit = if (times.isNotEmpty()) {
                WakeHit(startAgo = ago(times.first()), endAgo = ago(times.last()))
            } else {
                // No timing reported: assume a phrase of about a second that has just ended.
                WakeHit(startAgo = SAMPLE_RATE * 3 / 2, endAgo = SAMPLE_RATE / 2)
            }
            // A fresh stream, rather than resetting this one, keeps the timestamps counted from zero.
            reset()
            return hit
        }
        return null
    }

    private fun ago(seconds: Float): Int = (fed - (seconds * SAMPLE_RATE).toLong()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    override fun reset() {
        stream.release()
        stream = spotter.createStream()
        fed = 0
    }

    /**
     * A second look (WakeCatchUp): [audio] alone through a fresh stream of the same spotter, in the microphone's 100 ms
     * pieces, with 0.6 s of silence after it to flush the encoder. Where the phrase is, counted back from the end of
     * [audio], else null. The always-on stream is not touched.
     */
    fun check(audio: FloatArray): WakeHit? {
        val s = spotter.createStream()
        try {
            val padded = audio + FloatArray(SAMPLE_RATE * 6 / 10)
            var i = 0
            while (i < padded.size) {
                s.acceptWaveform(padded.copyOfRange(i, minOf(i + SAMPLE_RATE / 10, padded.size)), SAMPLE_RATE)
                i += SAMPLE_RATE / 10
                while (spotter.isReady(s)) {
                    spotter.decode(s)
                    val result = spotter.getResult(s)
                    if (result.keyword.isEmpty()) continue
                    val times = result.timestamps
                    fun back(seconds: Float) = (audio.size - (seconds * SAMPLE_RATE).toInt()).coerceIn(0, audio.size)
                    return if (times.isNotEmpty()) WakeHit(startAgo = back(times.first()), endAgo = back(times.last()))
                    else WakeHit(startAgo = minOf(audio.size, SAMPLE_RATE * 3 / 2), endAgo = minOf(audio.size, SAMPLE_RATE / 2))
                }
            }
            return null
        } finally {
            s.release()
        }
    }

    fun release() {
        stream.release()
        spotter.release()
    }
}

/**
 * Silero voice detection: finds where the user's sentence starts and ends (see ListeningSession). While the tablet talks
 * a second one, with a longer [minSpeechSeconds] (BargeInBar.speechMinSeconds), tells someone talking from a noise.
 */
class SileroSegmenter(vadModel: File, minSpeechSeconds: Float = 0.15f) : SpeechSegmenter {
    private val vad = Vad(
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = vadModel.path,
                threshold = 0.5f,
                minSilenceDuration = 0.7f,
                // For listening, short enough that one-word commands such as "pause" count as speech.
                minSpeechDuration = minSpeechSeconds,
                windowSize = 512,
                maxSpeechDuration = 15f,
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
        ),
    )

    override val speaking: Boolean get() = vad.isSpeechDetected()

    override fun accept(samples: FloatArray) = vad.acceptWaveform(samples)

    override fun flush() = vad.flush()

    override fun drain(): List<IntRange> {
        val segments = ArrayList<IntRange>()
        while (!vad.empty()) {
            val segment = vad.front()
            val start = segment.start.toInt()
            segments += start until start + segment.samples.size
            vad.pop()
        }
        return segments
    }

    override fun reset() = vad.reset()

    fun release() = vad.release()
}

/**
 * One offline recogniser loaded through sherpa-onnx ([OfflineRecogniser]: Moonshine by default; Whisper, Parakeet or the
 * zipformer when chosen in Settings → Voice → Speech). [hotwords] gives the home's names for a recogniser that takes
 * them (the zipformer), read again for every request so a renamed room counts at once; the others ignore it.
 */
class Transcriber(
    val recogniser: OfflineRecogniser,
    modelDir: File,
    threads: Int = 4,
    private val hotwords: () -> List<String> = { emptyList() },
    /** Silence added either side of the request, in ms ([padMs] of the family unless a benchmark sets it). */
    private val padMs: Int = padMs(recogniser.family),
    /** Whisper only: frames of silence after the request for its encoder (the model's own, [OfflineRecogniser.whisperTail], unless a benchmark sets it). */
    whisperTail: Int = recogniser.whisperTail,
) {
    private val recognizer = OfflineRecognizer(config = config(recogniser, modelDir, threads, whisperTail))

    fun transcribe(samples: FloatArray): String {
        val words = if (recogniser.hotwords) Hotwords.stream(hotwords()) else ""
        val stream = if (words.isEmpty()) recognizer.createStream() else recognizer.createStream(words)
        try {
            // Voice detection trims tightly, and the recogniser mishears words that start or end abruptly
            // ("What's" became "Quots" in testing). A little silence either side fixes that ([padMs]).
            val pad = SAMPLE_RATE * padMs / 1000
            val padded = FloatArray(samples.size + 2 * pad)
            samples.copyInto(padded, pad)
            stream.acceptWaveform(padded, SAMPLE_RATE)
            recognizer.decode(stream)
            val text = recognizer.getResult(stream).text.trim()
            return when (recogniser.family) {
                RecogniserFamily.ZIPFORMER_TRANSDUCER -> Hotwords.sentence(text)
                RecogniserFamily.WHISPER -> WhisperText.clean(text)
                else -> text
            }
        } finally {
            stream.release()
        }
    }

    fun release() = recognizer.release()

    companion object {
        /**
         * Silence either side of a request, in ms: half a second, measured with Moonshine (docs/SPEECH.md). The
         * GigaSpeech zipformer fills that much silence with words a podcast would have there ("I will turn off the
         * hallway", "Good night said"): 150 ms gave it the fewest errors on the tablet, against 0 and 500.
         */
        fun padMs(family: RecogniserFamily): Int = when (family) {
            RecogniserFamily.ZIPFORMER_TRANSDUCER -> 150
            else -> 500
        }

        /** Beam width for hotwords (modified beam search); sherpa-onnx's default. */
        private const val BEAM = 4

        /** The boost per token of a hotword. sherpa-onnx's examples use 1.5 to 2; measured in docs/SPEECH.md. */
        const val HOTWORDS_SCORE = 1.5f

        fun config(r: OfflineRecogniser, dir: File, threads: Int, whisperTail: Int = r.whisperTail): OfflineRecognizerConfig {
            fun f(name: String) = File(dir, name).path
            val feat = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80)
            return when (r.family) {
                RecogniserFamily.MOONSHINE -> OfflineRecognizerConfig(
                    featConfig = feat,
                    modelConfig = OfflineModelConfig(
                        moonshine = OfflineMoonshineModelConfig(
                            preprocessor = f("preprocess.onnx"),
                            encoder = f("encode.int8.onnx"),
                            uncachedDecoder = f("uncached_decode.int8.onnx"),
                            cachedDecoder = f("cached_decode.int8.onnx"),
                        ),
                        tokens = f("tokens.txt"),
                        numThreads = threads,
                    ),
                )
                RecogniserFamily.WHISPER -> OfflineRecognizerConfig(
                    featConfig = feat,
                    modelConfig = OfflineModelConfig(
                        whisper = OfflineWhisperModelConfig(
                            encoder = f("${r.prefix}-encoder.int8.onnx"),
                            decoder = f("${r.prefix}-decoder.int8.onnx"),
                            language = "en",
                            task = "transcribe",
                            // sherpa-onnx feeds the encoder the request plus this many frames of silence (at most 30 s
                            // in all), not always Whisper's full window; each model's own, measured on the tablet.
                            tailPaddings = whisperTail,
                        ),
                        tokens = f("${r.prefix}-tokens.txt"),
                        numThreads = threads,
                    ),
                )
                RecogniserFamily.NEMO_TRANSDUCER -> OfflineRecognizerConfig(
                    featConfig = feat,
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(encoder = f("encoder.int8.onnx"), decoder = f("decoder.int8.onnx"), joiner = f("joiner.int8.onnx")),
                        tokens = f("tokens.txt"),
                        modelType = "nemo_transducer",
                        numThreads = threads,
                    ),
                )
                RecogniserFamily.ZIPFORMER_TRANSDUCER -> OfflineRecognizerConfig(
                    featConfig = feat,
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(
                            encoder = f("encoder-epoch-30-avg-1.int8.onnx"),
                            decoder = f("decoder-epoch-30-avg-1.onnx"),
                            joiner = f("joiner-epoch-30-avg-1.int8.onnx"),
                        ),
                        tokens = f("tokens.txt"),
                        modelType = "transducer",
                        // Hotwords are spelled in the model's sub-word pieces, from bpe.vocab (written from bpe.model).
                        modelingUnit = "bpe",
                        bpeVocab = bpeVocab(dir).path,
                        numThreads = threads,
                    ),
                    decodingMethod = "modified_beam_search",
                    maxActivePaths = BEAM,
                    hotwordsScore = HOTWORDS_SCORE,
                )
            }
        }

        /**
         * sherpa-onnx reads the vocabulary for hotwords from `bpe.vocab`, which the archive does not have: it is written
         * once from `bpe.model` beside it, as sherpa-onnx's `export_bpe_vocab.py` would ([WakePhraseTokenizer.vocabFile]).
         */
        fun bpeVocab(dir: File): File {
            val vocab = File(dir, "bpe.vocab")
            if (vocab.length() > 0) return vocab
            val text = WakePhraseTokenizer.vocabFile(File(dir, "bpe.model").readBytes())
            val tmp = File(dir, "bpe.vocab.tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (!tmp.renameTo(vocab)) tmp.copyTo(vocab, overwrite = true).also { tmp.delete() }
            return vocab
        }
    }
}

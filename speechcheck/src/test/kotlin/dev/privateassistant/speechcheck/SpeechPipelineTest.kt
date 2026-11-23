package dev.privateassistant.speechcheck

import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dev.privateassistant.assistant.FastPath
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.WakePhraseTokenizer
import dev.privateassistant.core.str
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The bundled voice speaks; the bundled wake-word, voice-detection and
 * recognition models must understand it, using the same files, wake-phrase
 * tokens and thresholds as the app. Synthetic speech is easier than a kitchen,
 * so passing proves the pieces fit together, not that accuracy is good enough.
 */
class SpeechPipelineTest {
    private val models = File(System.getProperty("speech.models"))
    private val rate = 16000

    private val tts by lazy {
        val dir = File(models, "vits-piper-en_US-lessac-medium")
        OfflineTts(
            OfflineTtsConfig.builder().setModel(
                OfflineTtsModelConfig.builder().setVits(
                    OfflineTtsVitsModelConfig.builder()
                        .setModel(File(dir, "en_US-lessac-medium.onnx").path)
                        .setTokens(File(dir, "tokens.txt").path)
                        .setDataDir(File(dir, "espeak-ng-data").path)
                        .build(),
                ).setNumThreads(2).build(),
            ).build(),
        )
    }

    /** Speech at the microphone's 16 kHz, as the app's audio loop delivers it. */
    private fun say(text: String): FloatArray {
        val audio = tts.generate(text, 0, 1.0f)
        val src = audio.samples
        // A voice that loads but generates nothing is silent on the tablet without any error.
        assertTrue(src.size > audio.sampleRate / 4 && src.any { kotlin.math.abs(it) > 0.05f }, "the bundled voice produced no sound for \"$text\"")
        val ratio = audio.sampleRate.toDouble() / rate
        return FloatArray((src.size / ratio).toInt()) { i ->
            val pos = i * ratio
            val a = pos.toInt().coerceAtMost(src.size - 1)
            val b = (a + 1).coerceAtMost(src.size - 1)
            (src[a] + (src[b] - src[a]) * (pos - a)).toFloat()
        }
    }

    private fun silence(seconds: Double) = FloatArray((seconds * rate).toInt())

    private fun spotter(phrase: String, threshold: Float): KeywordSpotter {
        val dir = File(models, "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01")
        val tokens = assertNotNull(WakePhraseTokenizer.load(File(dir, "bpe.model").readBytes()).tokenize(phrase))
        val keywords = File.createTempFile("keywords", ".txt").apply { writeText("$tokens @wake\n") }
        return KeywordSpotter(
            KeywordSpotterConfig.builder()
                .setOnlineModelConfig(
                    OnlineModelConfig.builder()
                        .setTransducer(
                            OnlineTransducerModelConfig.builder()
                                .setEncoder(File(dir, "encoder-epoch-12-avg-2-chunk-16-left-64.onnx").path)
                                .setDecoder(File(dir, "decoder-epoch-12-avg-2-chunk-16-left-64.onnx").path)
                                .setJoiner(File(dir, "joiner-epoch-12-avg-2-chunk-16-left-64.onnx").path)
                                .build(),
                        )
                        .setTokens(File(dir, "tokens.txt").path)
                        .setModelType("zipformer2")
                        .build(),
                )
                .setKeywordsFile(keywords.path)
                .setKeywordsScore(1.0f)
                .setKeywordsThreshold(threshold)
                .build(),
        )
    }

    /** Feeds audio in the app's 100 ms chunks and reports whether the wake phrase fired. */
    private fun hears(spotter: KeywordSpotter, audio: FloatArray): Boolean {
        val stream = spotter.createStream()
        var detected = false
        for (start in audio.indices step 1600) {
            stream.acceptWaveform(audio.copyOfRange(start, minOf(start + 1600, audio.size)), rate)
            while (spotter.isReady(stream)) {
                spotter.decode(stream)
                if (spotter.getResult(stream).keyword.isNotEmpty()) {
                    detected = true
                    spotter.reset(stream)
                }
            }
        }
        stream.release()
        return detected
    }

    /** Mirrors the app: half a second of silence either side of what voice detection kept. */
    private fun transcribe(utterance: FloatArray, dir: File = File(models, "sherpa-onnx-moonshine-tiny-en-int8"), padSeconds: Double = 0.5): String {
        val audio = silence(padSeconds) + utterance + silence(padSeconds)
        val recognizer = OfflineRecognizer(
            OfflineRecognizerConfig.builder().setOfflineModelConfig(
                OfflineModelConfig.builder().setMoonshine(
                    OfflineMoonshineModelConfig.builder()
                        .setPreprocessor(File(dir, "preprocess.onnx").path)
                        .setEncoder(File(dir, "encode.int8.onnx").path)
                        .setUncachedDecoder(File(dir, "uncached_decode.int8.onnx").path)
                        .setCachedDecoder(File(dir, "cached_decode.int8.onnx").path)
                        .build(),
                ).setTokens(File(dir, "tokens.txt").path).setNumThreads(2).build(),
            ).build(),
        )
        val stream = recognizer.createStream()
        stream.acceptWaveform(audio, rate)
        recognizer.decode(stream)
        return recognizer.getResult(stream).text.trim().also {
            stream.release()
            recognizer.release()
        }
    }

    /** The app's rule: default sensitivity is 0.25, and very short phrases get a lower bar. */
    private fun appThreshold(phrase: String, tokenizer: WakePhraseTokenizer): Float {
        val base = 0.05f + 0.40f * 0.5f
        return if (tokenizer.tokenize(phrase)!!.split(' ').size <= 3) base * 0.4f else base
    }

    @Test
    fun wakePhraseIsHeardAndOtherSpeechIsNot() {
        val tokenizer = WakePhraseTokenizer.load(File(models, "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01/bpe.model").readBytes())
        val chatter = (1..3).map { silence(0.5) + say("What time is it in the morning? I think we should go home and say hello to the computer, okay? Hey, come here.") + silence(1.0) }
        // The synthetic voice differs slightly on every rendering, so each phrase is tried five times.
        // Bars sit one below what was measured (8 of 8, 8 of 8, 7 of 8), because renderings vary.
        for ((phrase, needed) in listOf("hey computer" to 4, "hello house" to 4, "hey home" to 3)) {
            val spotter = spotter(phrase, appThreshold(phrase, tokenizer))
            val heard = (1..5).count { hears(spotter, silence(0.5) + say("$phrase.") + silence(1.0)) }
            assertTrue(heard >= needed, "\"$phrase\" was detected only $heard of 5 times")
            assertEquals(0, chatter.count { hears(spotter, it) }, "\"$phrase\" fired on unrelated speech")
            spotter.release()
        }
    }

    /** As the app does it: wait for the speaker to pause, then keep 0.3 s before and 0.2 s after the detected speech. */
    private fun utteranceFrom(audio: FloatArray): FloatArray? {
        val vad = Vad(
            VadModelConfig.builder().setSileroVadModelConfig(
                SileroVadModelConfig.builder().setModel(File(models, "silero_vad.onnx").path)
                    .setThreshold(0.5f).setMinSilenceDuration(0.7f).setMinSpeechDuration(0.15f).build(),
            ).setSampleRate(rate).build(),
        )
        try {
            for (start in audio.indices step 1600) {
                val end = minOf(start + 1600, audio.size)
                vad.acceptWaveform(audio.copyOfRange(start, end))
                if (!vad.empty()) {
                    val segment = vad.front()
                    val from = (segment.start.toInt() - rate * 3 / 10).coerceIn(0, end)
                    val to = (segment.start.toInt() + segment.samples.size + rate * 2 / 10).coerceIn(from, end)
                    return audio.copyOfRange(from, to)
                }
            }
            return null
        } finally {
            vad.release()
        }
    }

    /**
     * Spoken commands go through voice detection, recognition and the command matcher, and must
     * come out as the right action. Measured at 45 of 48 when this was written; the bar is set
     * lower because the synthetic voice varies from run to run.
     */
    @Test
    fun spokenCommandsBecomeTheRightActions() {
        val commands = listOf(
            "Turn off the kitchen island." to "control_lights",
            "Set a timer for ten minutes." to "timer",
            "Dim the living room to thirty percent." to "control_lights",
            "What's the weather tomorrow?" to "get_weather",
            "Turn on the floor lamp." to "control_lights",
            "Switch the bedroom lights on." to "control_lights",
            "Pause." to "control_tv",
            "Movie night." to "activate_scene",
        )
        val misses = ArrayList<String>()
        var total = 0
        for ((sentence, tool) in commands) repeat(3) {
            total++
            val heard = utteranceFrom(silence(0.6) + say(sentence) + silence(1.5))?.let { transcribe(it) } ?: "<nothing detected>"
            if (FastPath().parse(heard, SampleHome.devices)?.name != tool) misses += "\"$sentence\" heard as \"$heard\""
        }
        println("Spoken commands understood: ${total - misses.size} of $total. Misses: $misses")
        assertTrue(total - misses.size >= total * 8 / 10, "only ${total - misses.size} of $total understood: $misses")
    }
}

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
import dev.privateassistant.app.voice.pipeline.AudioRing
import dev.privateassistant.app.voice.pipeline.ListenResult
import dev.privateassistant.app.voice.pipeline.ListeningSession
import dev.privateassistant.app.voice.pipeline.SpeechSegmenter
import dev.privateassistant.app.voice.pipeline.WakeHit
import dev.privateassistant.app.voice.pipeline.WakeSeed
import dev.privateassistant.assistant.CommandPlanner
import dev.privateassistant.assistant.ModelUnderstanding
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.ToolCall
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
 *
 * Every rendering is deterministic. Piper adds random noise to each rendering by default (noise_scale 0.667 and
 * noise_scale_w 0.8, from an unseeded random generator inside the model), and until 29 November 2026 this check used
 * those defaults: each run heard a different voice, and the scores wandered across their bars, failing CI about one
 * run in six on a different test each time. With both noise scales at 0 the same text gives the same samples, and the
 * variety the check needs comes from fixed speaking speeds instead. The scores quoted below are from the Mac (Apple
 * silicon); CI's Linux x86-64 build of the same library may round differently, so every bar keeps a margin.
 */
class SpeechPipelineTest {
    private val models = File(System.getProperty("speech.models"))
    private val rate = 16000

    /** The app's command model and intent table, with no earlier command in the conversation. */
    private val commands by lazy { checkNotNull(ModelUnderstanding.shared()) { "command model not found" } }

    private fun understand(text: String): ToolCall? =
        (CommandPlanner(commands.table).plan(commands.read(text), SampleHome.devices, null) as? CommandPlanner.Plan.Call)?.call

    private val tts by lazy {
        // The bundled voice (Cori since 27 November 2026), whatever its folder is called.
        val dir = checkNotNull(models.listFiles()?.singleOrNull { it.name.startsWith("vits-piper-") }) { "no bundled voice in $models" }
        OfflineTts(
            OfflineTtsConfig.builder().setModel(
                OfflineTtsModelConfig.builder().setVits(
                    OfflineTtsVitsModelConfig.builder()
                        .setModel(dir.listFiles()!!.single { it.name.endsWith(".onnx") }.path)
                        .setTokens(File(dir, "tokens.txt").path)
                        .setDataDir(File(dir, "espeak-ng-data").path)
                        // No random noise: the same text and speed always give the same audio (see the class comment).
                        .setNoiseScale(0f)
                        .setNoiseScaleW(0f)
                        .build(),
                ).setNumThreads(2).build(),
            ).build(),
        )
    }

    /**
     * The speeds each phrase is said at, in place of the random variation Piper would add: five for the wake
     * phrases, three for the commands. Closer speeds (0.95 and 1.05) gave renderings the wake detector fired on in
     * the same 100 ms chunk as 1.0, so they added nothing.
     */
    private val speeds = listOf(0.8f, 0.9f, 1.0f, 1.1f, 1.25f)
    private val commandSpeeds = listOf(0.85f, 1.0f, 1.15f)

    /** Speech at the microphone's 16 kHz, as the app's audio loop delivers it. */
    private fun say(text: String, speed: Float = 1.0f): FloatArray {
        val audio = tts.generate(text, 0, speed)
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

    /** Without this the scores below could change from run to run, and a bar would be a coin toss again. */
    @Test
    fun theVoiceSaysTheSameThingTheSameWayEveryTime() {
        val text = "Hey computer, turn off the kitchen island."
        assertTrue(say(text).contentEquals(say(text)), "two renderings of the same text differ")
        assertFalse(say(text, 0.9f).contentEquals(say(text, 1.1f)), "the speaking speed changed nothing")
    }

    @Test
    fun wakePhraseIsHeardAndOtherSpeechIsNot() {
        val tokenizer = WakePhraseTokenizer.load(File(models, "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01/bpe.model").readBytes())
        val chatter = commandSpeeds.map { silence(0.5) + say("What time is it in the morning? I think we should go home and say hello to the computer, okay? Hey, come here.", it) + silence(1.0) }
        // Each phrase is said at five speeds. All three were heard 5 of 5 times; the bars leave one or two misses.
        for ((phrase, needed) in listOf("hey computer" to 4, "hello house" to 4, "hey home" to 3)) {
            val spotter = spotter(phrase, appThreshold(phrase, tokenizer))
            val missed = speeds.filterNot { hears(spotter, silence(0.5) + say("$phrase.", it) + silence(1.0)) }
            val heard = speeds.size - missed.size
            println("\"$phrase\" detected $heard of ${speeds.size} times; missed at speeds $missed")
            assertTrue(heard >= needed, "\"$phrase\" was detected only $heard of ${speeds.size} times; missed at speeds $missed")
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
     * Spoken commands go through voice detection, recognition and the command model, and must
     * come out as the right action. Measured at 45 of 48 when this was written, with Lessac speaking.
     * Cori, the bundled voice since 27 November 2026, scores 15, 16 and 18 of 24 (Mac, three runs; Lessac
     * 24 of 24 on the same Mac): Moonshine Tiny often returns nothing for her short phrases ("Pause.",
     * "Movie night."), and does the same for Norman, so this is how the recogniser takes these
     * voices, not a fault in the pipeline. A broken model or setting scores near 0, so the bar is
     * half. Without Piper's noise (see the class comment) Cori scores 22 of 24, every run.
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
        for ((sentence, tool) in commands) for (speed in commandSpeeds) {
            total++
            val heard = utteranceFrom(silence(0.6) + say(sentence, speed) + silence(1.5))?.let { transcribe(it) } ?: "<nothing detected>"
            if (understand(heard)?.name != tool) misses += "\"$sentence\" at $speed heard as \"$heard\""
        }
        println("Spoken commands understood: ${total - misses.size} of $total. Misses: $misses")
        assertTrue(total - misses.size >= total / 2, "only ${total - misses.size} of $total understood: $misses")
    }


    /** The app's SileroSegmenter, on the desktop build of the same library and with the same settings. */
    private inner class DesktopSegmenter : SpeechSegmenter {
        private val vad = Vad(
            VadModelConfig.builder().setSileroVadModelConfig(
                SileroVadModelConfig.builder().setModel(File(models, "silero_vad.onnx").path)
                    .setThreshold(0.5f).setMinSilenceDuration(0.7f).setMinSpeechDuration(0.15f)
                    .setWindowSize(512).setMaxSpeechDuration(15f).build(),
            ).setSampleRate(rate).build(),
        )
        override val speaking: Boolean get() = vad.isSpeechDetected
        override fun accept(samples: FloatArray) = vad.acceptWaveform(samples)
        override fun flush() = vad.flush()
        override fun drain(): List<IntRange> {
            val out = ArrayList<IntRange>()
            while (!vad.empty()) {
                val s = vad.front()
                out += s.start until s.start + s.samples.size
                vad.pop()
            }
            return out
        }
        override fun reset() = vad.reset()
        fun release() = vad.release()
    }

    /** What the app's WakeDetector reports: where the phrase was, from the detector's token timestamps. */
    private fun wakeHit(spotter: KeywordSpotter, stream: com.k2fsa.sherpa.onnx.OnlineStream, fed: Long): WakeHit? {
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val result = spotter.getResult(stream)
            if (result.keyword.isEmpty()) continue
            val t = result.timestamps
            return WakeHit((fed - (t.first() * rate).toLong()).toInt(), (fed - (t.last() * rate).toLong()).toInt())
        }
        return null
    }

    private class Heard(val text: String, val chimed: Boolean)

    /**
     * The app's listening path from wake phrase to text: 100 ms chunks into the wake detector with the
     * recent-audio ring, a seeded ListeningSession, recognition, and removal of the wake phrase.
     */
    private fun listenLikeTheApp(spotter: KeywordSpotter, audio: FloatArray, wakePhrase: String): Heard? {
        val stream = spotter.createStream()
        val ring = AudioRing(WakeSeed.RING)
        val vad = DesktopSegmenter()
        val session = ListeningSession(vad)
        var fed = 0L
        var listening = false
        var chimed = false
        var now = 0L
        try {
            for (start in audio.indices step 1600) {
                val chunk = audio.copyOfRange(start, minOf(start + 1600, audio.size))
                now += 100
                if (!listening) {
                    ring.write(chunk)
                    stream.acceptWaveform(chunk, rate)
                    fed += chunk.size
                    val hit = wakeHit(spotter, stream, fed) ?: continue
                    val seed = WakeSeed.seed(ring, hit)
                    chimed = !WakeSeed.stillTalking(seed)
                    session.begin(now, seed.audio, seed.wakeEnd)
                    listening = true
                    continue
                }
                when (val r = session.accept(chunk, now)) {
                    ListenResult.Continue -> {}
                    ListenResult.NoSpeech -> return Heard("", chimed)
                    is ListenResult.Utterance -> {
                        val raw = transcribe(r.audio)
                        val text = WakeSeed.strip(raw, wakePhrase)
                        // As the app does: only the wake phrase caught, so keep listening for the command.
                        if (raw.isNotBlank() && text.isBlank()) session.resume() else return Heard(text, chimed)
                    }
                }
            }
            return if (listening) Heard("", chimed) else null
        } finally {
            stream.release()
            vad.release()
        }
    }


    /**
     * The command said in the same breath as the wake phrase must reach the command model whole.
     * Before the recent-audio ring, everything said before the wake phrase was detected (up to 0.7 s
     * after it ended) was lost, so "turn" was missing. Saying the wake phrase, pausing, then the
     * command must keep working, and get its start tone. Cori, the bundled voice, scored 9 of 12 here
     * with Piper's noise (three runs on the Mac; Lessac, the voice before her, 10), and scores 10 of 12 without
     * it, every run; the bar is 8. The start tone plays over the command 1 of 9 times (the first sentence at
     * speed 1.0: the detector fires during the quiet "off the"), and after a pause 3 of 3. A start-tone rule that
     * stopped looking at the audio would score 9 of 9 or 0 of 3, so the bars are 2 and 2: with no noise left, a
     * bar at exactly the measured 1 would turn on how another CPU rounds, not on the app.
     */
    @Test
    fun commandSaidInTheSameBreathAsTheWakePhraseIsKept() {
        val tokenizer = WakePhraseTokenizer.load(File(models, "sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01/bpe.model").readBytes())
        val phrase = "hey computer"
        val spotter = spotter(phrase, appThreshold(phrase, tokenizer))
        val kitchenOff = { call: ToolCall? ->
            call?.name == "control_lights" && call.args.str("action") == "off" &&
                call.args.str("target").orEmpty().contains("kitchen island", ignoreCase = true)
        }

        class Case(val audio: (Float) -> FloatArray, val oneBreath: Boolean, val expected: (ToolCall?) -> Boolean)
        val cases = listOf(
            Case({ silence(0.5) + say("Hey computer, turn off the kitchen island.", it) + silence(2.0) }, true, kitchenOff),
            Case({ silence(0.5) + say("hey computer turn off the kitchen island", it) + silence(2.0) }, true, kitchenOff),
            Case({ silence(0.5) + say("Hey computer, what's the weather tomorrow?", it) + silence(2.0) }, true, { it?.name == "get_weather" }),
            Case({ silence(0.5) + say("Hey computer.", it) + silence(1.2) + say("Turn off the kitchen island.", it) + silence(2.0) }, false, kitchenOff),
        )
        val misses = ArrayList<String>()
        var total = 0
        var oneBreath = 0
        val chimedOverSpeech = ArrayList<String>()
        var paused = 0
        var chimeAfterPause = 0
        for ((i, case) in cases.withIndex()) for (speed in commandSpeeds) {
            total++
            val heard = listenLikeTheApp(spotter, case.audio(speed), phrase)
            if (heard == null) {
                misses += "case $i at $speed: wake phrase not detected"
                continue
            }
            if (case.oneBreath) {
                oneBreath++
                if (heard.chimed) chimedOverSpeech += "case $i at $speed"
            } else {
                paused++
                if (heard.chimed) chimeAfterPause++
            }
            val call = understand(heard.text)
            if (!case.expected(call)) misses += "case $i at $speed heard as \"${heard.text}\" → $call"
        }
        spotter.release()
        println(
            "Wake phrase and command: ${total - misses.size} of $total understood; start tone over the command " +
                "${chimedOverSpeech.size} of $oneBreath $chimedOverSpeech, after a pause $chimeAfterPause of $paused. Misses: $misses",
        )
        assertTrue(total - misses.size >= total - 4, "only ${total - misses.size} of $total understood: $misses")
        assertTrue(chimedOverSpeech.size <= 2, "the start tone would play over the command ${chimedOverSpeech.size} of $oneBreath times: $chimedOverSpeech")
        assertTrue(chimeAfterPause >= paused - 1, "the start tone was skipped for someone waiting for it")
    }
}

package dev.privateassistant.app

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.voice.AndroidSpeech
import dev.privateassistant.app.voice.AndroidSpeechResult
import dev.privateassistant.app.voice.Hotwords
import dev.privateassistant.app.voice.SpeechHints
import dev.privateassistant.app.voice.SpeechScore
import dev.privateassistant.app.voice.SpeechTestStore
import dev.privateassistant.app.voice.Transcriber
import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.assistant.eval.SampleHome
import dev.privateassistant.core.HomeConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Android's on-device speech recognition against Moonshine (docs/SPEECH.md), on the same recordings.
 *
 * The recordings are synthetic: about 40 commands for the sample home, spoken by the app's Piper voice
 * and by the tablet's own text-to-speech, saved once as 16 kHz WAV files in `files/bench/speech/`.
 * Synthetic speech is clean and evenly paced, so every engine scores better on it than on a person
 * across a room; the comparison between engines is what counts.
 *
 * Recognised text goes into the report only: nothing reaches the assistant, no light or TV is touched.
 *
 * `am instrument --user 10 -w -e class dev.privateassistant.app.SpeechBenchmark#availability …`
 * `am instrument --user 10 -w -e class dev.privateassistant.app.SpeechBenchmark#recognition [-e engines android,tiny,base] [-e voices piper,system] [-e limit N] …`
 *
 * Engines: `tiny`, `base` (Moonshine), `whisper-tiny`, `whisper-base`, `whisper-small`, `whisper-distil`
 * (Whisper .en, int8), `parakeet` (Parakeet TDT 0.6B v2), `zipformer` (GigaSpeech, with the home's names as
 * hotwords) and `zipformer-nohot`; `android` (with the home's biasing phrases, the whole recording handed over at
 * once as the app does), `android-nohints`, `android-stream` (written at real-time pace, as if live). Latency is
 * from the end of the audio to the final text: for the offline engines and `android` the whole call, for
 * `android-stream` from the last byte written. For an offline engine it also reports load time, memory (RSS and
 * PSS) once loaded and after decoding, CPU time against wall time, the real-time factor, the thermal status, and
 * what it makes of silence and noise. The talker is unloaded first (in this process only; settings untouched).
 * Run one engine per `am instrument` for clean memory figures. Voice `owner` is the owner's own recordings
 * (Settings → Tablet & privacy → Advanced → Record a speech test).
 */
@RunWith(AndroidJUnit4::class)
class SpeechBenchmark {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val graph: AppGraph get() = (context.applicationContext as App).graph
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val lines = ArrayList<String>()

    private fun report(line: String) {
        Log.i(TAG, line)
        lines += line
        instrumentation.sendStatus(0, Bundle().apply { putString("bench", line) })
    }

    private fun save(name: String) {
        runCatching { File(context.filesDir, "bench").apply { mkdirs() }.resolve("$name.txt").writeText(lines.joinToString("\n") + "\n") }
    }

    /** `-e extras partial,max5,format,websearch,nooffline`: intent variations for experiments. */
    private val extras = (args.getString("extras") ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun tweak(intent: android.content.Intent) {
        if ("partial" in extras) intent.putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        if ("max5" in extras) intent.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 5)
        if ("nomax" in extras) intent.removeExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS)
        if ("format" in extras) intent.putExtra(android.speech.RecognizerIntent.EXTRA_ENABLE_FORMATTING, android.speech.RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
        if ("websearch" in extras) intent.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
        if ("nooffline" in extras) intent.removeExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE)
        if ("package" in extras) intent.putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
    }

    /** `-e pad MS`: silence either side of each recording for Android's recogniser (the app's default otherwise). */
    private val pad = args.getString("pad")?.toIntOrNull() ?: AndroidSpeech.PAD_MS

    private val language = args.getString("language") ?: dev.privateassistant.app.voice.SpeechEngine.language()

    /** `-e threads N`: threads for the offline recognisers (the app's 4 otherwise). */
    private val threads = args.getString("threads")?.toIntOrNull() ?: 4

    /** `-e offlinepad MS`: silence either side of each recording for the offline engines (each family's own otherwise). */
    private val offlinePad = args.getString("offlinepad")?.toIntOrNull()

    /** `-e whispertail N`: frames of silence sherpa-onnx gives Whisper's encoder after the request (the app's otherwise). */
    private val whisperTail = args.getString("whispertail")?.toIntOrNull()

    /** `-e silence false` skips the non-speech clips (what each offline engine makes of silence and noise). */
    private val silence = args.getString("silence") != "false"

    /** `-e cooldown S`: seconds to wait between engines, so one engine's heat does not slow the next. */
    private val cooldown = args.getString("cooldown")?.toLongOrNull() ?: 0L

    private fun thermal(): String {
        val pm = context.getSystemService(android.os.PowerManager::class.java)
        return "thermal status ${pm.currentThermalStatus}, headroom %.2f".format(pm.getThermalHeadroom(10))
    }

    /**
     * The talker (about 640 MB) is not to be measured beside the recognisers: it loads in this process when "Look
     * things up online" or "Word replies with the talker" is on. It is unloaded here, in this process only; the owner's
     * settings are not touched, and it loads again when the app next starts.
     */
    private suspend fun unloadTalker() {
        val s = graph.settings.value
        val wanted = (s.lookUpOnline || s.replyWithSmallModel) && graph.models.isReady(graph.languageModels.talker)
        // It may still be loading at start: let that finish (load and unload take turns), then unload it.
        if (wanted) withTimeoutOrNull(30_000) { while (!graph.talker.loaded) delay(250) }
        val was = graph.talker.loaded
        graph.talker.unload()
        // The app's own start-up (FunctionGemma loading, the voice loop) carries on beside the test: wait until this
        // process's memory has stopped moving, so each engine's memory is measured against a still baseline.
        val started = SystemClock.elapsedRealtime()
        var last = Memory.now()
        var still = 0
        while (still < 5 && SystemClock.elapsedRealtime() - started < 90_000) {
            delay(1000)
            val now = Memory.now()
            still = if (kotlin.math.abs(now.rssMb - last.rssMb) <= 5) still + 1 else 0
            last = now
        }
        report("talker: ${if (was) "was loaded, unloaded for this run" else "not loaded"}; command model ${if (graph.llm.isAvailable) "available" else "not available"}; " +
            "memory settled after ${(SystemClock.elapsedRealtime() - started) / 1000} s: $last")
    }

    /**
     * Whisper's known failure is text made up from silence or noise. What each offline engine answers for clips with no
     * speech in them: anything but nothing is reported as made up. Voice detection would cut most of these away before a
     * recogniser sees them; the quiet room noise and the short bursts are what can get through.
     */
    private fun nonSpeech(engine: String, t: Transcriber) {
        val rnd = java.util.Random(7)
        fun noise(seconds: Double, level: Float) = FloatArray((seconds * SAMPLE_RATE).toInt()) { (rnd.nextGaussian() * level).toFloat() }
        val clips = listOf(
            "1 s of digital silence" to FloatArray(SAMPLE_RATE),
            "0.3 s of digital silence" to FloatArray(SAMPLE_RATE * 3 / 10),
            "2 s of room noise, -60 dBFS" to noise(2.0, 0.001f),
            "2 s of room noise, -45 dBFS" to noise(2.0, 0.0056f),
            "2 s of room noise, -35 dBFS" to noise(2.0, 0.018f),
            "0.4 s noise burst (a clatter), -20 dBFS" to noise(0.4, 0.1f),
            "1.5 s of 100 Hz hum (an extractor fan), -30 dBFS" to FloatArray(SAMPLE_RATE * 3 / 2) { (0.03 * kotlin.math.sin(2 * Math.PI * 100 * it / SAMPLE_RATE)).toFloat() },
        )
        var madeUp = 0
        for ((name, audio) in clips) {
            val start = SystemClock.elapsedRealtimeNanos()
            val text = runCatching { t.transcribe(audio) }.getOrDefault("")
            if (SpeechScore.words(text).isNotEmpty()) madeUp++
            report("    non-speech  %-48s → \"%s\" (%.0f ms)".format(name, text, ms(start)))
        }
        report("$engine: non-speech: made up text for $madeUp of ${clips.size} clips")
    }

    @Test
    fun availability() = runBlocking {
        val speech = AndroidSpeech(context)
        report("device: ${android.os.Build.MODEL} ${android.os.Build.SOC_MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        report("on-device recognition available: ${speech.isAvailable()}")
        for (lang in listOf("en-US", "en-GB", SpeechEngineLanguage.current())) report("status $lang: ${speech.check(lang)}")
        speech.release()
        save("speech-availability")
    }

    @Test
    fun recognition() = runBlocking {
        val engines = (args.getString("engines") ?: "tiny,base,android,android-nohints").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val voices = (args.getString("voices") ?: "piper,system").split(',').map { it.trim() }
        val phrases = args.getString("limit")?.toIntOrNull()?.let { PHRASES.take(it) } ?: PHRASES
        // The owner's recordings were made with the household's own names, so the hints are the household's then.
        val hints = if ("owner" in voices) ownerHints() else SpeechHints.build(SampleHome.devices, HomeConfig(), routines = listOf("Good morning", "Goodnight"), lists = listOf("shopping list", "to-do list"))
        report("device: ${android.os.Build.MODEL}; language $language; ${phrases.size} phrases × voices $voices; engines $engines; extras $extras; pad $pad ms; ${hints.size} biasing phrases; ${thermal()}")
        unloadTalker()

        val recordings = voices.flatMap { v -> recordings(v, phrases).map { (text, audio) -> Triple(v, text, audio) } }
        report("recordings: ${recordings.size}, %.1f s of audio".format(recordings.sumOf { it.third.size } / SAMPLE_RATE.toDouble()))

        val summary = ArrayList<String>()
        for ((n, engine) in engines.withIndex()) {
            if (n > 0 && cooldown > 0) delay(cooldown * 1000)
            val run = runEngine(engine, recordings.map { it.third }, hints) ?: continue
            val results = recordings.zip(run.texts)
            for (voice in voices) {
                val mine = results.withIndex().filter { it.value.first.first == voice }
                if (mine.isEmpty()) continue
                val pairs = mine.map { it.value.first.second to it.value.second }
                val wer = SpeechScore.corpusWordErrorRate(pairs)
                val exact = pairs.count { SpeechScore.exact(it.first, it.second) }
                val lat = mine.map { run.millis[it.index] }.sorted()
                val line = "%-16s %-7s WER %5.1f%%  exact %2d/%2d  latency median %4.0f ms, p90 %4.0f ms, max %4.0f ms  (first %4.0f ms, failures %d)".format(
                    engine, voice, wer * 100, exact, pairs.size, lat[lat.size / 2], lat[(lat.size * 9 / 10).coerceAtMost(lat.size - 1)], lat.last(),
                    run.millis[mine.first().index], mine.count { run.failed[it.index] },
                )
                summary += line
                report(line)
                for ((i, r) in mine) {
                    val (ref, hyp) = r.first.second to r.second
                    if (!SpeechScore.exact(ref, hyp)) report("    miss  \"$ref\" → \"$hyp\"${if (run.failed[i]) " [failed]" else ""}")
                }
            }
        }
        report("--- summary")
        summary.forEach(::report)
        save("speech-recognition")
    }

    private class Run(val texts: List<String>, val millis: List<Double>, val failed: List<Boolean>)

    private suspend fun runEngine(engine: String, audios: List<FloatArray>, hints: List<String>): Run? {
        val texts = ArrayList<String>()
        val millis = ArrayList<Double>()
        val failed = ArrayList<Boolean>()
        when (engine) {
            in OFFLINE -> {
                val (spec, useHotwords) = OFFLINE.getValue(engine)
                val recogniser = ModelCatalog.recognisers.single { it.spec === spec }
                // Bundled models are unpacked again after every install, as the app does at start-up.
                graph.models.installBundled()?.join()
                if (!graph.models.isReady(spec)) {
                    report("$engine: model not installed, skipped (docs/TESTING.md, \"Installing the models by hand\")")
                    return null
                }
                val before = Memory.now()
                Memory.resetPeak()
                val load = SystemClock.elapsedRealtimeNanos()
                val names = if (useHotwords) Hotwords.names(hints, SpeechHints.COMMAND_WORDS) else emptyList()
                val padMs = offlinePad ?: Transcriber.padMs(recogniser.family)
                val t = Transcriber(recogniser, graph.models.path(spec), threads = threads, hotwords = { names }, padMs = padMs, whisperTail = whisperTail ?: recogniser.whisperTail)
                val loadMs = ms(load)
                val loaded = Memory.now()
                report("$engine: %s, load %.0f ms, %d threads, %d ms padding%s; memory after load: RSS +%d MB, PSS +%d MB (RSS %d MB, PSS %d MB)".format(
                    recogniser.name + if (recogniser.family == dev.privateassistant.app.models.RecogniserFamily.WHISPER) " (tail ${whisperTail ?: recogniser.whisperTail} frames)" else "",
                    loadMs, threads, padMs, if (useHotwords) ", ${Hotwords.lines(names).size} hotwords" else "",
                    loaded.rssMb - before.rssMb, loaded.pssMb - before.pssMb, loaded.rssMb, loaded.pssMb,
                ))
                report("$engine: before: ${thermal()}")
                val cpu0 = android.os.Process.getElapsedCpuTime()
                val wall0 = SystemClock.elapsedRealtimeNanos()
                for (a in audios) {
                    val start = SystemClock.elapsedRealtimeNanos()
                    val text = runCatching { t.transcribe(a) }.getOrDefault("")
                    millis += ms(start)
                    texts += text
                    failed += text.isBlank()
                }
                val wall = ms(wall0)
                val cpu = (android.os.Process.getElapsedCpuTime() - cpu0).toDouble()
                val audioMs = audios.sumOf { it.size } * 1000.0 / SAMPLE_RATE
                val used = Memory.now()
                report("$engine: decoding %.1f s for %.1f s of speech: real-time factor %.2f (wall ÷ audio, the 1 s of padding not counted); CPU %.1f s, %.1f cores busy on average".format(
                    wall / 1000, audioMs / 1000, wall / audioMs, cpu / 1000, cpu / wall,
                ))
                report("$engine: memory while loaded: RSS %d MB (peak %d MB, +%d MB over before load), PSS %d MB (+%d MB); after: ${thermal()}".format(
                    used.rssMb, used.peakMb, used.peakMb - before.rssMb, used.pssMb, used.pssMb - before.pssMb,
                ))
                if (silence) nonSpeech(engine, t)
                t.release()
            }
            "android", "android-nohints", "android-stream" -> {
                val speech = AndroidSpeech(context)
                if (!speech.isAvailable()) {
                    report("$engine: on-device recognition not available, skipped")
                    return null
                }
                val useHints = if (engine == "android-nohints") emptyList() else hints
                val errors = HashMap<Int, Int>()
                for (a in audios) {
                    val start = SystemClock.elapsedRealtimeNanos()
                    val result: AndroidSpeechResult
                    val end: Long
                    if (engine == "android-stream") {
                        val session = speech.start(language, useHints, ::tweak)
                        val chunk = SAMPLE_RATE / 10
                        val silence = FloatArray(SAMPLE_RATE * pad / 1000)
                        val padded = silence + a + silence
                        var from = 0
                        while (from < padded.size) {
                            session.write(padded.copyOfRange(from, minOf(from + chunk, padded.size)))
                            from += chunk
                            delay(100)
                        }
                        val finished = SystemClock.elapsedRealtimeNanos()
                        session.finish()
                        result = session.await()
                        end = SystemClock.elapsedRealtimeNanos()
                        millis += (end - finished) / 1e6
                    } else {
                        result = speech.transcribe(a, language, useHints, padMs = pad, tweak = ::tweak)
                        end = SystemClock.elapsedRealtimeNanos()
                        millis += (end - start) / 1e6
                    }
                    when (result) {
                        is AndroidSpeechResult.Text -> {
                            texts += result.text
                            failed += false
                        }
                        is AndroidSpeechResult.Failed -> {
                            texts += ""
                            failed += true
                            errors[result.error] = (errors[result.error] ?: 0) + 1
                        }
                    }
                }
                if (errors.isNotEmpty()) report("$engine: errors by SpeechRecognizer code: $errors")
                speech.release()
            }
            else -> {
                report("unknown engine $engine")
                return null
            }
        }
        return Run(texts, millis, failed)
    }

    /** The household's own biasing phrases and hotwords, as the voice loop builds them (AppGraph). */
    private fun ownerHints(): List<String> = SpeechHints.build(
        graph.home.devices.value, graph.home.config.value,
        routines = graph.routines.store.routines.value.map { it.name },
        lists = listOf(dev.privateassistant.core.ListBook.SHOPPING, dev.privateassistant.core.ListBook.TODO).map { dev.privateassistant.core.ListBook.spokenName(it) },
    )

    // --- Recordings

    private fun dir(voice: String) = File(context.filesDir, "bench/speech/$voice").apply { mkdirs() }

    /** The phrases spoken by [voice], made once and then read back from their WAV files. */
    private suspend fun recordings(voice: String, phrases: List<String>): List<Pair<String, FloatArray>> {
        if (voice == "owner") {
            // The owner's own takes from Settings → Tablet & privacy → Advanced → Record a speech test, with their prompts.
            val takes = graph.speechTestStore.recordings()
            assumeTrue("No speech test recorded yet (docs/TESTING.md, \"Recording the owner's speech test\")", takes.isNotEmpty())
            return takes.map { it.prompt to SpeechTestStore.read(it.wav) }
        }
        val dir = dir(voice)
        val missing = phrases.withIndex().filter { !File(dir, "${it.index}.wav").exists() || File(dir, "${it.index}.txt").takeIf(File::exists)?.readText() != it.value }
        if (missing.isNotEmpty()) {
            when (voice) {
                "piper" -> piper(missing.map { it.index to it.value }, dir)
                "system" -> system(missing.map { it.index to it.value }, dir)
                else -> error("unknown voice $voice")
            }
        }
        return phrases.withIndex().mapNotNull { (i, p) ->
            val f = File(dir, "$i.wav")
            if (!f.exists()) null else p to Wav.read16k(f)
        }
    }

    private suspend fun piper(todo: List<Pair<Int, String>>, dir: File) {
        graph.models.installBundled()?.join()
        val voiceDir = graph.models.path(ModelCatalog.TTS)
        assumeTrue("The Piper voice is not unpacked yet (start the app once)", File(voiceDir, "tokens.txt").exists())
        val model = checkNotNull(voiceDir.listFiles { f -> f.name.endsWith(".onnx") }?.firstOrNull())
        val tts = OfflineTts(
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(model = model.path, tokens = File(voiceDir, "tokens.txt").path, dataDir = File(voiceDir, "espeak-ng-data").path),
                    numThreads = 2,
                ),
            ),
        )
        for ((i, text) in todo) {
            val audio = tts.generate(text, sid = 0, speed = 1.0f)
            Wav.write(File(dir, "$i.wav"), Wav.resample(audio.samples, audio.sampleRate, SAMPLE_RATE), SAMPLE_RATE)
            File(dir, "$i.txt").writeText(text)
        }
        tts.release()
        report("piper: made ${todo.size} recordings")
    }

    private suspend fun system(todo: List<Pair<Int, String>>, dir: File) {
        val ready = CompletableDeferred<Boolean>()
        val done = HashMap<String, CompletableDeferred<Boolean>>()
        val tts = TextToSpeech(context) { ready.complete(it == TextToSpeech.SUCCESS) }
        if (withTimeoutOrNull(10_000) { ready.await() } != true) {
            report("system: text-to-speech did not start, skipped")
            return
        }
        tts.language = Locale.US
        report("system: engine ${tts.defaultEngine}, voice ${tts.voice?.name}")
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) { synchronized(done) { done[utteranceId] }?.complete(true) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) { synchronized(done) { done[utteranceId] }?.complete(false) }
        })
        for ((i, text) in todo) {
            val raw = File(dir, "$i.raw.wav")
            val id = "u$i"
            val d = CompletableDeferred<Boolean>()
            synchronized(done) { done[id] = d }
            tts.synthesizeToFile(text, Bundle(), raw, id)
            if (withTimeoutOrNull(20_000) { d.await() } == true && raw.length() > 44) {
                Wav.write(File(dir, "$i.wav"), Wav.read16k(raw), SAMPLE_RATE)
                File(dir, "$i.txt").writeText(text)
            }
            raw.delete()
        }
        tts.shutdown()
        report("system: made ${todo.size} recordings")
    }

    companion object {
        private const val TAG = "Bench"

        private fun ms(startNanos: Long) = (SystemClock.elapsedRealtimeNanos() - startNanos) / 1e6

        /**
         * The offline engines by benchmark name: the model, and whether it is given the home's names as hotwords
         * (`zipformer`; `zipformer-nohot` is the same model without them).
         */
        val OFFLINE = mapOf(
            "tiny" to (ModelCatalog.STT to false),
            "base" to (ModelCatalog.STT_BETTER to false),
            "whisper-tiny" to (ModelCatalog.STT_WHISPER_TINY to false),
            "whisper-base" to (ModelCatalog.STT_WHISPER_BASE to false),
            "whisper-small" to (ModelCatalog.STT_WHISPER_SMALL to false),
            "whisper-distil" to (ModelCatalog.STT_WHISPER_DISTIL to false),
            "parakeet" to (ModelCatalog.STT_PARAKEET to false),
            "zipformer" to (ModelCatalog.STT_ZIPFORMER to true),
            "zipformer-nohot" to (ModelCatalog.STT_ZIPFORMER to false),
        )

        /**
         * Commands for [SampleHome]: TV apps, lights, rooms, groups, scenes, timers, alarms, lists. The first
         * two are the owner's failing case ("opening netflix" was heard as "up netflix").
         */
        val PHRASES = listOf(
            "Opening Netflix",
            "Open Netflix",
            "Put on Crunchyroll",
            "Open YouTube",
            "Put on Disney plus",
            "Open Prime Video",
            "Play Spotify on the TV",
            "Open HBO Max",
            "Turn on the kitchen lights",
            "Turn off the living room",
            "Dim the bedroom to twenty percent",
            "Make the kitchen brighter",
            "Set the floor lamp to fifty percent",
            "Turn off the hallway",
            "Switch on the dining pendant",
            "Turn on the sofa spots",
            "Turn off downstairs",
            "Turn on upstairs",
            "Make the bedside lamp warmer",
            "Turn the kitchen island blue",
            "Turn off the wardrobe",
            "Dim the lights",
            "Activate movie night",
            "Set the dinner scene",
            "Start relax",
            "All lights off",
            "Set a timer for ten minutes",
            "Set a pasta timer for eight minutes",
            "How much time is left on the timer",
            "Cancel the timer",
            "Set an alarm for seven thirty",
            "Remind me to call mum at six",
            "Add milk to the shopping list",
            "What's on the shopping list",
            "Add take out the bins to my to-do list",
            "What time is it",
            "What's the weather tomorrow",
            "Pause the TV",
            "Turn the volume down",
            "Mute the TV",
            "Run the good morning routine",
            "Good night",
        )
    }
}

/** This process's memory: resident (RSS) now and at its peak, from the kernel, and proportional (PSS) from Android. */
internal data class Memory(val rssMb: Long, val peakMb: Long, val pssMb: Long) {
    override fun toString() = "RSS $rssMb MB (peak $peakMb MB), PSS $pssMb MB"

    companion object {
        fun now(): Memory {
            val status = runCatching { File("/proc/self/status").readLines() }.getOrDefault(emptyList())
            fun kb(key: String) = status.firstOrNull { it.startsWith("$key:") }?.filter(Char::isDigit)?.toLongOrNull() ?: 0
            return Memory(kb("VmRSS") / 1024, kb("VmHWM") / 1024, android.os.Debug.getPss() / 1024)
        }

        /** Starts the peak (VmHWM) afresh, so it measures one engine; ignored where the kernel does not allow it. */
        fun resetPeak() {
            runCatching { File("/proc/self/clear_refs").writeText("5") }
        }
    }
}

/** The tablet's language as the app would ask for it. */
private object SpeechEngineLanguage {
    fun current(): String = dev.privateassistant.app.voice.SpeechEngine.language()
}

/** Mono 16-bit PCM WAV files. */
internal object Wav {
    fun write(file: File, samples: FloatArray, rate: Int) {
        val data = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        data.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVE".toByteArray())
        data.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        data.put("data".toByteArray()).putInt(samples.size * 2)
        for (s in samples) data.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
        file.writeBytes(data.array())
    }

    /** Reads a PCM16 WAV of any rate and channel count as 16 kHz mono. */
    fun read16k(file: File): FloatArray {
        val bytes = file.readBytes()
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        var channels = 1
        var rate = SAMPLE_RATE
        var dataStart = -1
        var dataSize = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4)
            val size = b.getInt(pos + 4)
            if (id == "fmt ") {
                channels = b.getShort(pos + 10).toInt()
                rate = b.getInt(pos + 12)
            } else if (id == "data") {
                dataStart = pos + 8
                // Streamed writers leave the size at 0 or -1.
                dataSize = if (size <= 0 || dataStart + size > bytes.size) bytes.size - dataStart else size
                break
            }
            pos += 8 + size + (size and 1)
        }
        check(dataStart > 0) { "no data in ${file.name}" }
        val frames = dataSize / 2 / channels
        val mono = FloatArray(frames) { f ->
            var sum = 0f
            for (c in 0 until channels) sum += b.getShort(dataStart + (f * channels + c) * 2) / 32768f
            sum / channels
        }
        return if (rate == SAMPLE_RATE) mono else resample(mono, rate, SAMPLE_RATE)
    }

    /** Linear interpolation after a short moving-average low-pass when going down in rate. */
    fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
        if (from == to) return input
        val src = if (to < from) {
            val w = 2
            FloatArray(input.size) { i -> var s = 0f; var n = 0; for (k in i - w / 2..i + w / 2) if (k in input.indices) { s += input[k]; n++ }; s / n }
        } else input
        val n = (src.size.toLong() * to / from).toInt()
        return FloatArray(n) { i ->
            val x = i.toDouble() * from / to
            val j = x.toInt()
            val f = (x - j).toFloat()
            val a = src[j.coerceAtMost(src.size - 1)]
            val c = src[(j + 1).coerceAtMost(src.size - 1)]
            a + (c - a) * f
        }
    }
}

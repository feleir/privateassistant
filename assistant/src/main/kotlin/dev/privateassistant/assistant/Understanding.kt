package dev.privateassistant.assistant

import dev.privateassistant.core.i18n.Languages
import dev.privateassistant.nlu.JointNlu
import java.io.File
import java.io.InputStream

/** What a sentence asks for, as read by the command model: an intent, its slots and how sure it is. */
data class Reading(
    val intent: String,
    /** 0-1: the least certain of the intent and slot decisions. */
    val confidence: Float,
    /** Slot name → words from the sentence, e.g. "target" → "kitchen lights", "level" → "forty percent". */
    val slots: Map<String, String> = emptyMap(),
)

/**
 * The step that reads a sentence before anything acts on it. The app and the evaluation use
 * [ModelUnderstanding]; tests can supply a fake. Returning null means "no reading": the sentence
 * goes to the language model. [table] turns a reading into a tool call.
 */
interface Understanding {
    val table: IntentTable

    fun read(utterance: String): Reading?
}

/**
 * Loads the real [Understanding] on first use (or when [preload] is called from a background
 * thread). If loading fails, nothing is read and every sentence goes to the language model.
 */
class LazyUnderstanding(load: () -> Understanding) : Understanding {
    private val delegate = lazy { runCatching(load) }

    /** Loads now; call from a background thread at startup so the first request does not wait. */
    fun preload(): Boolean {
        val loaded = delegate.value.getOrNull() ?: return false
        // A few readings let the runtime compile the hot loops before anyone speaks.
        repeat(5) { loaded.read("turn on the kitchen lights") }
        return true
    }

    /**
     * Why the load failed, once it has been tried and failed; null before the first load and after a good one. Reading
     * it never starts a load. For the log: the app writes its type only.
     */
    val failure: Throwable? get() = if (delegate.isInitialized()) delegate.value.exceptionOrNull() else null

    /**
     * The loaded model's table. After a failed load it throws that failure: callers read it only once [read] has given a
     * reading, which a failed load never does.
     */
    override val table: IntentTable get() = delegate.value.getOrThrow().table

    override fun read(utterance: String): Reading? = delegate.value.getOrNull()?.read(utterance)
}

/**
 * Remembers the last [capacity] readings, so a sentence read while choosing among the recogniser's alternatives
 * ([Assistant.choose]) is not read again when it is handled. Readings depend only on the words, so this changes no
 * answer. Thread-safe.
 */
class RecentReadings(private val delegate: Understanding, private val capacity: Int = 8) : Understanding {
    private val recent = object : LinkedHashMap<String, Reading?>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Reading?>?) = size > capacity
    }

    override val table: IntentTable get() = delegate.table

    override fun read(utterance: String): Reading? {
        synchronized(recent) { if (recent.containsKey(utterance)) return recent[utterance] }
        val reading = delegate.read(utterance)
        synchronized(recent) { recent[utterance] = reading }
        return reading
    }
}

/**
 * The trained intent and slot model (nlu module) plus its intent → tool table, loaded from the
 * files `nlu/train/export.py` writes: model.bin, vocab.txt and intents.json.
 */
class ModelUnderstanding(private val nlu: JointNlu, override val table: IntentTable) : Understanding {
    override fun read(utterance: String): Reading? {
        if (utterance.isBlank()) return null
        val r = nlu.parse(utterance)
        // A sentence longer than the model reads is not a simple command.
        if (r.truncated) return null
        return Reading(r.intent, r.confidence, r.slots)
    }

    companion object {
        /** [open] returns the named file (model.bin, vocab.txt or intents.json), e.g. from Android assets. */
        fun load(open: (String) -> InputStream): ModelUnderstanding {
            val nlu = JointNlu.load(open("model.bin"), open("vocab.txt"))
            val table = IntentTable.parse(open("intents.json").use { it.readBytes().decodeToString() })
            return ModelUnderstanding(nlu, table)
        }

        fun load(dir: File): ModelUnderstanding = load { name -> File(dir, name).inputStream() }

        /**
         * The model files on a development machine: the `nlu.model` system property (set by the
         * Gradle test and evaluation tasks), else the default language pack's folder above the working directory:
         * `nlu/assets/<nlu>`, with `<nlu>` from its pack.properties (`nlu/en`, so `nlu/assets/nlu/en`).
         */
        fun findModelDir(): File? {
            System.getProperty("nlu.model")?.let { File(it) }?.takeIf { File(it, "model.bin").exists() }?.let { return it }
            val folder = "nlu/assets/" + (Languages.DEFAULT.nluAssets ?: return null)
            var dir: File? = File(System.getProperty("user.dir") ?: return null).absoluteFile
            while (dir != null) {
                val candidate = File(dir, folder)
                if (File(candidate, "model.bin").exists()) return candidate
                dir = dir.parentFile
            }
            return null
        }

        private val shared: ModelUnderstanding? by lazy { findModelDir()?.let { load(it) } }

        /** One loaded copy per process for tests and evaluation; null when the files cannot be found. */
        fun shared(): ModelUnderstanding? = shared
    }
}

package dev.privateassistant.core.i18n

import java.io.InputStream
import java.util.Locale
import java.util.Properties

/**
 * The files a language pack holds, all under `lang/<tag>/` in `core`'s resources (docs/ADDING-A-LANGUAGE.md
 * §2.1). English has every one of them, so every pack needs them all (`LanguagePackTest` checks that). Read them
 * with [LanguagePack.text] and [LanguagePack.properties]; everything is UTF-8.
 */
enum class PackFile(val fileName: String) {
    /** The pack's identity and where its models are: [LanguagePack.KEYS]. */
    PACK("pack.properties"),

    /**
     * Phase 0.4: every sentence the tools and the assistant say, `key=text` with `{name}`, `{n, plural, …}` and
     * `{x, select, …}` placeholders (docs/ADDING-A-LANGUAGE.md §2.1), read by `core/.../i18n/Replies.kt` through [LanguagePack.properties].
     */
    REPLIES("replies.properties"),

    /**
     * Phase 0.6: words that turn a value the model already picked out into data (docs/ADDING-A-LANGUAGE.md §2.1): number and clock words,
     * durations, days, date patterns, slot values, name fillers, kitchen aliases, the reminders' "my" to "your". One
     * JSON object; each top-level key is one table. Its shape is [ValueWords], read through [Words].
     */
    VALUES("values.json"),

    /** Phase 0.6: the guards' words (`ReplyGuard`, `LookupGuard`, `ActionVeto`): [GuardWords], read through [Words]. */
    GUARDS("guards.json"),

    /**
     * Phase 0.6b: the parts of the models' prompts a language translates (the talker's reply and lookup instructions and
     * examples, FunctionGemma's time line and request, a general model's instructions), `key=text` with `{name}`
     * placeholders, read through [Prompts]. The labels the code reads back stay in code, the same for every language.
     */
    PROMPTS("prompts.properties"),

    /** Phase 0.6: lookups: the ranking's function words and endings, the summary's abbreviations: [LookupWords]. */
    LOOKUP("lookup.json"),

    /** Phase 0.6: the recogniser's command hints and the wake word's carrier sentences: [SpeechWords]. */
    SPEECH("speech.json"),
}

/**
 * The models a pack names in [PackFile.PACK] as `models.<key>=<id>[, <id>…]`: ids from the app's `ModelCatalog`, the
 * default first (phase 0.7, §2.6). The voice-detection model is the same for every language, so it has no role.
 */
enum class ModelRole(val key: String) {
    /** The wake-word model. */
    WAKE("wake"),

    /** The offline recogniser (Moonshine for English); the bundled one first, then optional ones. */
    SPEECH("speech"),

    /** Piper voices; the bundled one first. */
    VOICE("voice"),

    /** The command tier (FunctionGemma). */
    COMMAND("command"),

    /** The talker. */
    TALKER("talker"),
}

/**
 * One language: its identity here, its data in `lang/<tag>/` ([PackFile]). There is one pack per language and one model
 * set per pack, and a tablet uses one pack at a time, the one [dev.privateassistant.core.HomeConfig.language] names
 * ([Languages.of]). Packs are made by [Languages] from [PackFile.PACK]; see docs/ADDING-A-LANGUAGE.md §1 and §2.
 *
 * What later steps read from here:
 * - **0.3** (screens): nothing; Android picks `values-<lang>/strings.xml` from the app locale, set from [locale] in 1.2.
 * - **0.4** (replies): `properties(PackFile.REPLIES)`.
 * - **0.5** (dates, numbers): [locale], through `ClockFormat`. English's is [Locale.ENGLISH], as before.
 * - **0.6** (words, lookups, speech): [Words.of] reads `values.json`, `guards.json`, `lookup.json` and `speech.json`;
 *   0.6b: [Prompts.of] reads `prompts.properties`.
 * - **0.7** (models, speech): [models] (the app's `LanguageModels`), [nluAssets] (AppGraph's command model) and
 *   [recognizerTag].
 */
class LanguagePack private constructor(
    /** The BCP 47 tag, canonical (`en`, `es-ES`); also the pack's folder name. */
    val tag: String,
    /** The language's name in itself ("English", "Español"), as the language choice shows it. */
    val name: String,
    /** The recogniser's tag when the tablet's own region does not apply ([recognizerTag]). */
    private val recognizer: String,
    /**
     * The models per role, as ids in the app's `ModelCatalog`, the default first (phase 0.7, §2.6), resolved there by
     * `LanguageModels`. English's: `wake`; `stt`, `stt-better`; the four Piper voices; `command`; `talker`.
     */
    val models: Map<ModelRole, List<String>>,
    /**
     * The command model's folder in the app's assets, `nlu/<tag>` (phase 0.7, §2.6): `nlu/en` for English, which is
     * `nlu/assets/nlu/en` in the repository. Null only for a pack that names none, which LanguagePackTest refuses.
     */
    val nluAssets: String?,
    private val open: (String) -> InputStream?,
) {
    /** For writing dates and numbers (phase 0.5, through `ClockFormat`) and, from phase 1.2, the screens' language. */
    val locale: Locale = Locale.forLanguageTag(tag)

    /** Where the pack's files are on the class path. */
    val folder: String get() = "$ROOT/$tag"

    /**
     * The tag the speech recogniser is asked for: the tablet's own region when the tablet is set to this language
     * ("en-GB" on a British tablet), otherwise the pack's (`recognizer` in [PackFile.PACK]: "en-US" for English).
     */
    fun recognizerTag(tablet: Locale = Locale.getDefault()): String =
        if (tablet.language == locale.language && tablet.country.isNotEmpty()) "${tablet.language}-${tablet.country}" else recognizer

    /** The text of one of the pack's files, or null when the pack does not have it. */
    fun text(file: PackFile): String? = open("$folder/${file.fileName}")?.use { it.readBytes().toString(Charsets.UTF_8) }

    /** A `.properties` file of the pack read as UTF-8 (not Java's default Latin-1), or null when the pack does not have it. */
    fun properties(file: PackFile): Map<String, String>? {
        require(file.fileName.endsWith(".properties")) { "${file.fileName} is not a properties file" }
        return text(file)?.let(::readProperties)
    }

    override fun toString(): String = "LanguagePack($tag)"

    companion object {
        /** The folder of all packs on the class path (`core/src/main/resources/lang`). */
        const val ROOT = "lang"

        private const val MODELS = "models."

        /**
         * The keys [PackFile.PACK] may have. Later steps add theirs here (0.6 or 0.7: the default wake phrase, the
         * recogniser's fallback tags) and to every pack.
         */
        val KEYS = setOf("tag", "name", "recognizer", "nlu") + ModelRole.entries.map { MODELS + it.key }

        /** Reads the pack in `lang/<tag>/` from `core`'s resources. */
        fun load(tag: String): LanguagePack {
            val file = "$ROOT/$tag/${PackFile.PACK.fileName}"
            val text = classPath(file) ?: throw IllegalArgumentException("No language pack at $file")
            return parse(tag, text.use { readProperties(it.readBytes().toString(Charsets.UTF_8)) }, ::classPath)
        }

        /** A pack from its [PackFile.PACK] entries; [open] reads its other files by class-path name. Throws if malformed. */
        fun parse(tag: String, entries: Map<String, String>, open: (String) -> InputStream?): LanguagePack {
            require(Locale.forLanguageTag(tag).toLanguageTag() == tag && Locale.forLanguageTag(tag).language.isNotEmpty()) {
                "\"$tag\" is not a canonical BCP 47 tag"
            }
            val unknown = entries.keys - KEYS
            require(unknown.isEmpty()) { "$tag: unknown keys $unknown" }
            fun value(key: String) = entries[key]?.trim()?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("$tag: no $key")
            require(value("tag") == tag) { "$tag: the file says tag=${entries["tag"]}" }
            val recognizer = value("recognizer")
            require(Locale.forLanguageTag(recognizer).language == Locale.forLanguageTag(tag).language) {
                "$tag: the recogniser's tag $recognizer is another language"
            }
            val models = ModelRole.entries.mapNotNull { role ->
                val raw = entries[MODELS + role.key] ?: return@mapNotNull null
                val ids = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                require(ids.isNotEmpty()) { "$tag: ${MODELS + role.key} lists no model" }
                role to ids
            }.toMap()
            return LanguagePack(tag, value("name"), recognizer, models, entries["nlu"]?.trim()?.takeIf { it.isNotEmpty() }, open)
        }

        private fun classPath(name: String): InputStream? = LanguagePack::class.java.classLoader?.getResourceAsStream(name)

        private fun readProperties(text: String): Map<String, String> {
            val p = Properties()
            p.load(text.reader())
            return p.stringPropertyNames().associateWith { p.getProperty(it) }
        }
    }
}

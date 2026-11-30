package dev.privateassistant.app.data

import android.util.Log
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

@Serializable
data class AppSettings(
    val home: HomeConfig = HomeConfig(),
    /** Bluetooth address of the Casambi node used for setup; null until a network is added. */
    val casambiAddress: String? = null,
    val casambiName: String? = null,
    val tvHost: String? = null,
    val tvName: String? = null,
    val tvPaired: Boolean = false,
    /** The TV's network service name, used to find it again when its address changes. */
    val tvServiceName: String? = null,
    /**
     * Settings → TV → "What's playing": read the TV's playback state over its debugging link (docs/TV.md). Off until
     * the household sets it up on the TV.
     */
    val tvPlaybackLink: Boolean = false,
    /** True once the TV has allowed this tablet's debugging key; until then the link opens only when Connect is pressed. */
    val tvPlaybackLinkApproved: Boolean = false,
    /**
     * Only read, to move it: where listening left the box's volume, as older versions kept it here. It now lives in the
     * drivers' store ([dev.privateassistant.app.drivers.TvDuckStore]), which moves a value found here once and sets
     * this back to null. Kept so a duck left by an older version is still restored after the update.
     */
    val tvDuck: dev.privateassistant.app.drivers.TvDuckMemory? = null,
    /**
     * The Samsung TV behind the box (Settings → TV → TV sound, docs/TV.md): volume and mute go to it while it is
     * paired and answering. Its token is kept beside the box's certificate, in `files/drivers/samsung/token`.
     */
    val samsungHost: String? = null,
    val samsungName: String? = null,
    val samsungPaired: Boolean = false,
    /**
     * The paired TV's own uuid from `/api/v2/` (its `duid`), which stays when its address changes: the TV is found
     * again by it ([dev.privateassistant.samsungtv.SamsungTvFollower]). Null for a pairing made before it was kept,
     * until the TV next answers.
     */
    val samsungId: String? = null,
    val samsungModel: String? = null,
    /**
     * Learnt from the TV: whether its UPnP volume and mute follow its remote's keys. With a soundbar on ARC they may
     * report the TV's unused speaker instead; then they are not shown or used. Null until seen.
     */
    val samsungVolumeFollowsKeys: Boolean? = null,
    val samsungMuteFollowsKeys: Boolean? = null,
    /**
     * Settings → Your home → What to watch → "Find what to watch online" (docs/TV.md): look films and series up on
     * Watchmode with the household's own key, which is kept sealed in the no-backup folder
     * ([dev.privateassistant.app.data.ApiKeyVault]), never here. Off by default.
     */
    val watchOnline: Boolean = false,
    /** The country whose streaming services are shown, one of `tv/watch-links.json`'s `countries`. Switzerland until changed. */
    val watchCountry: String = "CH",
    /**
     * Press OK once, about 4 s after a title opens on the TV ([dev.privateassistant.core.watch.WatchOnTv]), for a
     * "Who's watching?" profile screen. Off by default: on a TV without one, OK could start something else.
     */
    val watchPressOk: Boolean = false,
    val voiceEnabled: Boolean = false,
    val wakeWordEnabled: Boolean = true,
    /** Longer phrases are detected more reliably; "hey computer" scored 8 of 8 in testing where "hey home" scored 3 of 8. */
    val wakePhrase: String = ModelCatalog.DEFAULT_WAKE_PHRASE,
    /** 0.0 (triggers easily) – 1.0 (strict). */
    val wakeSensitivity: Float = 0.5f,
    /**
     * Keep the "Teach it your voice" recordings on this tablet (Android's no-backup folder), so teaching it again
     * adds to them. Off by default: then the takes are used once, in memory, and only what was learnt is kept.
     */
    val keepWakeRecordings: Boolean = false,
    /**
     * The "Natural voice" switch from before the voice list: true for the bundled natural voice, false for the
     * tablet's. Decides the voice only while [spokenVoice] is null, and is kept in step with it so an older app reads
     * the nearest choice.
     */
    val neuralVoice: Boolean = true,
    /**
     * The voice that speaks answers, a [dev.privateassistant.app.voice.VoiceChoice] key: `natural:<model id>`,
     * `tablet:<Android voice name>` or `tablet` for the engine's default. Null until a voice is picked in Settings →
     * Voice → Speech; see [dev.privateassistant.app.voice.voiceChoice].
     */
    val spokenVoice: String? = null,
    /** How fast answers are spoken, 1.0 normal: a [dev.privateassistant.app.voice.SpeakingSpeed] rate. */
    val speechRate: Float = 1.0f,
    /** Which recogniser turns speech into text, a [dev.privateassistant.app.voice.SpeechEngine] key. Both run on the tablet. */
    val speechEngine: String = dev.privateassistant.app.voice.SpeechEngine.DEFAULT.key,
    /**
     * The offline recogniser chosen under Settings → Voice → Speech → Other recognisers (a model id: Whisper, Parakeet,
     * the zipformer, or Moonshine Tiny or Base); empty for the automatic choice, Moonshine Base once it is installed and
     * Tiny until then ([dev.privateassistant.app.models.PackModels.recogniser]). It recognises when "open source" is
     * chosen above it, and whenever Android's recogniser fails.
     */
    val offlineSpeech: String = "",
    /** How the screen shows the assistant listening, working and answering: a [dev.privateassistant.app.ui.VoiceFeedbackStyle] key. */
    val voiceFeedback: String = dev.privateassistant.app.ui.VoiceFeedbackStyle.DEFAULT.key,
    /**
     * After a spoken answer, keep listening for a few seconds without the wake phrase for a follow-up
     * ([dev.privateassistant.app.voice.FollowUp]). Settings → Voice → "Listen for a follow-up".
     */
    val followUpEnabled: Boolean = true,
    /**
     * Settings → Voice → Speech → "Let me interrupt it": while the tablet talks, a voice ([interruptBy]: someone talking
     * over it, or the wake phrase at a stricter bar, [dev.privateassistant.app.voice.pipeline.BargeInBar]) or a tap on the
     * answer stops it and starts listening. Off: the microphone stays shut while it talks, and a tap only stops it, as before.
     */
    val interruptEnabled: Boolean = true,
    /**
     * With [interruptEnabled]: what interrupts it by voice, a [dev.privateassistant.app.voice.pipeline.InterruptBy] key
     * ("By speaking", the default, or "Only by the wake phrase"). Files saved before the choice existed have only the
     * switch, and read as by speaking when it is on.
     */
    val interruptBy: String = dev.privateassistant.app.voice.pipeline.InterruptBy.DEFAULT.key,
    /**
     * Settings → Voice → "Keep a list of what I heard (on this tablet only)": the last 50 spoken requests with the
     * recogniser's alternatives and what was done ([dev.privateassistant.app.voice.HeardLog]), for seeing how an accent is
     * heard. Off by default; switching it off deletes the list.
     */
    val keepHeardLog: Boolean = false,
    /**
     * Word replies with the talker (ModelCatalog.TALKER, Qwen3-0.6B, through ModelReplyWriter in
     * assistant/ReplyWriter.kt) instead of the tools' own sentences: for several results, failures and lookups only (a
     * single successful home action, a conversion or a cooking time keeps its tool sentence, and results with outside
     * text are never given to it), and only when its answer passes ReplyGuard within its budget; otherwise the tools'
     * sentences are spoken. Without the talker's file it changes nothing. On, it also keeps the talker loaded.
     * Settings → Tablet & privacy → Advanced → "Word replies with the talker". Off by default (docs/MODEL-PLAN.md, "Reply writer").
     */
    val replyWithSmallModel: Boolean = false,
    /**
     * Answer general questions by looking them up on English Wikipedia (GeneralQuestions): only the question's words
     * are sent. Off, a question gets a decline saying where to switch this on. The first-run wizard asks, with On
     * chosen (the owner's decision, 26 November 2026), and writes the answer ([withLookupChoice]); until then it is
     * false, so a tablet that has not chosen behaves as Off. Settings → Tablet & privacy → Privacy →
     * "Look things up online".
     */
    val lookUpOnline: Boolean = false,
    /**
     * True once the household has chosen On or Off for [lookUpOnline], in the wizard or in Settings. Files saved
     * before the wizard asked hold `"lookUpOnline": false` as a default, not a choice; see [lookupChoicePending].
     */
    val lookupChoiceMade: Boolean = false,
    /** Block language-model light and scene actions whose target the user never named (ActionVeto). */
    val vetoUnnamedTargets: Boolean = true,
    /** True when the weather location was guessed from the time zone rather than measured or typed. */
    val locationApproximate: Boolean = false,
    val onboardingDone: Boolean = false,
    /** Apps shown as large tiles on the Apps screen, in order, as "package/activity". The rest stay under "All apps". */
    val favouriteApps: List<String> = emptyList(),
    /** A theme key, or "auto" for light in daylight and dark otherwise. Automatic is the default so the screen suits the room without anyone opening Settings. */
    val theme: String = "auto",
    /** The dark theme Automatic uses after dark: the last dark theme the household picked. */
    val nightTheme: String = "midnight",
    /** How Home is laid out: a [dev.privateassistant.app.ui.HomeLayout] key. Rooms first until the owner picks another. */
    val homeLayout: String = dev.privateassistant.app.ui.HomeLayout.DEFAULT.key,
    /**
     * Settings → Your home → Units and clock: a [dev.privateassistant.core.ClockStyle] key, "tablet" (like the tablet, the default),
     * "24" or "12". Every clock on screen and every time it says follows it ([dev.privateassistant.core.ClockFormat]).
     */
    val clockFormat: String = dev.privateassistant.core.ClockStyle.DEFAULT.key,
    /** How many times a room card has been tapped; the "Tap the card" hint retires after the first tap. */
    val roomTaps: Int = 0,
    /**
     * When this tablet was first used (epoch millis); 0 until the app records it on its first start.
     * The assistant bar shows an example request only in the first week.
     */
    val firstUseAtMillis: Long = 0L,
    /** Salted PBKDF2 hash of the optional Settings PIN (see diag/Pin.kt); null when no PIN is set. The PIN itself is never stored. */
    val pinHash: String? = null,
    /** "owner/name" of the GitHub repository whose latest release "Check for updates" compares with. */
    val updateRepository: String = "feleir/privateassistant",
) {
    /**
     * Lookups were never chosen: switching them on in Settings before the wizard asked counts as a choice. A tablet
     * set up before the wizard had the step is shown it once (AppRoot); until then it behaves as Off.
     */
    val lookupChoicePending: Boolean get() = !lookupChoiceMade && !lookUpOnline

    /** What the lookup step shows chosen: the household's choice, or On until one is made. */
    val lookupPreselected: Boolean get() = if (lookupChoicePending) true else lookUpOnline

    /** [on] as the household's explicit choice for "Look things up online". */
    fun withLookupChoice(on: Boolean): AppSettings = copy(lookUpOnline = on, lookupChoiceMade = true)
}

/**
 * App settings as one JSON file. Small, human-readable and trivially backed up. Keys of settings that no longer exist
 * (Gemma 4's `answerGeneralQuestions`, `llmUseGpu`, `llmNativeTools`, `llmUrl`) are ignored when read and dropped at
 * the next save.
 *
 * Writes are atomic ([DurableFiles]): a power cut leaves either the old or the new settings.
 * The previous version is kept as `settings.json.bak`. A file that cannot be read falls back to
 * the backup; if both are unreadable the damaged file is kept as `settings.json.corrupt` before
 * the defaults are used, so nothing is silently thrown away.
 *
 * A file that cannot be read, a repair and a save that fail are each logged once at WARN ([warn], tag `Settings`) by
 * the exception's type only: its message can quote the file (addresses, names) or name its path. A missing file
 * replaced by its backup is logged once in a fixed sentence. A save that keeps failing is logged once until a save
 * works again. These are the only lines about loading: [loadProblem] is not logged again by its reader.
 *
 * @param warn where those lines go; Android's log, or a list in tests.
 */
class SettingsStore(private val file: File, private val warn: (String) -> Unit = { Log.w(TAG, it) }) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    // One of Say.Settings' fixed sentences, said in the household's language when read.
    private var problem: (() -> String)? = null

    /**
     * For diagnostics: why the settings were not loaded from the main file at start, or why the last save failed; null
     * when all went well. A fixed sentence ([Say.Settings]), never an exception's message.
     */
    val loadProblem: String? get() = problem?.invoke()

    // The last save failed: the next failure is not logged again.
    private var saveFailing = false

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val value: AppSettings get() = _settings.value

    /**
     * Applies [transform]; when the value changed, writes the file and fsyncs it ([DurableFiles.write]) on the caller's
     * thread, under this store's lock, before returning. A failed write keeps the new value in memory and sets
     * [loadProblem].
     */
    @Synchronized
    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        if (next == _settings.value) return
        _settings.value = next
        try {
            DurableFiles.write(file, json.encodeToString(AppSettings.serializer(), next).toByteArray(Charsets.UTF_8))
            saveFailing = false
        } catch (e: IOException) {
            // Keep running on the in-memory value; the next change tries again.
            problem = { Say.Settings.notSaved() }
            if (!saveFailing) warn("Settings could not be saved (${e.javaClass.name})")
            saveFailing = true
        }
    }

    /** [f]'s settings; null when it is not there or cannot be read ([what] it is, for the log). */
    private fun parse(f: File, what: String): AppSettings? = try {
        if (f.isFile) json.decodeFromString(AppSettings.serializer(), f.readText(Charsets.UTF_8)) else null
    } catch (e: Exception) {
        warn("The settings $what could not be read (${e.javaClass.name})")
        null
    }

    private fun load(): AppSettings {
        val backup = DurableFiles.backupOf(file)
        parse(file, "file")?.let { return it }
        if (!file.exists()) {
            // Never saved, or a power cut between the two renames of a write: the backup is the last good version.
            return parse(backup, "backup")?.also {
                problem = { Say.Settings.restored() }
                warn("The settings file was missing; the backup was used")
            } ?: AppSettings()
        }
        val fromBackup = parse(backup, "backup")
        val corrupt = File(file.parentFile, file.name + ".corrupt")
        corrupt.delete()
        if (!file.renameTo(corrupt)) file.copyTo(corrupt, overwrite = true)
        if (fromBackup != null) {
            problem = { Say.Settings.repaired() }
            // The backup is still read at the next start if this fails.
            runCatching { DurableFiles.write(file, backup.readBytes(), keepBackup = false) }
                .onFailure { warn("The settings file could not be repaired from the backup (${it.javaClass.name})") }
            return fromBackup
        }
        val kept = corrupt.name
        problem = { Say.Settings.kept(kept) }
        return AppSettings()
    }

    private companion object {
        const val TAG = "Settings"
    }
}

/**
 * String key/value persistence for the drivers (network keys, certificates), one file per key.
 * Written like [SettingsStore]: atomically, with the previous value kept as `<key>.bak`.
 */
class FileKeyValueStore(private val dir: File) {
    init {
        dir.mkdirs()
    }

    private fun fileFor(key: String) = File(dir, key.replace(Regex("[^A-Za-z0-9._-]"), "_"))

    @Synchronized
    fun get(key: String): String? {
        val f = fileFor(key)
        if (f.isFile) return f.readText(Charsets.UTF_8)
        // Only after a power cut between the two renames of a write.
        return DurableFiles.backupOf(f).takeIf { it.isFile }?.readText(Charsets.UTF_8)
    }

    @Synchronized
    fun put(key: String, value: String?) {
        val f = fileFor(key)
        if (value == null) {
            f.delete()
            DurableFiles.backupOf(f).delete()
        } else {
            DurableFiles.write(f, value.toByteArray(Charsets.UTF_8))
        }
    }
}

/** Crash-safe file replacement: temp file, fsync, rename, check, with the previous version kept as a backup. */
object DurableFiles {
    fun backupOf(file: File) = File(file.parentFile, file.name + ".bak")

    /**
     * Replaces [file] with [bytes]. The data is on the disk before the rename, so after a power cut
     * the file holds either the old or the new content. With [keepBackup] the old content is
     * moved to [backupOf] first.
     * @throws IOException if the data could not be written or a rename failed.
     */
    fun write(file: File, bytes: ByteArray, keepBackup: Boolean = true) {
        val dir = file.absoluteFile.parentFile ?: throw IOException("No directory for $file")
        dir.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (tmp.length() != bytes.size.toLong()) throw IOException("Short write to ${tmp.name}")
        if (keepBackup && file.isFile) {
            Files.move(file.toPath(), backupOf(file).toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            throw IOException("Could not replace ${file.name}: ${e.message}", e)
        }
        if (!file.isFile || file.length() != bytes.size.toLong()) throw IOException("${file.name} was not replaced")
        syncDirectory(dir)
    }

    /** Makes the renames themselves durable. Not every platform can open a directory; then the rename is merely atomic. */
    private fun syncDirectory(dir: File) {
        runCatching { FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) } }
    }
}

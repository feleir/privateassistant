package dev.privateassistant.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.privateassistant.app.data.AndroidLauncherApps
import dev.privateassistant.app.data.AppIcons
import dev.privateassistant.app.data.AppListCache
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.LauncherAppList
import dev.privateassistant.app.data.LocationDetector
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.data.WeatherCache
import dev.privateassistant.app.drivers.CasambiController
import dev.privateassistant.app.drivers.PlaybackGuess
import dev.privateassistant.app.drivers.TvController
import dev.privateassistant.app.llm.AssistantLanguageModel
import dev.privateassistant.app.llm.LiteRtCache
import dev.privateassistant.app.llm.LiteRtLlmEngine
import dev.privateassistant.app.models.PackModels
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelManager
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.app.models.ModelText
import dev.privateassistant.app.routines.RoutinesFeature
import dev.privateassistant.app.time.TimeAndLists
import dev.privateassistant.app.voice.AndroidSpeech
import dev.privateassistant.app.voice.Dictation
import dev.privateassistant.app.voice.DictationSource
import dev.privateassistant.app.voice.HeardLog
import dev.privateassistant.app.voice.VoiceRestart
import dev.privateassistant.app.voice.Speaker
import dev.privateassistant.app.voice.keepVoiceLoaded
import dev.privateassistant.app.voice.SpeakingSpeed
import dev.privateassistant.app.voice.speechRoute
import dev.privateassistant.app.voice.voiceChoice
import dev.privateassistant.app.voice.SpeechHints
import dev.privateassistant.app.voice.SpeechTestPrompts
import dev.privateassistant.app.voice.SpeechTestRecorder
import dev.privateassistant.app.voice.SpeechTestStore
import dev.privateassistant.app.voice.VoiceController
import dev.privateassistant.app.voice.wake.PersonalWakeStore
import dev.privateassistant.app.voice.wake.WakeTeacher
import dev.privateassistant.app.weather.WeatherFeature
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.CompactFormat
import dev.privateassistant.assistant.GeneralQuestions
import dev.privateassistant.assistant.LazyUnderstanding
import dev.privateassistant.assistant.Article
import dev.privateassistant.assistant.ModelLookupAnswerer
import dev.privateassistant.assistant.ModelReplyWriter
import dev.privateassistant.assistant.ModelUnderstanding
import dev.privateassistant.assistant.RecentReadings
import dev.privateassistant.assistant.WikipediaSearch
import dev.privateassistant.core.AllowlistHttp
import dev.privateassistant.core.watch.WatchmodeClient
import dev.privateassistant.app.data.AndroidKeystoreCipher
import dev.privateassistant.app.data.ApiKeyVault
import dev.privateassistant.app.data.KeyCipher
import dev.privateassistant.app.watch.WatchVoice
import dev.privateassistant.app.watch.WhatToWatch
import dev.privateassistant.core.ClockFormat
import dev.privateassistant.core.ClockStyle
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.Home
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.KitchenTools
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.NewsProvider
import dev.privateassistant.core.NewsTool
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.ToolSpec
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvApps
import dev.privateassistant.core.TvStatusTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherReport
import dev.privateassistant.core.WeatherTool
import dev.privateassistant.core.WhatToWatchTool
import dev.privateassistant.core.i18n.Languages
import dev.privateassistant.core.i18n.Replies
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.jsonArgs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import dev.privateassistant.llamacpp.LlamaCppEngine
import java.io.File
import kotlin.math.roundToInt

/**
 * What the process that builds the graph allows it: the app's own ([App.graphOptions]) or the JVM tests' (TestApp).
 *
 * @param startDrivers whether the Casambi, Android TV and Samsung drivers start at once (connect, reconnect, search
 *   for networks). Off in the JVM tests, so no test ever reaches a real light or TV; they are still added to the home.
 * @param online read for every request by both of [AppGraph]'s doors to the internet ([AllowlistHttp]): false
 *   refuses every host, as with no network. The JVM tests answer false, so a screenshot never shows the real weather
 *   or a town found from the computer's time zone.
 */
class GraphOptions(
    val startDrivers: Boolean,
    val online: () -> Boolean,
    /**
     * What seals the household's Watchmode key ([ApiKeyVault]): the Android Keystore in the app; a fake in the JVM tests,
     * where Robolectric has no Keystore.
     */
    val keyCipher: () -> KeyCipher = { AndroidKeystoreCipher(ApiKeyVault.WATCHMODE_ALIAS) },
)

/**
 * Everything long-lived in the app, built once. Plain constructor wiring instead of a DI framework.
 *
 * It is the wiring root: features live in their own classes and are given what they use, never the graph
 * ([WeatherFeature] the forecast, [NetworkWatch] the network, [LocationPolicy] the weather location, [RoutinesFeature]
 * routines and wall switches). What stays here is the wiring itself, model residency (which language models and voice
 * are kept loaded, and when: [keepCommandTierLoaded], [keepTalkerLoaded], [keepVoicePreloaded], [warmTalker]) and
 * the touch UI's light and scene actions. The graph keeps delegating properties ([weather], [detectLocation] and the
 * others) so the screens and tests read one place.
 *
 * Construction order: every property is declared above `init` (the rule there), and each one only after what it
 * reads at construction; what a class reads later (a lambda, a flow collected from its own start) may come after it.
 *
 * Process-wide state it depends on, in the order it is set:
 * - `Languages.current` (and with it `Replies.current`, `Words.current` and `Prompts.current`) is set by `Languages.use`
 *   when [language] is built, right after [settings]: everything built below it reads the household's pack.
 * - [ClockFormat.current] is the default `ClockFormat()` until the first line of `init`, which sets it from
 *   [clockFormat]; it is kept equal to that on every change of the setting.
 */
class AppGraph(context: Context, private val options: GraphOptions) {
    private val appContext: Context = context.applicationContext ?: context
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // A file that could not be read, or was replaced by its backup, is logged once by SettingsStore itself.
    val settings = SettingsStore(File(context.filesDir, "settings.json"))

    /**
     * The household's language pack, read at start (docs/ADDING-A-LANGUAGE.md §1 and §2.1): the replies the tools and the assistant
     * say ([Replies.current], §2.4), the word tables (Words.current, §2.5), the locale dates and decimals are written in
     * ([ClockFormat]) and the recogniser's tag. English is the only pack so far.
     */
    private val language = Languages.of(settings.value.home.language).also { Languages.use(it) }

    /**
     * The household language's models (docs/ADDING-A-LANGUAGE.md §2.4–2.6): the ids its pack.properties lists, from [ModelCatalog],
     * with voice detection. Every model the app downloads, checks or loads is chosen through this.
     */
    val packModels = PackModels.of(language)

    private fun clockFormatFor(key: String) =
        ClockFormat(ClockStyle.fromKey(key), tabletUses24Hour = { android.text.format.DateFormat.is24HourFormat(appContext) }, pack = language)

    private val _clockFormat = MutableStateFlow(clockFormatFor(settings.value.clockFormat))

    /**
     * Settings → Your home → Units and clock as the formatter every clock on screen and every spoken time uses. The screens read it
     * through LocalClockFormat; core's sentences (alarms, reminders, routines, "what time is it") read
     * [ClockFormat.current], kept equal to it. "Like the tablet" asks Android each time a time is written, so a change in
     * the tablet's own settings shows at the next minute.
     */
    val clockFormat: StateFlow<ClockFormat> = _clockFormat.asStateFlow()

    private val driverStore = FileKeyValueStore(File(context.filesDir, "drivers"))

    val models = ModelManager(
        File(context.filesDir, "models"), scope, context.assets,
        appVersionCode = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode,
        text = ModelText.of(context.resources),
        specs = packModels.all,
    )

    val home = Home(scope, settings.value.home)
    val casambi = CasambiController(context, driverStore, settings, scope)

    /**
     * Whether the internet is reachable (the lookups) and when the network comes back (the weather, and the TV, looked
     * for at once). Watching starts with the weather.
     */
    private val network = NetworkWatch(appContext)
    val tv = TvController(context, settings, driverStore, scope, networkBack = network.back)

    /** What the play/pause buttons show right after a tap, until the TV reports (docs/TV.md). */
    val tvGuess = PlaybackGuess(scope, home.devices.map { all -> all.firstOrNull { it.kind == DeviceKind.TV }?.state?.playback })

    /**
     * Light commands from the touch UI: shown at once, confirmed by the lights' report, and shown on the
     * card as "Didn't respond" when they don't take. Home reads [LightRequests.devices], not [Home.devices].
     */
    val lightRequests = LightRequests(scope, home.devices) { id, command -> home.execute(id, command) }

    /** Hosts information lookups may reach: the weather service plus the user's own news feeds. */
    val allowedHosts: Set<String>
        get() = AllowlistHttp.WEATHER_HOSTS + settings.value.home.newsFeeds.mapNotNull { AllowlistHttp.hostOf(it) }

    private val http = AllowlistHttp({ if (options.online()) allowedHosts else emptySet() })
    val weatherProvider = WeatherProvider(http)
    private val newsProvider = NewsProvider(http)
    val timers = TimerManager(scope, TimeAndLists.timerStore(context), clock = AppClock::millis)
    // Alarms, reminders, shopping and to-do lists (app/time/), and the tools for them.
    val timeAndLists = TimeAndLists(context, scope, timers)
    val location = LocationDetector(context, weatherProvider)

    /** Sets the weather location automatically ([detectLocation]). */
    private val locationPolicy = LocationPolicy(settings, location::hasPermission, location::detect, scope, ::report)

    /**
     * The forecast on show (weather/WeatherFeature.kt), kept fresh once it is started in `init`. Built before the
     * routines, which read its sun times.
     */
    private val weatherFeature = WeatherFeature(settings, weatherProvider, WeatherCache(File(context.filesDir, "weather.json")), network, scope)

    /** The forecast on show ([WeatherFeature.weather]). */
    val weather: StateFlow<WeatherReport?> = weatherFeature.weather

    /** When [weather] arrived ([WeatherFeature.fetchedAt]). */
    val weatherFetchedAt: StateFlow<Long?> = weatherFeature.fetchedAt

    /** A forecast request failed, until one succeeds ([WeatherFeature.failed]). */
    val weatherFailed: StateFlow<Boolean> = weatherFeature.failed

    private val launcherSource = AndroidLauncherApps(context)

    /** Icons for the Apps page, decoded in the background at the size of its large tiles. */
    val appIcons = context.resources.displayMetrics.let { metrics ->
        AppIcons(sizePx = (112 * metrics.density).roundToInt().coerceIn(96, 256)) { app -> launcherSource.icon(app, metrics.densityDpi) }
    }

    /**
     * The apps the Apps page shows: read at start, kept in memory and up to date as apps are installed,
     * removed or updated, with the names kept on disk for a cold start. The page never waits for Android.
     */
    val launcherApps = LauncherAppList(
        launcherSource, AppListCache(File(context.filesDir, "launcher-apps.json")), context.packageName, scope,
        onPackageChanged = appIcons::forget,
    )

    // Routines and wall switches: routines/RoutinesFeature.kt. Built before the tools it runs through.
    val routines: RoutinesFeature = RoutinesFeature(
        context, scope, home, casambi, settings, timeAndLists.agenda,
        weather = weatherFeature.weather, runTool = { call -> tools.invoke(call) }, showProblem = ::report,
    )

    /**
     * What to watch (docs/TV.md): films and series looked up on Watchmode with the household's own key, sealed in the
     * no-backup folder, and opened on the TV box by app link. Its own door to the internet, open to Watchmode alone and
     * only while "Find what to watch online" is on; the key goes in a header, and the log has the host and status only.
     */
    val whatToWatch = WhatToWatch(
        settings = settings,
        vault = ApiKeyVault(ApiKeyVault.watchmodeFile(context.noBackupFilesDir), options.keyCipher),
        home = home,
        sourcesDir = File(context.noBackupFilesDir, "watchmode/sources"),
        scope = scope,
        online = { network.validated() },
        http = AllowlistHttp(
            { if (options.online() && settings.value.watchOnline) setOf(WatchmodeClient.HOST) else emptySet() },
            userAgent = WhatToWatch.userAgent(runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"),
            timeoutMillis = 8_000,
        ),
        log = { line -> Log.i(TAG_WATCH, line) },
        // "Try on TV" watches, read only, which app the box reports in front (TvController.currentPackage).
        inFront = { tv.currentPackage },
    )

    /**
     * What to watch by voice (docs/TV.md): handles non-YouTube `search_tv` calls when "Find what to watch online" is on,
     * shows numbered cards on the tablet, and resolves spoken choices before the models run while results are on screen.
     */
    val watchVoice = WatchVoice(settings, whatToWatch, scope)

    val tools = ToolRegistry(
        listOf(
            LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home),
            TimerTool(timers, timeAndLists.agenda), TimeTool(now = AppClock::now), WeatherTool(home, weatherProvider, cachedHome = { weather.value }), NewsTool(home, newsProvider),
            // The saved routines, read for every call and every description, so the prompts name the current ones.
            RunRoutineTool(routines.engine) { routines.store.value },
            // Unit conversions, cooking times and food safety (core/Kitchen.kt). The command model does not call them;
            // FunctionGemma learned the first two in data v3 and food_safety in data v5 (first shipped in v6), so the short
            // prompt, which names no tools, does not list them. All three only answer: they change nothing in the home.
        ) + timeAndLists.tools + KitchenTools.all { settings.value.home.measurement } + listOf(
            // Search on the TV (YouTube, or What to watch when switched on), what the TV is doing (data v7), and
            // browsing popular/new streaming picks (data v8; docs/TV.md).
            SearchTvTool(home, catalogue = watchVoice::searchFromTool), TvStatusTool(home),
            WhatToWatchTool(home, browse = watchVoice::browseFromTool),
        ),
    )

    /**
     * The tools the command tier is given: those its file was trained on (ModelSpec.commandData, ToolSpec.firstCommandData).
     * The shipped v6 file never sees `search_tv` or `tv_status`; its short prompt names no tools, so it is byte for byte
     * what v6 was trained on either way (PromptsGoldenTest), and its answers are parsed against this list only.
     */
    private fun commandTierTools(): List<ToolSpec> = tools.specsFor(packModels.commandTier.commandData)

    /** The remote panel's "Search YouTube" and What to watch's "Search YouTube for this": always YouTube directly. */
    suspend fun searchOnTv(query: String): ToolResult =
        tools.invoke(ToolCall(SearchTvTool.NAME, jsonArgs("query" to query, "app" to "YouTube")))

    /**
     * The command tier (docs/MODEL-PLAN.md, "In the app"): FunctionGemma 270M ([PackModels.commandTier], [ModelCatalog.COMMAND_TIER] for English) fine-tuned on
     * the compact format, for what the command model passes on. It is the only language model that picks tools; the
     * talker (below) only words answers. Loaded at start and kept loaded, never released for idleness. Its file was
     * converted with a 1,024-token KV cache and four prefill sizes; its answers are a few command lines (2-21 tokens).
     * The tablet timings so far are for earlier files of the same layout (v2, v4); the shipped v6 file is not benchmarked
     * yet (docs/MODEL-PLAN.md, "Measure on the tablet").
     */
    private val commandTierEngine = LiteRtLlmEngine(
        modelFile = { models.path(packModels.commandTier).takeIf { models.isReady(packModels.commandTier) } },
        // Its 273 MB weight cache in the no-backup folder, which Android does not clear (a rebuild peaks at ~1 GB).
        cacheDir = LiteRtCache.dir(context.noBackupFilesDir),
        // CPU only, never released for idleness, 1,024-token context and 128-token answers: the engine's defaults
        // (LiteRtSettings). Its short prompt is its instructions: a renamed light replaces the processed ones.
        tag = "CommandTier",
    )

    /**
     * The talker (docs/TALKER.md): Qwen3-0.6B under llama.cpp, beside FunctionGemma. It only rewrites what it is given:
     * a looked-up Wikipedia summary into a short answer, and (when switched on) the tools' sentences into a reply.
     * Loaded at start while either job is on and kept loaded (about 0.76 GB, docs/MEMORY.md); its two sets of instructions are processed
     * once ever and restored from files in under 0.1 s after a restart.
     */
    val talker = LlamaCppEngine(
        modelFile = { models.path(packModels.talker).takeIf { models.isReady(packModels.talker) } },
        stateDir = File(context.filesDir, "llama-state"),
    )

    /** Set by [holdTalkerOff]. */
    private val talkerHeldOff = MutableStateFlow(false)

    /** When the talker last generated its one warming token ([touchTalker]): on loading, and on the wake word ([warmTalker]). */
    @Volatile private var talkerWarmedAt = 0L

    /** Words looked-up answers with the talker when it is installed; the start of the summary otherwise. */
    val lookupAnswerer = ModelLookupAnswerer(talker, budgetMillis = 3_000)

    /**
     * General questions (docs/MODEL-PLAN.md, "In the app"): declined without the internet or with lookups off, else
     * looked up on English Wikipedia with the question text only (one request, two at most), under a User-Agent
     * naming the app and its version (WikipediaSearch.userAgent; no contact until the owner sets one), about 3 s in
     * all. Its own door to the internet, open to Wikipedia alone.
     */
    val generalQuestions = GeneralQuestions(
        online = network::validated,
        lookupsOn = { settings.value.lookUpOnline },
        answerer = lookupAnswerer,
        search = WikipediaSearch(
            AllowlistHttp(
                { if (options.online()) setOf(WikipediaSearch.HOST) else emptySet() },
                userAgent = WikipediaSearch.userAgent(runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"),
                timeoutMillis = 2_500,
            ),
        ),
        // Hits, the hit read, times and the outcome only: never the question, the answer or a title.
        log = { line -> Log.i(TAG_LOOKUP, line) },
    )

    /** FunctionGemma for what the command model passes on, when it is installed (AssistantLanguageModel). */
    val llm = AssistantLanguageModel(commandTier = commandTierEngine, scope = scope, questions = generalQuestions)

    /**
     * How [keepCommandTierLoaded] has the command tier read this home's instructions: [llm]'s prepare. Only a test
     * replaces it, to see what the tier is given (no model file is installed there).
     */
    internal var prepareCommandTier: suspend (systemPrompt: String, tools: List<ToolSpec>) -> Unit = llm::prepare

    /**
     * The reply writer (docs/MODEL-PLAN.md, "Reply writer"): the talker words the tools' results, used only when
     * Settings → Tablet & privacy → Advanced → "Word replies with the talker" is on and its file is installed. It
     * never overlaps a lookup answer: the engine runs one request at a time.
     */
    val replyWriter = ModelReplyWriter(talker, budgetMillis = 2_000)


    /**
     * The small command model shipped in the assets (docs/NLU.md), in the language pack's folder (`nlu` in its
     * pack.properties: `nlu/en` for English); loaded in the background at startup.
     */
    private val nluAssets = checkNotNull(language.nluAssets) { "${language.tag} names no command model folder (nlu in pack.properties)" }
    val understanding = LazyUnderstanding { ModelUnderstanding.load { name -> context.assets.open("$nluAssets/$name") } }

    val assistant = Assistant(
        // Readings made while choosing among the recogniser's alternatives are reused for the request itself.
        home, tools, llm, now = AppClock::now, understanding = RecentReadings(understanding),
        vetoUnnamedTargets = { settings.value.vetoUnnamedTargets },
        replyWriter = { replyWriter.takeIf { settings.value.replyWithSmallModel } },
        // The tool and its argument names only, never the sentence or the target: diagnostics must not carry transcripts or names.
        onVeto = { call, _ -> Log.i(TAG_ASSISTANT, vetoLogLine(call)) },
        // The owner's routine phrases, from the saved routines.
        routines = { routines.store.value },
        // The tools FunctionGemma is given: those its file was trained on (commandTierTools).
        commandData = { packModels.commandTier.commandData },
    )

    val speaker = Speaker(
        context,
        // Read for every answer: a voice chosen in Settings speaks the next one.
        chosen = { settings.value.voiceChoice },
        resolve = { choice -> speechRoute(choice, models::isReady, models::path, packModels) },
        rate = { SpeakingSpeed.spoken(settings.value.speechRate) },
    )

    /**
     * Android's on-device speech recognition, an alternative to Moonshine chosen in Settings → Voice, in the household's
     * language (read at start; English is the only pack so far).
     */
    val androidSpeech = AndroidSpeech(context, language)

    /** The wake phrase as the household says it (Settings → Voice → Teach it your voice); in the no-backup folder, never copied off the tablet. */
    private val wakeStore = PersonalWakeStore(File(context.noBackupFilesDir, "wake"))

    /** Settings → Voice → "Keep a list of what I heard": off by default; in the no-backup folder, never copied off the tablet. */
    val heardLog = HeardLog(File(context.noBackupFilesDir, "heard/heard.json"), enabled = { settings.value.keepHeardLog }, clock = AppClock::millis)

    val voice = VoiceController(
        context, settings, models, speaker, scope,
        packModels = packModels,
        wakeStore = wakeStore,
        // The recogniser's alternatives: while What to watch choices are on screen, prefer one that picks a choice
        // ("two" over "to"); otherwise the command model decides ("Blake" gives way to "play", docs/SPEECH.md).
        choose = { hypotheses, addressed ->
            val watchPick = if (watchVoice.hasActiveChoices()) hypotheses.indexOfFirst { watchVoice.matchesChoice(it.text) } else -1
            if (watchPick >= 0) watchPick else assistant.choose(hypotheses, addressed).index
        },
        heardLog = heardLog,
        // Mute a playing TV while someone is talking to the tablet, and restore it afterwards.
        // The wake phrase with the screen off switches it on and shows the assistant over the lock screen.
        // From the screen saver, the screen saver itself hands over (ClockDream).
        // The wake word (or a tap) also touches the command tier, so a model Android swapped out while idle is back in
        // memory by the time the request is transcribed (AssistantLanguageModel.warm).
        onListeningChanged = { listening ->
            if (listening) {
                llm.warm()
                warmTalker()
            }
            tv.setDucked(listening)
            // "Pause the TV" may follow: what's playing is read every few seconds meanwhile.
            tv.setListening(listening)
            if (listening && ScreenWake.screenOff(context)) ScreenWake.wake(context, "voice")
        },
        modelLoading = llm.loading,
        androidSpeech = androidSpeech,
        speechHints = { withSpokenNames(SpeechHints::build) },
    ) { text ->
        val started = SystemClock.elapsedRealtime()
        // While What to watch results are on screen, resolve a choice (number, ordinal, service, yes/"play it", no)
        // BEFORE the command model or FunctionGemma runs; any other request dismisses the choices and runs normally.
        val watchReply = watchVoice.tryHandle(text)
        if (watchReply != null) {
            Log.i(TAG_ASSISTANT, watchReply.logLine(SystemClock.elapsedRealtime() - started, "watch choice"))
            watchReply
        } else {
            if (watchVoice.hasActiveChoices()) watchVoice.dismiss()
            val reply = assistant.handle(text)
            // What answered (and which language model), the outcome and the tool names only: never the transcript or device names.
            Log.i(TAG_ASSISTANT, reply.logLine(SystemClock.elapsedRealtime() - started, llm.lastTier?.label))
            reply
        }
    }

    val wakeTeacher = WakeTeacher(context, settings, models, voice, speaker, scope, wakeStore, packModels)

    /**
     * Settings → Tablet & privacy → Advanced → Record a speech test: the owner's own voice reading kitchen commands with
     * this home's names, for SpeechBenchmark (docs/TESTING.md). In the no-backup folder, never copied off the tablet.
     */
    val speechTestStore = SpeechTestStore(File(context.noBackupFilesDir, "speech-test"))
    val speechTest = SpeechTestRecorder(voice, speechTestStore, scope) { withSpokenNames(SpeechTestPrompts::build) }

    /**
     * The mic in What to watch's search field: one phrase, recorded and recognised by the voice loop as a request is
     * (on the tablet), with the wake phrase not listened for meanwhile, and only typed into the field: never a request.
     */
    val dictation = Dictation(
        object : DictationSource {
            override fun begin() = voice.beginDictation()
            override suspend fun record() = voice.recordTake()
            override fun finish() = voice.finishTake()
            override fun cancel() = voice.cancelTake()
            override suspend fun recognise(audio: FloatArray) = voice.recognise(audio)
            override fun end() = voice.endTeaching()
            override val problem: String? get() = voice.state.value.problem
        },
        voiceOn = { settings.value.voiceEnabled },
        // As for a request: the TV is turned down while someone speaks to the tablet.
        duck = { tv.setDucked(it) },
    )

    /** Voice back by itself after an update, a reboot or a restart of the process (docs/SPEECH.md). */
    val voiceRestart = VoiceRestart(context, settings)

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Short problems to show the user, e.g. a light that did not respond. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _activeScene = MutableStateFlow<String?>(null)
    /** The scene tapped most recently, until a light is changed by hand. Casambi does not report this itself. */
    val activeScene: StateFlow<String?> = _activeScene.asStateFlow()

    // Every property is declared above init. The scope is Main.immediate, so what init launches can run before init
    // returns, and a property declared below it would still be null or 0 then.
    init {
        ClockFormat.current = _clockFormat.value
        scope.launch {
            settings.settings.map { it.clockFormat }.distinctUntilChanged().collect { key ->
                if (ClockStyle.fromKey(key) != _clockFormat.value.style) {
                    _clockFormat.value = clockFormatFor(key)
                    ClockFormat.current = _clockFormat.value
                }
            }
        }
        if (settings.value.firstUseAtMillis == 0L) settings.update { it.copy(firstUseAtMillis = System.currentTimeMillis()) }
        // TV apps kept by an older version: home screens (Projectivy) out, names made from a package made the catalog's.
        settings.update { s -> TvApps.tidy(s.home.tvApps).let { apps -> if (apps == s.home.tvApps) s else s.copy(home = s.home.copy(tvApps = apps)) } }
        scope.launch(Dispatchers.Default) {
            // Only the type: every sentence then goes to the language model, and this is the one trace of why.
            if (!understanding.preload()) Log.w(TAG_ASSISTANT, "The command model did not load: ${understanding.failure?.javaClass?.simpleName}")
        }
        // A model file copied into place by hand (docs/TESTING.md) is checked once and then counts as installed.
        models.adoptCopied()
        // Models no longer used (Gemma 4 E2B, the old reply writer's Gemma 3 270M and the Lessac voice): their files,
        // if a tablet still has them, are deleted (ModelCatalog.retiredFiles).
        models.removeRetired()
        // LiteRT-LM's caches were kept in the cache folder before they moved to the no-backup one (LiteRtCache).
        scope.launch(Dispatchers.IO) { runCatching { LiteRtCache.deleteAll(context.cacheDir) } }
        keepCommandTierLoaded()
        keepTalkerLoaded()
        keepVoicePreloaded()
        home.addDriver(casambi)
        home.addDriver(tv)
        if (options.startDrivers) {
            casambi.start()
            tv.start()
            // The Samsung TV behind the box, for volume and mute (docs/TV.md); nothing until it is paired.
            tv.sound.start()
        }
        // First run: wait until the Weather step, so nothing is sent before the welcome screen is read.
        if (settings.value.onboardingDone) detectLocation()

        scope.launch { settings.settings.map { it.home }.distinctUntilChanged().collect { cfg -> home.updateConfig { cfg } } }
        // "Keep a list of what I heard" switched off (or never on): nothing of it stays on the tablet.
        scope.launch { settings.settings.map { it.keepHeardLog }.distinctUntilChanged().collect { on -> if (!on) heardLog.clear() } }

        // The forecast loop and the network watch: after the drivers are added, before the routines start.
        weatherFeature.start()

        // Restores saved timers, alarms and reminders, schedules the system alarm and rings what is due.
        timeAndLists.start(speaker)

        routines.start()

        launcherApps.start()
        // Icons for the chosen apps first, then the rest, so the page opens with them in place.
        scope.launch {
            combine(launcherApps.apps.filterNotNull(), appIcons.version) { apps, _ -> apps }.collectLatest { apps ->
                val chosen = settings.value.favouriteApps
                appIcons.warm(apps.sortedBy { app -> chosen.indexOf(app.key).let { if (it < 0) Int.MAX_VALUE else it } })
            }
        }

        // Voice starts working as soon as its last model finishes downloading.
        scope.launch {
            models.states.map { s -> packModels.voiceModels.all { s[it.id] == ModelState.Ready } }
                .distinctUntilChanged()
                .collect { ready -> if (ready && settings.value.voiceEnabled) voice.restart() }
        }
    }

    /**
     * Loads the command tier in the background as soon as its file is installed, and reads its instructions again
     * when the home's names change, so a request never waits for either. "Getting ready…" shows only when a request
     * arrives before the load has finished. When the file is removed, the model is released.
     */
    @OptIn(FlowPreview::class)
    private fun keepCommandTierLoaded() {
        scope.launch {
            combine(
                models.states.map { it[packModels.commandTier.id] == ModelState.Ready }.distinctUntilChanged(),
                // The assistant's own instructions for this home, as each request builds them: the names of the
                // lights, rooms, scenes and TV apps, and the routines. A change of routines only starts a new reading:
                // the routines tool reads the store and tools.specs reads the tools again, so the short prompt below
                // names the new list (CommandTierRoutinesTest).
                combine(home.devices, home.config, routines.store.routines) { devices, config, _ -> Assistant.systemPrompt(devices, TvApps.promptNames(config.tvApps)) },
            ) { ready, prompt -> if (ready) prompt to CompactFormat.shortPrompt(prompt, commandTierTools()) else null }
                .distinctUntilChangedBy { it?.second }
                // Devices arrive one driver at a time at start: read the instructions once they have settled.
                .debounce(COMMAND_PROMPT_SETTLE_MILLIS)
                .collectLatest { prompt ->
                    try {
                        if (prompt != null) prepareCommandTier(prompt.first, commandTierTools()) else commandTierEngine.unload()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Only the type: the next request loads it, or says what went wrong.
                        Log.w(TAG_ASSISTANT, "Loading the command tier failed: ${e.javaClass.simpleName}")
                    }
                }
        }
    }

    /**
     * For the benchmarks only (LlamaEngineBenchmark, DeviceBenchmark): keeps the app's talker unloaded in this process
     * while [held], so a benchmark's own talker is never measured beside it. Settings are not touched.
     */
    fun holdTalkerOff(held: Boolean) {
        talkerHeldOff.value = held
    }

    /**
     * The talker is loaded while it has a job (lookups on, or replies worded by it) and its file is installed, and its
     * instructions for both jobs are made ready, so the first answer fits its budget; unloaded when neither is on.
     */
    private fun keepTalkerLoaded() {
        scope.launch {
            combine(
                models.states.map { it[packModels.talker.id] == ModelState.Ready },
                settings.settings.map { it.lookUpOnline || it.replyWithSmallModel },
                talkerHeldOff,
            ) { ready, used, held -> ready && used && !held }
                .distinctUntilChanged()
                .collectLatest { wanted ->
                    try {
                        if (wanted) {
                            val info = talker.load()
                            val reply = talker.prepare(ModelReplyWriter.SYSTEM_PROMPT)
                            val lookup = talker.prepare(ModelLookupAnswerer.INSTRUCTIONS)
                            // One token, as on the wake word: the first request after a load took about 1 s longer
                            // on the tablet (its pages are read back in), now paid here instead.
                            talkerWarmedAt = SystemClock.elapsedRealtime()
                            touchTalker()
                            Log.i(TAG_TALKER, "Loaded in ${info.millis} ms; instructions ${reply.source} and ${lookup.source}")
                        } else {
                            // Also when a load is still running: the unload waits for it, so nothing stays loaded.
                            talker.unload()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG_TALKER, "Loading the talker failed: ${e.javaClass.simpleName}")
                    }
                }
        }
    }

    /**
     * The answering voice is loaded while voice is on, in the background a few seconds after it is wanted, so the
     * first answer after a start does not wait for it (2.8 s for Cori on the tablet). A voice chosen in Settings
     * replaces it; voice off releases it (docs/SPEECH.md, "Voices").
     */
    private fun keepVoicePreloaded() {
        scope.launch {
            val wanted = combine(settings.settings.map { it.voiceEnabled to it.voiceChoice }, models.states) { (on, choice), _ ->
                if (on) speechRoute(choice, models::isReady, models::path, packModels) else null
            }
            keepVoiceLoaded(wanted, VOICE_PRELOAD_SETTLE_MILLIS, speaker::preload, speaker::releaseVoice) { Log.w(TAG_SPEAKER, it) }
        }
    }

    /**
     * For the wake word, like [AssistantLanguageModel.warm]: an idle talker is swapped out by Android, and its next
     * answer then waits for its pages. One token from its lookup instructions brings them back while the user is still
     * speaking. At most once every [TALKER_WARM_EVERY_MILLIS]; a request that comes meanwhile waits for it (a few
     * hundred milliseconds at most).
     */
    private fun warmTalker() {
        if (!talker.loaded) return
        val now = SystemClock.elapsedRealtime()
        if (now - talkerWarmedAt < TALKER_WARM_EVERY_MILLIS) return
        talkerWarmedAt = now
        scope.launch {
            runCatching { touchTalker() }
        }
    }

    /** One token from the talker's lookup instructions, which reads its pages back into memory. Its callers handle failures. */
    private suspend fun touchTalker() {
        talker.generate(ModelLookupAnswerer.INSTRUCTIONS, ModelLookupAnswerer.request("hello", Article("", "hello")), maxTokens = 1)
    }

    /**
     * [build] given this home's names as they are now: its devices and set-up, the routines' names and the two lists'
     * spoken names. The recogniser's hints ([SpeechHints]) and the speech test's prompts ([SpeechTestPrompts]) read the same.
     */
    private fun <T> withSpokenNames(build: (devices: List<Device>, config: HomeConfig, routines: List<String>, lists: List<String>) -> T): T =
        build(
            home.devices.value, home.config.value,
            routines.store.routines.value.map { it.name },
            listOf(ListBook.SHOPPING, ListBook.TODO).map { ListBook.spokenName(it) },
        )

    /**
     * Sends a light command from the touch UI to [target] (a light or a group) on behalf of [lights],
     * named [label] in a message. Its result shows on the card, not as a message ([lightRequests]).
     */
    fun sendToLights(target: String, command: Command, lights: Collection<String>, label: String) {
        _activeScene.value = null
        lightRequests.send(target, command, lights, label)
    }

    /**
     * Sets the system alarms again: the earliest timer, alarm or reminder, and the next routine run.
     * Android drops every alarm at a reboot; the boot receiver calls this once the user has unlocked.
     */
    fun rescheduleAlarms() {
        timeAndLists.reschedule()
        routines.reschedule()
    }

    /**
     * Runs a scene or TV command from the touch UI, reporting failures instead of throwing. A scene becomes
     * [activeScene]; a TV command leaves it. Light commands go through [sendToLights], which clears it.
     */
    fun act(deviceId: String, command: Command) {
        if (command is Command.Activate) _activeScene.value = deviceId
        scope.launch {
            try {
                home.execute(deviceId, command)
            } catch (e: CommandException) {
                _messages.tryEmit(e.message ?: Say.Tool.didntWork())
            }
        }
    }

    /**
     * Sets the weather location automatically ([LocationPolicy]). Runs on first start and again once location
     * permission is granted; a place the user typed is never overwritten unless [force] is set.
     */
    fun detectLocation(force: Boolean = false) = locationPolicy.detectLocation(force)

    /** What "All off" switched off, so it can be undone. Device id → brightness. */
    data class LightsSnapshot(val levels: Map<String, Float>)

    /** Switches every light off and returns what was on. A light that doesn't take it says so on its card. */
    fun allOff(): LightsSnapshot {
        val lit = lightRequests.devices.value.filter { it.kind == DeviceKind.LIGHT && it.state.on == true }
        _activeScene.value = null
        lit.forEach { sendToLights(it.id, Command.SetPower(false), setOf(it.id), it.name) }
        return LightsSnapshot(lit.associate { it.id to (it.state.level ?: 1f) })
    }

    fun restore(snapshot: LightsSnapshot) {
        val names = home.devices.value.associate { it.id to it.name }
        snapshot.levels.forEach { (id, level) -> sendToLights(id, Command.SetLevel(level), setOf(id), names[id] ?: Say.Shown.aLight()) }
    }

    /** For previews and screenshot tests only ([WeatherFeature.showForPreview]). */
    fun showWeatherForPreview(report: WeatherReport?, fetchedAtMillis: Long = AppClock.millis(), failed: Boolean = false) =
        weatherFeature.showForPreview(report, fetchedAtMillis, failed)

    fun report(message: String) {
        _messages.tryEmit(message)
    }

    companion object {
        private const val TAG_ASSISTANT = "Assistant"
        private const val TAG_LOOKUP = "Lookup"
        private const val TAG_WATCH = "WhatToWatch"
        private const val TAG_SPEAKER = "Speaker"
        private const val TAG_TALKER = "Talker"

        internal const val COMMAND_PROMPT_SETTLE_MILLIS = 1_500L

        /** The answering voice is preloaded this long after it is wanted: after the start's own work, and after quick changes in the voice list. */
        private const val VOICE_PRELOAD_SETTLE_MILLIS = 3_000L

        /** The talker is warmed on the wake word at most this often: within it, it was just used and is still in memory. */
        private const val TALKER_WARM_EVERY_MILLIS = 2 * 60_000L

        /** The veto's log line: the tool and the names of its arguments, never their values (the user's words and names). */
        internal fun vetoLogLine(call: ToolCall): String = "Veto blocked ${call.name} on an unnamed target: ${call.args.keys}"
    }
}

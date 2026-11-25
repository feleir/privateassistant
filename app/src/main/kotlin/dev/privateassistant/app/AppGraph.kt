package dev.privateassistant.app

import android.content.Context
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.LocationDetector
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.app.drivers.CasambiController
import dev.privateassistant.app.drivers.TvController
import dev.privateassistant.app.llm.AssistantLanguageModel
import dev.privateassistant.app.llm.LiteRtLlmEngine
import dev.privateassistant.app.models.ModelCatalog
import dev.privateassistant.app.models.ModelManager
import dev.privateassistant.app.models.ModelState
import dev.privateassistant.app.routines.RoutinesFeature
import dev.privateassistant.app.time.TimeAndLists
import dev.privateassistant.app.voice.AndroidSpeech
import dev.privateassistant.app.voice.Speaker
import dev.privateassistant.app.voice.SpeechHints
import dev.privateassistant.app.voice.VoiceController
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.LazyUnderstanding
import dev.privateassistant.assistant.ModelUnderstanding
import dev.privateassistant.core.AllowlistHttp
import dev.privateassistant.core.Command
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.Home
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.ListBook
import dev.privateassistant.core.NewsProvider
import dev.privateassistant.core.NewsTool
import dev.privateassistant.core.Place
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.StatusTool
import dev.privateassistant.core.TimeTool
import dev.privateassistant.core.TimerManager
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WeatherProvider
import dev.privateassistant.core.WeatherReport
import dev.privateassistant.core.WeatherTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/** Everything long-lived in the app, built once. Plain constructor wiring instead of a DI framework. */
class AppGraph(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settings = SettingsStore(File(context.filesDir, "settings.json"))
    private val driverStore = FileKeyValueStore(File(context.filesDir, "drivers"))

    val models = ModelManager(
        File(context.filesDir, "models"), scope, context.assets,
        appVersionCode = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode,
    ) { settings.value.llmUrl }

    val home = Home(scope, settings.value.home)
    val casambi = CasambiController(context, driverStore, settings, scope)
    val tv = TvController(context, settings, scope)

    /**
     * Light commands from the touch UI: shown at once, confirmed by the lights' report, and shown on the
     * card as "Didn't respond" when they don't take. Home reads [LightRequests.devices], not [Home.devices].
     */
    val lightRequests = LightRequests(scope, home.devices) { id, command -> home.execute(id, command) }

    /** Hosts information lookups may reach: the weather service plus the user's own news feeds. */
    val allowedHosts: Set<String>
        get() = AllowlistHttp.WEATHER_HOSTS + settings.value.home.newsFeeds.mapNotNull { AllowlistHttp.hostOf(it) }

    private val http = AllowlistHttp { allowedHosts }
    val weatherProvider = WeatherProvider(http)
    private val newsProvider = NewsProvider(http)
    val timers = TimerManager(scope, TimeAndLists.timerStore(context))
    // Alarms, reminders, shopping and to-do lists (app/time/), and the tools for them.
    val timeAndLists = TimeAndLists(context, scope, timers)
    val location = LocationDetector(context, weatherProvider)

    // Routines and wall switches: routines/RoutinesFeature.kt. Built before the tools it runs through.
    val routines = RoutinesFeature(context, this)

    val tools = ToolRegistry(
        listOf(
            LightsTool(home), SceneTool(home), TvTool(home), TvAppTool(home), StatusTool(home),
            TimerTool(timers), TimeTool(), WeatherTool(home, weatherProvider), NewsTool(home, newsProvider),
            RunRoutineTool(routines.engine),
        ) + timeAndLists.tools,
    )

    /**
     * Gemma for what the command model passes on, in the compact command format; native tool
     * declarations only when switched on in Settings → Advanced (AssistantLanguageModel).
     */
    val llm = AssistantLanguageModel(
        LiteRtLlmEngine(
            modelFile = { models.path(ModelCatalog.LLM).takeIf { models.isReady(ModelCatalog.LLM) } },
            cacheDir = context.cacheDir,
            useGpu = { settings.value.llmUseGpu },
            scope = scope,
            // Measured on the tablet: 2.5-2.9 GB while loaded with native tools, which pushes it into swap
            // and makes Android kill other apps (docs/MODEL-PLAN.md). Release it soon after use.
            idleUnloadMillis = 2 * 60_000,
        ),
        nativeTools = { settings.value.llmNativeTools },
    )

    /** The small command model shipped in assets/nlu (docs/NLU.md); loaded in the background at startup. */
    val understanding = LazyUnderstanding { ModelUnderstanding.load { name -> context.assets.open("nlu/$name") } }

    val assistant = Assistant(
        home, tools, llm, understanding = understanding,
        vetoUnnamedTargets = { settings.value.vetoUnnamedTargets },
        // The target only, never the sentence: diagnostics must not carry transcripts.
        onVeto = { call, _ -> android.util.Log.i("Assistant", "Veto blocked ${call.name} on an unnamed target: ${call.args}") },
    )

    val speaker = Speaker(
        context,
        voiceDir = { models.path(ModelCatalog.TTS).takeIf { models.isReady(ModelCatalog.TTS) } },
        preferNeural = { settings.value.neuralVoice },
    )

    /** Android's on-device speech recognition, an alternative to Moonshine chosen in Settings → Voice. */
    val androidSpeech = AndroidSpeech(context)

    val voice = VoiceController(
        context, settings, models, speaker, scope,
        // Mute a playing TV while someone is talking to the tablet, and restore it afterwards.
        // The wake phrase with the screen off switches it on and shows the assistant over the lock screen.
        // From the screen saver, the screen saver itself hands over (ClockDream).
        onListeningChanged = { listening ->
            tv.setDucked(listening)
            if (listening && ScreenWake.screenOff(context)) ScreenWake.wake(context, "voice")
        },
        modelLoading = llm.loading,
        androidSpeech = androidSpeech,
        speechHints = {
            SpeechHints.build(
                home.devices.value, home.config.value,
                routines = routines.store.routines.value.map { it.name },
                lists = listOf(ListBook.SHOPPING, ListBook.TODO).map { ListBook.spokenName(it) },
            )
        },
    ) { assistant.handle(it) }

    private val _weather = MutableStateFlow<WeatherReport?>(null)
    val weather: StateFlow<WeatherReport?> = _weather.asStateFlow()

    private val _weatherFailed = MutableStateFlow(false)
    /** True after a forecast request failed; false while the first one is still on its way. */
    val weatherFailed: StateFlow<Boolean> = _weatherFailed.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Short problems to show the user, e.g. a light that did not respond. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    init {
        if (settings.value.firstUseAtMillis == 0L) settings.update { it.copy(firstUseAtMillis = System.currentTimeMillis()) }
        scope.launch(Dispatchers.Default) { understanding.preload() }
        home.addDriver(casambi)
        home.addDriver(tv)
        casambi.start()
        tv.start()
        // First run: wait until the Weather step, so nothing is sent before the welcome screen is read.
        if (settings.value.onboardingDone) detectLocation()

        scope.launch { settings.settings.map { it.home }.distinctUntilChanged().collect { cfg -> home.updateConfig { cfg } } }

        scope.launch {
            settings.settings.map { Triple(it.home.latitude, it.home.longitude, it.home.useFahrenheit) }
                .distinctUntilChanged()
                .collectLatest { (lat, lon, fahrenheit) ->
                    if (lat == null || lon == null) {
                        _weather.value = null
                        return@collectLatest
                    }
                    while (true) {
                        val name = settings.value.home.locationName?.takeIf { it != LocationDetector.HERE } ?: "home"
                        val result = runCatching { weatherProvider.forecast(Place(name, lat, lon), fahrenheit) }
                        result.onSuccess { _weather.value = it }
                        _weatherFailed.value = result.isFailure
                        // Half an hour between forecasts; a failed fetch is retried within a minute.
                        delay(if (result.isSuccess) 30 * 60_000L else 60_000L)
                    }
                }
        }

        // Restores saved timers, alarms and reminders, schedules the system alarm and rings what is due.
        timeAndLists.start(speaker)

        routines.start()

        // Voice starts working as soon as its last model finishes downloading.
        scope.launch {
            models.states.map { s -> listOf(ModelCatalog.WAKE, ModelCatalog.VAD, ModelCatalog.STT).all { s[it.id] == ModelState.Ready } }
                .distinctUntilChanged()
                .collect { ready -> if (ready && settings.value.voiceEnabled) voice.restart() }
        }
    }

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

    /** Runs a command from the touch UI, reporting failures instead of throwing. */
    fun act(deviceId: String, command: Command) {
        _activeScene.value = if (command is Command.Activate) deviceId else if (deviceId.startsWith("casambi:")) null else _activeScene.value
        scope.launch {
            try {
                home.execute(deviceId, command)
            } catch (e: CommandException) {
                _messages.tryEmit(e.message ?: "That didn't work.")
            }
        }
    }

    /**
     * Sets the weather location automatically. Runs on first start and again once
     * location permission is granted; a place the user typed is never overwritten
     * unless [force] is set.
     */
    fun detectLocation(force: Boolean = false) {
        val current = settings.value
        val unset = current.home.latitude == null
        val canImprove = current.locationApproximate && location.hasPermission()
        if (!force && !unset && !canImprove) return
        scope.launch {
            val found = location.detect()
            if (found == null) {
                if (force) report("Couldn't work out the location. Type your town instead.")
                return@launch
            }
            // Don't replace a measured or typed place with a time-zone guess.
            if (found.approximate && !unset && !settings.value.locationApproximate) return@launch
            settings.update {
                it.copy(
                    home = it.home.copy(locationName = found.place.name, latitude = found.place.latitude, longitude = found.place.longitude),
                    locationApproximate = found.approximate,
                )
            }
        }
    }

    private val _activeScene = MutableStateFlow<String?>(null)
    /** The scene tapped most recently, until a light is changed by hand. Casambi does not report this itself. */
    val activeScene: StateFlow<String?> = _activeScene.asStateFlow()

    /** What "All off" switched off, so it can be undone. Device id → brightness. */
    data class LightsSnapshot(val levels: Map<String, Float>)

    /** Switches every light off and returns what was on. A light that doesn't take it says so on its card. */
    fun allOff(): LightsSnapshot {
        val lit = lightRequests.devices.value.filter { it.kind == dev.privateassistant.core.DeviceKind.LIGHT && it.state.on == true }
        _activeScene.value = null
        lit.forEach { sendToLights(it.id, Command.SetPower(false), setOf(it.id), it.name) }
        return LightsSnapshot(lit.associate { it.id to (it.state.level ?: 1f) })
    }

    fun restore(snapshot: LightsSnapshot) {
        val names = home.devices.value.associate { it.id to it.name }
        snapshot.levels.forEach { (id, level) -> sendToLights(id, Command.SetLevel(level), setOf(id), names[id] ?: "A light") }
    }

    /** For previews and screenshot tests only. */
    fun showWeatherForPreview(report: WeatherReport) {
        _weather.value = report
    }

    fun report(message: String) {
        _messages.tryEmit(message)
    }
}

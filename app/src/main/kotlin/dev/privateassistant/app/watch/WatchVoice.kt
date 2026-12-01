package dev.privateassistant.app.watch

import dev.privateassistant.app.AppClock
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.assistant.AssistantReply
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.watch.WatchAnswer
import dev.privateassistant.core.watch.WatchChoice
import dev.privateassistant.core.watch.WatchChoiceState
import dev.privateassistant.core.watch.WatchOption
import dev.privateassistant.core.watch.WatchTitle
import dev.privateassistant.core.watch.WatchVoiceChoice
import dev.privateassistant.core.watch.said
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Voice layer for What to watch (docs/TV.md, "What to watch by voice"):
 * - When "Find what to watch online" is on, non-YouTube `search_tv` calls come here ([searchFromTool]), look up titles
 *   on Watchmode, show numbered cards on the tablet ([session]), and speak a concise summary (or for a single match,
 *   where it streams and whether to open it on the TV).
 * - While [session] is on screen (up to [SESSION_MILLIS]), spoken or typed choices (number, ordinal, service name,
 *   title name, "yes"/"play it", "no"/"cancel") are resolved by [tryHandle] BEFORE the command model or FunctionGemma
 *   runs — so "play it" opens the chosen title instead of sending an OK key press, while any unrelated command dismisses
 *   the choices and passes through to the assistant.
 * - The household can also tap any card or Play on TV button ([pickTitleByTouch], [playByTouch]).
 */
class WatchVoice(
    private val settings: SettingsStore,
    private val watch: WhatToWatch,
    private val scope: CoroutineScope,
    private val clock: () -> Long = AppClock::millis,
    private val countryName: (String) -> String = ::displayCountry,
    private val sessionMillis: Long = SESSION_MILLIS,
) {
    private val _session = MutableStateFlow<WatchChoiceState?>(null)

    /** The numbered titles or streaming options currently shown for a spoken search; null when none is open. */
    val session: StateFlow<WatchChoiceState?> = _session.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    private var expiryJob: Job? = null

    /** True while choices are on screen and have not expired. */
    fun hasActiveChoices(): Boolean = activeSession() != null

    /** True when [utterance] resolves to a choice for the active session (used to pick among ASR alternatives). */
    fun matchesChoice(utterance: String): Boolean {
        val current = activeSession() ?: return false
        return WatchVoiceChoice.resolve(utterance, current) != null
    }

    /**
     * Called by `SearchTvTool` for non-YouTube searches. Returns null when "Find what to watch online" is off so
     * `SearchTvTool` keeps its YouTube-only behaviour; otherwise searches Watchmode, updates [session] and returns the
     * spoken summary.
     */
    suspend fun searchFromTool(query: String, wantedApp: String?): ToolResult? {
        if (!settings.value.watchOnline) return null
        return when (val answer = watch.search(query)) {
            is WatchAnswer.Failed -> ToolResult(false, answer.problem.said())
            is WatchAnswer.Found -> {
                val titles = answer.value.take(WatchVoiceChoice.MAX_TITLES)
                if (titles.isEmpty()) return ToolResult(false, Say.Watch.nothingFound(query))
                val single = WatchVoiceChoice.singleTitle(query, titles)
                if (single != null) {
                    openTitle(single, wantedApp, backTo = null)
                } else {
                    show(WatchChoiceState.Titles(query, titles, wantedApp, clock()))
                    ToolResult(true, WatchVoiceChoice.describeTitles(titles))
                }
            }
        }
    }

    /**
     * Called by `WhatToWatchTool` ("what's new on Netflix?", "what's popular to watch?"): fetches top picks, shows up
     * to [WatchVoiceChoice.MAX_TITLES] numbered cards on the tablet and reads the first three aloud.
     */
    suspend fun browseFromTool(show: String?, wantedApp: String?): ToolResult {
        val top = watch.top()
        val picks = top.picks ?: return ToolResult(false, (top.problem ?: dev.privateassistant.core.watch.WatchProblem.UNREACHABLE).said())
        if (picks.isEmpty) return ToolResult(false, (top.problem ?: dev.privateassistant.core.watch.WatchProblem.UNREACHABLE).said())

        val focusNew = show == "new" || (show != "popular" && !wantedApp.isNullOrBlank())
        if (focusNew) {
            val filtered = if (!wantedApp.isNullOrBlank()) {
                val want = WatchVoiceChoice.norm(wantedApp)
                picks.released.filter { p ->
                    val svc = p.service?.let(WatchVoiceChoice::norm) ?: return@filter false
                    svc == want || svc.replace("+", " plus").trim() == want || svc.replace("+", "").trim() == want ||
                        (want.length >= 4 && svc.split(' ').any { it == want })
                }
            } else {
                picks.released
            }
            if (!wantedApp.isNullOrBlank() && filtered.isEmpty()) {
                return ToolResult(false, Say.Watch.noneNewOnApp(wantedApp))
            }
            val titles = filtered.map { it.title }.take(WatchVoiceChoice.MAX_TITLES)
            if (titles.isEmpty()) return ToolResult(false, Say.Watch.unreachable())
            show(WatchChoiceState.Titles(wantedApp ?: "new", titles, wantedApp, clock()))
            val spoken = WatchVoiceChoice.numberedTitles(titles)
            val msg = if (!wantedApp.isNullOrBlank()) Say.Watch.newOnApp(wantedApp, spoken) else Say.Watch.newReleases(spoken)
            return ToolResult(true, msg)
        }

        val combined = when (show) {
            "popular" -> picks.popular.map { it.title }
            else -> (picks.popular.take(3) + picks.released.take(3)).map { it.title }.distinctBy { it.id }
        }.take(WatchVoiceChoice.MAX_TITLES)
        if (combined.isEmpty()) return ToolResult(false, Say.Watch.unreachable())
        show(WatchChoiceState.Titles(show ?: "popular", combined, wantedApp, clock()))
        return ToolResult(true, Say.Watch.popular(countryName(watch.country), WatchVoiceChoice.numberedTitles(combined)))
    }

    /**
     * Tries to resolve [utterance] against the active choices before the models run. Returns an [AssistantReply] when
     * handled, or null when [utterance] is not a choice (the caller then passes it to the assistant).
     */
    suspend fun tryHandle(utterance: String): AssistantReply? {
        val current = activeSession() ?: return null
        val choice = WatchVoiceChoice.resolve(utterance, current) ?: return null
        return when (choice) {
            WatchChoice.Cancel -> {
                dismiss()
                AssistantReply(Say.Watch.cancelled(), AssistantReply.Route.FAST_PATH, outcome = AssistantReply.Outcome.REPLIED)
            }
            is WatchChoice.Clarify -> {
                refreshExpiry(current)
                AssistantReply(choice.message, AssistantReply.Route.FAST_PATH, outcome = AssistantReply.Outcome.ASKED)
            }
            is WatchChoice.PickTitle -> {
                val back = current as? WatchChoiceState.Titles
                pickTitleByVoice(choice.title, back?.wantedApp, backTo = back)
            }
            is WatchChoice.PickOption -> {
                val title = (current as WatchChoiceState.Options).title
                val result = playOption(choice.option, title)
                dismiss()
                AssistantReply(
                    result.message,
                    AssistantReply.Route.FAST_PATH,
                    actions = listOf(ToolCall(PLAY_ACTION) to result),
                    outcome = AssistantReply.Outcome.DONE,
                )
            }
        }
    }

    /** Opens [title]'s streaming options from a touch on a numbered title card. */
    suspend fun pickTitleByTouch(title: WatchTitle) {
        if (_busy.value) return
        val back = _session.value as? WatchChoiceState.Titles
        _busy.value = true
        _status.value = null
        try {
            val result = openTitle(title, back?.wantedApp, backTo = back)
            if (!result.ok) _status.value = result.message
        } finally {
            _busy.value = false
        }
    }

    /** Steps back from a title's options to its numbered title list, without a new Watchmode request. */
    fun backToTitles() {
        val current = _session.value as? WatchChoiceState.Options ?: return
        val back = current.backTo ?: return
        _status.value = null
        show(back.copy(shownAtMillis = clock()))
    }

    /** Plays [option] for [title] on the TV from a touch on the voice panel. */
    suspend fun playByTouch(option: WatchOption, title: WatchTitle) {
        if (_busy.value) return
        _busy.value = true
        _status.value = null
        try {
            val result = watch.play(option, title)
            _status.value = result.message
            if (result.ok && option.canTry) {
                _status.value = watch.confirmTried(option)
                delay(TOUCH_CLOSE_MILLIS)
                if (_session.value is WatchChoiceState.Options) dismiss()
            } else if (result.ok) {
                delay(TOUCH_CLOSE_MILLIS)
                if (_session.value is WatchChoiceState.Options) dismiss()
            }
        } finally {
            _busy.value = false
        }
    }

    /** Closes the voice choices panel and cancels its expiry timer. */
    fun dismiss() {
        expiryJob?.cancel()
        expiryJob = null
        _session.value = null
        _status.value = null
    }

    private suspend fun pickTitleByVoice(
        title: WatchTitle,
        wantedApp: String?,
        backTo: WatchChoiceState.Titles?,
    ): AssistantReply {
        return when (val answer = watch.options(title)) {
            is WatchAnswer.Failed -> AssistantReply(
                answer.problem.said(),
                AssistantReply.Route.FAST_PATH,
                outcome = AssistantReply.Outcome.DONE,
            )
            is WatchAnswer.Found -> {
                WatchVoiceChoice.autoPlayOption(answer.value, wantedApp)?.let { option ->
                    val played = playOption(option, title)
                    dismiss()
                    return AssistantReply(
                        played.message,
                        AssistantReply.Route.FAST_PATH,
                        actions = listOf(ToolCall(PLAY_ACTION) to played),
                        outcome = AssistantReply.Outcome.DONE,
                    )
                }
                val where = countryName(watch.country)
                val (summary, suggested) = WatchVoiceChoice.describeOptions(title, answer.value, where, wantedApp)
                show(WatchChoiceState.Options(title, answer.value, where, wantedApp, suggested, clock(), backTo))
                val playable = answer.value.onTv.isNotEmpty() || answer.value.toTry.isNotEmpty()
                AssistantReply(
                    summary,
                    AssistantReply.Route.FAST_PATH,
                    outcome = if (playable) AssistantReply.Outcome.ASKED else AssistantReply.Outcome.DONE,
                )
            }
        }
    }

    private suspend fun openTitle(title: WatchTitle, wantedApp: String?, backTo: WatchChoiceState.Titles?): ToolResult {
        return when (val answer = watch.options(title)) {
            is WatchAnswer.Failed -> ToolResult(false, answer.problem.said())
            is WatchAnswer.Found -> {
                val where = countryName(watch.country)
                val (summary, suggested) = WatchVoiceChoice.describeOptions(title, answer.value, where, wantedApp)
                show(WatchChoiceState.Options(title, answer.value, where, wantedApp, suggested, clock(), backTo))
                ToolResult(true, summary)
            }
        }
    }

    private suspend fun playOption(option: WatchOption, title: WatchTitle): ToolResult {
        val result = watch.play(option, title)
        if (result.ok && option.canTry) {
            // Watch for the box to report the app in front so it joins the household's TV apps automatically.
            scope.launch { runCatching { watch.confirmTried(option) } }
        }
        return result
    }

    private fun show(state: WatchChoiceState) {
        _session.value = state
        _status.value = null
        val timeout = if (state is WatchChoiceState.Options && state.choices.isEmpty()) {
            minOf(sessionMillis, UNPLAYABLE_SESSION_MILLIS)
        } else {
            sessionMillis
        }
        scheduleExpiry(timeout)
    }

    private fun refreshExpiry(current: WatchChoiceState) {
        val now = clock()
        _session.value = when (current) {
            is WatchChoiceState.Titles -> current.copy(shownAtMillis = now)
            is WatchChoiceState.Options -> current.copy(shownAtMillis = now)
        }
        scheduleExpiry(sessionMillis)
    }

    private fun scheduleExpiry(timeoutMillis: Long = sessionMillis) {
        expiryJob?.cancel()
        expiryJob = scope.launch {
            delay(timeoutMillis)
            _session.value = null
            _status.value = null
        }
    }

    private fun activeSession(): WatchChoiceState? {
        val current = _session.value ?: return null
        if (clock() - current.shownAtMillis > sessionMillis) {
            dismiss()
            return null
        }
        return current
    }

    companion object {
        /** How long voice search results stay on screen waiting for a choice (matches Assistant.contextMillis). */
        const val SESSION_MILLIS = 90_000L

        /** Shorter display window when a title has no playable TV options, so a dead-end result clears itself. */
        const val UNPLAYABLE_SESSION_MILLIS = 15_000L

        /** How long a touch "Play on TV" confirmation stays visible before the voice panel closes. */
        const val TOUCH_CLOSE_MILLIS = 1_500L

        /** Action name recorded in [AssistantReply.actions] when a title is opened on the TV from voice choices. */
        const val PLAY_ACTION = "watch_play"

        fun displayCountry(code: String): String =
            runCatching { Locale.Builder().setRegion(code).build().getDisplayCountry(Locale.getDefault()) }
                .getOrNull()?.takeIf { it.isNotEmpty() } ?: code
    }
}

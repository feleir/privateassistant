package dev.privateassistant.assistant

import dev.privateassistant.core.AlarmTool
import dev.privateassistant.core.Capability
import dev.privateassistant.core.ClockFormat
import dev.privateassistant.core.ListTool
import dev.privateassistant.core.ReminderTool
import dev.privateassistant.core.TimerTool
import dev.privateassistant.core.TvAppTool
import dev.privateassistant.core.TvApps
import dev.privateassistant.core.Command
import dev.privateassistant.core.ConvertUnitsTool
import dev.privateassistant.core.CookingTimeTool
import dev.privateassistant.core.FoodSafetyTool
import dev.privateassistant.core.CommandException
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.EntityResolver
import dev.privateassistant.core.Home
import dev.privateassistant.core.LightsTool
import dev.privateassistant.core.SceneTool
import dev.privateassistant.core.SearchTvTool
import dev.privateassistant.core.Routine
import dev.privateassistant.core.RoutineDirectory
import dev.privateassistant.core.RunRoutineTool
import dev.privateassistant.core.ToolCall
import dev.privateassistant.core.ToolRegistry
import dev.privateassistant.core.ToolResult
import dev.privateassistant.core.TvTool
import dev.privateassistant.core.WhatToWatchTool
import dev.privateassistant.core.i18n.Prompts
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.jsonArgs
import dev.privateassistant.core.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class AssistantReply(
    /** Speakable answer. */
    val text: String,
    val route: Route,
    val actions: List<Pair<ToolCall, ToolResult>> = emptyList(),
    /** For the command model's answers: whether it acted (or answered), asked back, or did nothing on purpose. */
    val outcome: Outcome = Outcome.DONE,
    /** What decided the answer: the command model, one of the owner's routine phrases, or the language model. */
    val source: Source = when (route) {
        Route.FAST_PATH -> Source.COMMAND_MODEL
        Route.MODEL -> Source.LANGUAGE_MODEL
        Route.UNAVAILABLE -> Source.NONE
    },
) {
    /**
     * Which path answered. [FAST_PATH]: no language model was asked, which covers the command model's answers (undo
     * included), the owner's routine phrases and empty input; [source] tells a routine phrase (ROUTINE) from the rest
     * (COMMAND_MODEL). [MODEL]: the language model was asked, whatever came of it (an answer, a lookup, a timeout or a
     * failure). [UNAVAILABLE]: the request needed the language model and none could take it. The names stay as they
     * are: the device log prints them (VoiceController, "Answered by FAST_PATH in …").
     */
    enum class Route { FAST_PATH, MODEL, UNAVAILABLE }

    enum class Source(val label: String) {
        COMMAND_MODEL("command model"),
        ROUTINE("routine phrase"),
        LANGUAGE_MODEL("language model"),
        NONE("none"),
    }

    /**
     * One line for the device log about a request that took [millis]: what answered it, the outcome and
     * the names of the tools called. Never what was said, the answer or a tool's arguments (device names).
     * [tier] names the language model that answered, when the language model did: the app has one that picks tools
     * (FunctionGemma, AssistantLanguageModel.Tier), so it is there for the log's format.
     */
    fun logLine(millis: Long, tier: String? = null): String {
        val tools = actions.map { (call, _) -> call.name }.ifEmpty { listOf("none") }.joinToString(",")
        val failed = actions.count { (_, result) -> !result.ok }
        val who = if (tier != null && source == Source.LANGUAGE_MODEL) "${source.label} ($tier)" else source.label
        return "Request: $who, ${outcome.name.lowercase()}, tools $tools" +
            (if (failed > 0) " ($failed failed)" else "") + ", $millis ms"
    }

    enum class Outcome {
        /** Acted, answered or reported, as asked. */
        DONE,

        /** Asked which light was meant, or what to do: nothing changed (unless a correction took the last change back). */
        ASKED,

        /** The sentence asked for nothing ("don't turn off the hall"): nothing changed. */
        DECLINED,

        /**
         * An acknowledgement ("thanks", "great, thanks"): a short reply was said, nothing changed and nothing was looked
         * up. The language model decides it ([CompactFormat.REPLY]); the words come from the reply writer, else
         * [ACKNOWLEDGEMENT_REPLY].
         */
        REPLIED,
    }
}

/**
 * Turns one utterance into actions and an answer.
 *
 * Every sentence is first read by [understanding], a small trained intent and slot model
 * (docs/NLU.md). A confident reading becomes a tool call through its intent table
 * ([CommandPlanner]), including follow-ups to the previous command ("turn it off", "and the
 * bedroom?", "undo"), corrections ("I meant the bedroom"), sentences that ask for nothing
 * ("don't turn off the hall", answered at once without acting) and questions back when a light
 * reference fits several lights or none ("which one do you mean?"). Everything else goes to the
 * language model, which may only act through [tools]. [AssistantReply.Route.FAST_PATH] marks
 * answers made without the language model.
 *
 * A short context is kept for [contextMillis]: the last light or TV command, the state of the
 * lights it changed (for undo), and the last two exchanges (for the model).
 *
 * @param understanding null (or [useUnderstanding] false) sends every request to the language model.
 * @param useUnderstanding false sends every request to the model, for evaluating the model on its own.
 */
class Assistant(
    private val home: Home,
    private val tools: ToolRegistry,
    private val llm: LlmEngine?,
    private val now: () -> LocalDateTime = { LocalDateTime.now() },
    private val modelTimeoutMillis: Long = 45_000,
    private val useUnderstanding: Boolean = true,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val contextMillis: Long = 90_000,
    private val understanding: Understanding? = null,
    /** Where the command model runs; it takes a few to a few tens of milliseconds of CPU. */
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** Block language-model light and scene calls whose target the user never said ([ActionVeto]). */
    private val vetoUnnamedTargets: () -> Boolean = { true },
    /** Told about every call the veto blocked, with what the user said, so its cost can be reviewed. */
    private val onVeto: (ToolCall, String) -> Unit = { _, _ -> },
    /**
     * After a round of home actions that all succeeded, speak the tools' own confirmations instead
     * of asking the model for a reply (that reply took about 40% of a command's
     * time). False always asks the model, for comparing the two in evaluation.
     */
    private val skipReplyAfterActions: Boolean = true,
    /**
     * Separate, longer limit for loading the model and reading its instructions, which [modelTimeoutMillis]
     * does not include: on the tablet that alone took 30-45 s with Gemma 4 E2B (docs/MODEL-PLAN.md), so a shared limit
     * made every first request after a load fail. FunctionGemma v4 loaded in 0.5 s.
     */
    private val loadTimeoutMillis: Long = 150_000,
    /**
     * Words the reply from the tools' results ([ReplyWriter], docs/MODEL-PLAN.md "Reply writer"), read per
     * request so a setting applies at once. Null speaks the tools' own sentences, as before. It is used for
     * several results, failures and lookups; a single successful home action keeps its tool sentence, and
     * results with outside text ([ToolRegistry.isUntrusted]) are never given to it.
     */
    private val replyWriter: () -> ReplyWriter? = { null },
    /**
     * The household's routines, read for every request, for their phrases ([RoutineDirectory.callForPhrase]). The app
     * passes its saved routines; the default, the built-ins, is for the evaluation run and the desktop tools.
     */
    private val routines: () -> List<Routine> = { RoutineDirectory.current },
    /**
     * The FunctionGemma training data the language model was trained on (the app: its command tier's file,
     * ModelSpec.commandData). It is given only the tools that data teaches ([ToolRegistry.specsFor]), so a tool added for a
     * later round (`search_tv`, `tv_status`: data v7) is never shown to an older file, and its call would not parse.
     * Read per session, so a new file applies at once. The default gives every tool: the tests and the evaluation's own
     * tool lists.
     */
    private val commandData: () -> Int = { Int.MAX_VALUE },
) {
    /** The tools the language model is given ([commandData]). */
    private fun modelSpecs() = tools.specsFor(commandData())

    /** What the last command did, for follow-ups and undo. */
    private class LastAction(val call: ToolCall, val before: List<Device>, val at: Long)

    private class Said(val exchange: LlmExchange, val at: Long)

    /** A question just asked, with the model's call waiting for its target. */
    private class Pending(val call: ToolCall, val at: Long)

    @Volatile private var lastAction: LastAction? = null
    @Volatile private var pending: Pending? = null

    /** When a request last went to the language model (answered or not), for [CommandPlanner.plan]'s "talking". */
    @Volatile private var lastModelTurn: Long? = null
    @Volatile private var said: List<Said> = emptyList()

    /** Collects what one request did, so it can become the context for the next. */
    private inner class Tracker {
        var call: ToolCall? = null
        val before = LinkedHashMap<String, Device>()
        var untrusted = false

        /** A looked-up answer was spoken ([LlmTurn.outsideText]). */
        var outside = false
        val actions = ArrayList<Pair<ToolCall, ToolResult>>()

        suspend fun invoke(call: ToolCall): ToolResult {
            val snapshot = home.devices.value
            val affected = affectedLights(call, snapshot)
            val result = tools.invoke(call)
            actions += call to result
            if (tools.isUntrusted(call.name)) untrusted = true
            if (result.ok && (call.name == LightsTool.NAME || call.name == TvTool.NAME || call.name == SceneTool.NAME)) {
                affected.forEach { before.putIfAbsent(it.id, it) }
                if (call.name != SceneTool.NAME) this.call = call
            }
            return result
        }
    }

    /** Forgets the previous command and conversation, e.g. between evaluation cases. */
    fun forgetContext() {
        lastAction = null
        pending = null
        lastModelTurn = null
        said = emptyList()
    }

    /**
     * Loads the model and processes the fixed instructions, so the first real request is quick: a session is opened
     * and closed without asking anything.
     */
    suspend fun warmUp() {
        val engine = llm?.takeIf { it.isAvailable } ?: return
        engine.newSession(systemPrompt(home.devices.value, TvApps.promptNames(home.config.value.tvApps)), modelSpecs()).close()
    }

    /**
     * Which of the recogniser's [hypotheses] (best first) to act on ([Hypotheses]). Each is read by the command model
     * and planned against the home and the conversation exactly as [handle] would, but nothing is carried out and no
     * context changes. [addressed] is false for words heard in a follow-up window, without the wake phrase. Only the top
     * is read when it is understood; otherwise the others are read side by side.
     */
    suspend fun choose(hypotheses: List<Hypothesis>, addressed: Boolean): Hypotheses.Choice {
        val list = hypotheses.take(Hypotheses.MAX)
        val reader = understanding
        if (list.size <= 1 || !useUnderstanding || reader == null) return Hypotheses.Choice(0, Hypotheses.Reason.ONLY_ONE)
        val top = classify(reader, list[0].text)
        Hypotheses.topStands(list, top, addressed)?.let { return Hypotheses.Choice(0, it) }
        val others = coroutineScope { list.drop(1).map { h -> async { classify(reader, h.text) } }.awaitAll() }
        return Hypotheses.choose(list, listOf(top) + others, addressed)
    }

    private suspend fun classify(reader: Understanding, text: String): Hypotheses.Read {
        val t = spelledOut(text.trim())
        if (t.isEmpty()) return Hypotheses.Read(Hypotheses.Kind.MODEL, 0f)
        // An owner's routine phrase is carried out like a command (see answer()).
        if (tools.has(RunRoutineTool.NAME) && RoutineDirectory.callForPhrase(t, routines()) != null) return Hypotheses.Read(Hypotheses.Kind.ACT, 1f)
        val reading = withContext(computeDispatcher) { reader.read(t) } ?: return Hypotheses.Read(Hypotheses.Kind.MODEL, 0f)
        val plan = CommandPlanner(reader.table, home.config.value, tools::has).plan(reading, home.devices.value, freshAction()?.call, freshPending()?.call, talking())
        val kind = when (plan) {
            is CommandPlanner.Plan.Call, CommandPlanner.Plan.Undo -> Hypotheses.Kind.ACT
            is CommandPlanner.Plan.Ask -> Hypotheses.Kind.ASK
            is CommandPlanner.Plan.Decline -> Hypotheses.Kind.DECLINE
            is CommandPlanner.Plan.Model -> Hypotheses.Kind.MODEL
        }
        return Hypotheses.Read(kind, reading.confidence)
    }

    private fun talking(): Boolean = lastModelTurn?.let { clock() - it <= contextMillis } == true

    /**
     * Answers one request and keeps what it did as the context for the next. One request at a time: the context
     * (last action, pending question, recent exchanges) is not guarded against overlapping calls; in the app the voice
     * controller, spoken and typed requests alike, cancels the request in hand when a new one takes over. An
     * [AnswerSpeech] in the caller's coroutine context (the voice loop puts one there) reaches the lookup answerer,
     * which may then speak a looked-up answer while it is written.
     */
    suspend fun handle(utterance: String): AssistantReply {
        // Read and remembered with spelled-out letters joined; the caller shows and logs what was heard.
        val text = spelledOut(utterance.trim())
        if (text.isEmpty()) return AssistantReply(Say.Assistant.didntCatch(), AssistantReply.Route.FAST_PATH)
        val tracker = Tracker()
        val reply = answer(text, tracker)
        remember(text, reply, tracker)
        return reply
    }

    private suspend fun answer(text: String, tracker: Tracker): AssistantReply {
        val devices = home.devices.value
        val config = home.config.value

        // A phrase the owner gave one of their own routines ("movie time") runs it. This is an exact
        // lookup of the owner's data, not parsing. It comes after the command model's actions, so a
        // routine phrase never takes over a light, scene or TV command, but before its questions and
        // refusals: an owner's phrase is more specific than "what would you like me to do?".
        val routine = if (useUnderstanding && tools.has(RunRoutineTool.NAME)) RoutineDirectory.callForPhrase(text, routines()) else null

        val reader = understanding
        // A question asked in the previous request waits for this one to answer it; only this one.
        val waiting = freshPending()?.call
        pending = null
        val talking = talking()
        if (useUnderstanding && reader != null) {
            val last = freshAction()
            val reading = withContext(computeDispatcher) { reader.read(text) }
            val plan = if (reading == null) null else CommandPlanner(reader.table, config, tools::has).plan(reading, devices, last?.call, waiting, talking)
            when (plan) {
                CommandPlanner.Plan.Undo -> return undo(last)
                is CommandPlanner.Plan.Call -> {
                    if (plan.undoFirst) restore(last, tracker)
                    val result = tracker.invoke(plan.call)
                    return AssistantReply(word(text, tracker.actions, result.message), AssistantReply.Route.FAST_PATH, tracker.actions)
                }
                is CommandPlanner.Plan.Ask -> if (routine == null) {
                    if (plan.undoFirst) restore(last, tracker)
                    pending = plan.pending?.let { Pending(it, clock()) }
                    return AssistantReply(plan.question, AssistantReply.Route.FAST_PATH, tracker.actions, AssistantReply.Outcome.ASKED)
                }
                is CommandPlanner.Plan.Decline -> if (routine == null) {
                    return AssistantReply(plan.reply, AssistantReply.Route.FAST_PATH, outcome = AssistantReply.Outcome.DECLINED)
                }
                is CommandPlanner.Plan.Model, null -> {}
            }
        }

        if (routine != null) {
            val result = tracker.invoke(routine)
            return AssistantReply(word(text, tracker.actions, result.message), AssistantReply.Route.FAST_PATH, tracker.actions, source = AssistantReply.Source.ROUTINE)
        }

        // Without a language model (none installed, or its file will not load) the command model answers alone.
        val unavailable = { AssistantReply(DIDNT_UNDERSTAND, AssistantReply.Route.UNAVAILABLE) }
        val engine = llm?.takeIf { it.isAvailable } ?: return unavailable()
        val history = freshExchanges()
        // The model runs detached from the caller so that a timeout or Stop returns at once even
        // if an engine's call does not notice cancellation; the run is cancelled, and it checks
        // before every action, so it cannot act on the home after the user has moved on.
        // minusKey(Job) drops only the caller's Job: the rest of its context, an AnswerSpeech included, goes to the run.
        val scope = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob())
        val opened = CompletableDeferred<Unit>()
        val run = scope.async(start = CoroutineStart.UNDISPATCHED) { runModel(engine, text, devices, history, tracker, opened) }
        // A run that fails before its session opens must not leave the wait below hanging.
        run.invokeOnCompletion { opened.complete(Unit) }
        val tooLong = { AssistantReply(Say.Assistant.tooLong(), AssistantReply.Route.MODEL, tracker.actions.toList()) }
        return try {
            if (withTimeoutOrNull(loadTimeoutMillis) { opened.await() } == null) return tooLong()
            withTimeoutOrNull(modelTimeoutMillis) { run.await() } ?: tooLong()
        } catch (e: CancellationException) {
            // Stop or a new request: passed on. A cancellation from below while this request is still wanted (a
            // native call stopped underneath, a cancelled future) is a failure like any other, said as one; passed on,
            // it ended a spoken request with nothing said and nothing logged.
            if (!currentCoroutineContext().isActive) throw e
            AssistantReply(Say.Assistant.modelFailed(), AssistantReply.Route.MODEL, tracker.actions.toList())
        } catch (e: LlmUnavailableException) {
            unavailable()
        } catch (e: Exception) {
            AssistantReply(Say.Assistant.modelFailed(), AssistantReply.Route.MODEL, tracker.actions.toList())
        } finally {
            run.cancel()
        }
    }

    private suspend fun runModel(
        engine: LlmEngine, text: String, devices: List<Device>, history: List<LlmExchange>, tracker: Tracker,
        opened: CompletableDeferred<Unit>,
    ): AssistantReply {
        // Results for the reply writer, worded after the command session has closed: sessions of one engine never
        // overlap, and the writer may run on the same model (a fine-tuned command model that also words replies).
        var toWrite: List<Pair<ToolCall, ToolResult>>? = null
        var acknowledged: AssistantReply? = null
        engine.newSession(systemPrompt(devices, TvApps.promptNames(home.config.value.tvApps)), modelSpecs(), history).use { session ->
            opened.complete(Unit)
            // What the user said that a light or scene call may refer to: this request and the one before.
            val said = (history.lastOrNull()?.user.orEmpty() + " " + text).trim()
            var turn = session.send(text, timePreamble(now()))
            if (turn.outsideText) tracker.outside = true
            var rounds = 0
            while (turn.toolCalls.isNotEmpty() && rounds < MAX_TOOL_ROUNDS) {
                val round = turn.toolCalls.take(MAX_CALLS_PER_ROUND)
                // "Everything except the kitchen": the other rooms, one call each, pass together (ActionVeto.allowed).
                val allowed = ActionVeto.allowed(round, said, devices.filter { it.kind == DeviceKind.LIGHT }.mapNotNull { it.room }.distinct())
                val results = round.mapIndexed { i, call ->
                    currentCoroutineContext().ensureActive()
                    if (vetoUnnamedTargets() && !allowed[i]) {
                        onVeto(call, text)
                        call to ToolResult(false, Say.Assistant.whichTarget())
                    } else {
                        call to tracker.invoke(call)
                    }
                }
                if (results.any { (call, _) -> tools.isUntrusted(call.name) }) {
                    // Text from outside the home (news, place names) is spoken but never given back
                    // to the model: a hostile headline must not be able to steer it into acting.
                    val spoken = results.joinToString(" ") { (_, result) -> result.message }
                    return AssistantReply(tidy(spoken), AssistantReply.Route.MODEL, tracker.actions.toList())
                }
                if (writes(results)) {
                    // The reply writer words the results, instead of the tools' sentences or a second model turn.
                    toWrite = results
                    return@use
                }
                if (skipReplyAfterActions && results.all { (call, result) -> result.ok && call.name in SELF_CONFIRMING }) {
                    // The tool's own confirmation is the answer; a failure, a veto or a lookup still
                    // goes back to the model so it can explain or interpret the result.
                    return AssistantReply(tidy(results.joinToString(" ") { (_, result) -> result.message }), AssistantReply.Route.MODEL, tracker.actions.toList())
                }
                currentCoroutineContext().ensureActive()
                turn = session.sendToolResults(results)
                rounds++
            }
            val answer = turn.text.trim().ifEmpty {
                // The model acted but said nothing: fall back to what the tools reported.
                tracker.actions.joinToString(" ") { (_, result) -> result.message }.ifEmpty { Say.Assistant.notSure() }
            }
            // A question back or a deliberate "nothing" from the model counts as the command model's would; once
            // something was done, the request is done.
            val outcome = if (rounds == 0 && tracker.actions.isEmpty()) turn.outcome else AssistantReply.Outcome.DONE
            val reply = AssistantReply(tidy(answer), AssistantReply.Route.MODEL, tracker.actions.toList(), outcome)
            // An acknowledgement is worded by the reply writer, after the command session has closed (see above).
            if (outcome == AssistantReply.Outcome.REPLIED && replyWriter() != null) {
                acknowledged = reply
                return@use
            }
            return reply
        }
        acknowledged?.let { reply ->
            currentCoroutineContext().ensureActive()
            return reply.copy(text = acknowledge(text, reply.text))
        }
        val results = checkNotNull(toWrite)
        currentCoroutineContext().ensureActive()
        return AssistantReply(word(text, results, tidy(results.joinToString(" ") { (_, result) -> result.message })), AssistantReply.Route.MODEL, tracker.actions.toList())
    }

    // ---- reply wording ---------------------------------------------------------

    /** Whether [replyWriter] words these results: see its description. */
    private fun writes(steps: List<Pair<ToolCall, ToolResult>>): Boolean {
        if (replyWriter() == null || steps.isEmpty()) return false
        if (steps.any { (call, _) -> tools.isUntrusted(call.name) }) return false
        val (call, result) = steps.singleOrNull() ?: return true
        return !(result.ok && call.name in SELF_CONFIRMING)
    }

    /** The reply for [steps]: [fallback] (the tools' sentences) unless the reply writer words them. */
    private suspend fun word(request: String, steps: List<Pair<ToolCall, ToolResult>>, fallback: String): String {
        if (!writes(steps)) return fallback
        val writer = replyWriter() ?: return fallback
        val input = ReplyInput(request, steps.map { (c, r) -> ReplyStep(c, r) }, names = homeNames())
        return try {
            writer.write(input).ifBlank { fallback }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fallback
        }
    }

    /** The reply to an acknowledgement: the reply writer's, from the request alone, else [fallback]. */
    private suspend fun acknowledge(request: String, fallback: String): String {
        val writer = replyWriter() ?: return fallback
        val input = ReplyInput(request, emptyList(), AssistantReply.Outcome.REPLIED, names = homeNames())
        return try {
            tidy(writer.write(input)).ifBlank { fallback }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fallback
        }
    }

    /** The home's own names, for [ReplyGuard]. */
    private fun homeNames(): List<String> {
        val devices = home.devices.value
        return (devices.map { it.name } + devices.mapNotNull { it.room } + TvApps.promptNames(home.config.value.tvApps)).distinct()
    }

    /**
     * [text] with a word spelled letter by letter joined back into one ("T V lights" → "TV lights", [SpelledLetters]),
     * small letters only into a word of the home's own names. Text without such letters is returned unchanged.
     */
    private fun spelledOut(text: String): String {
        if (text.isEmpty()) return text
        val devices = home.devices.value
        val config = home.config.value
        val names = devices.map { it.name } + devices.mapNotNull { it.room } + config.aliases.values.flatten() +
            config.tvApps.flatMap(TvApps::spokenNames)
        return SpelledLetters.join(text, names)
    }

    // ---- context -------------------------------------------------------------

    private fun freshAction(): LastAction? = lastAction?.takeIf { clock() - it.at <= contextMillis }

    private fun freshPending(): Pending? = pending?.takeIf { clock() - it.at <= contextMillis }

    private fun freshExchanges(): List<LlmExchange> {
        val cutoff = clock() - contextMillis
        return said.filter { it.at >= cutoff }.map { it.exchange }.takeLast(MAX_HISTORY)
    }

    private fun remember(text: String, reply: AssistantReply, tracker: Tracker) {
        val at = clock()
        if (reply.route != AssistantReply.Route.FAST_PATH) lastModelTurn = at
        val call = tracker.call
        if (call != null || tracker.before.isNotEmpty()) {
            // Preserve a recent lights undo snapshot across non-light TV calls so pausing the TV doesn't erase lights undo.
            val before = if (tracker.before.isNotEmpty()) {
                tracker.before.values.toList()
            } else {
                lastAction?.takeIf { at - it.at <= contextMillis }?.before.orEmpty()
            }
            // After a scene only "undo" applies: "turn it off" has nothing definite to refer to.
            lastAction = LastAction(call ?: ToolCall(SceneTool.NAME), before, at)
        }
        // A reply built from external text is not repeated to the model in later requests either.
        val answer = when {
            tracker.untrusted -> readOutNote(tracker.actions.filter { (call, _) -> tools.isUntrusted(call.name) }.map { (call, _) -> call.name })
            tracker.outside -> readOutNote(null)
            else -> reply.text
        }
        if (reply.route != AssistantReply.Route.UNAVAILABLE) {
            said = (said.filter { at - it.at <= contextMillis } + Said(LlmExchange(text, answer), at)).takeLast(MAX_HISTORY)
        }
    }

    /** The lights a call will change, as they are now. Groups are expanded to their members where known. */
    private fun affectedLights(call: ToolCall, devices: List<Device>): List<Device> {
        val byId = devices.associateBy { it.id }
        fun expand(d: Device): List<Device> = when {
            d.kind != DeviceKind.LIGHT_GROUP -> listOf(d)
            d.memberIds.isNotEmpty() -> d.memberIds.mapNotNull { byId[it] }.ifEmpty { listOf(d) }
            d.room != null -> devices.filter { it.kind == DeviceKind.LIGHT && it.room == d.room }.ifEmpty { listOf(d) }
            else -> listOf(d)
        }
        return when (call.name) {
            LightsTool.NAME -> EntityResolver(home.config.value).resolveLights(call.args.str("target"), devices)
                ?.devices?.flatMap(::expand)?.distinctBy { it.id }.orEmpty()
            SceneTool.NAME -> devices.filter { it.kind == DeviceKind.LIGHT }
            else -> emptyList()
        }
    }

    private suspend fun undo(last: LastAction?): AssistantReply {
        val (call, result) = putBack(last) ?: return AssistantReply(Say.Assistant.nothingToUndo(), AssistantReply.Route.FAST_PATH)
        return AssistantReply(result.message, AssistantReply.Route.FAST_PATH, listOf(call to result))
    }

    /** A correction's first step: the previous change taken back, recorded with this request's actions. */
    private suspend fun restore(last: LastAction?, tracker: Tracker) {
        putBack(last)?.let { tracker.actions += it }
    }

    /** Returns the lights [last] changed to their earlier state; null when there is nothing to put back. */
    private suspend fun putBack(last: LastAction?): Pair<ToolCall, ToolResult>? {
        val before = last?.before.orEmpty().filter { it.state.on != null }
        if (before.isEmpty()) return null
        val current = home.devices.value.associateBy { it.id }
        var applied = 0
        var failed = 0
        for (device in before) {
            for (command in restoreCommands(device, current[device.id])) {
                try {
                    home.execute(device.id, command)
                    applied++
                } catch (e: CommandException) {
                    failed++
                }
            }
        }
        // Undoing once uses up the snapshot; "turn it off" still refers to the same lights.
        lastAction = LastAction(last!!.call, emptyList(), clock())
        val result = when {
            applied == 0 -> ToolResult(false, Say.Assistant.undoFailed())
            failed > 0 -> ToolResult(true, Say.Assistant.undoPartly())
            else -> ToolResult(true, Say.Assistant.undone())
        }
        return ToolCall(UNDO, jsonArgs("devices" to before.size)) to result
    }

    companion object {
        private const val MAX_TOOL_ROUNDS = 3
        private const val MAX_CALLS_PER_ROUND = 6
        private const val MAX_HISTORY = 2

        /**
         * Tools whose result message is already a complete spoken answer, the same one the command
         * model's path speaks. Lookups whose answer may need interpreting (weather, time, home
         * status) are not here, and neither is any tool added later until it is checked.
         */
        private val SELF_CONFIRMING = setOf(
            LightsTool.NAME, SceneTool.NAME, TvTool.NAME, TvAppTool.NAME, RunRoutineTool.NAME,
            TimerTool.NAME, AlarmTool.NAME, ReminderTool.NAME, ListTool.NAME,
            // Their sentences are the whole answer, from fixed tables.
            ConvertUnitsTool.NAME, CookingTimeTool.NAME, FoodSafetyTool.NAME,
            // "Searching YouTube for The Bear." or What to watch numbered results on the tablet.
            SearchTvTool.NAME, WhatToWatchTool.NAME,
        )

        /** What a request the command model could not place gets when no language model can take it. */
        val DIDNT_UNDERSTAND: String get() = Say.Assistant.didntUnderstand()

        /** Name under which an undo appears in [AssistantReply.actions]; it is not a model tool. */
        const val UNDO = "undo"

        /** Commands that return [before] to its recorded power, brightness and white tone, as far as they are known. */
        fun restoreCommands(before: Device, now: Device?): List<Command> {
            val s = before.state
            return when (s.on) {
                null -> emptyList()
                false -> listOf(Command.SetPower(false))
                true -> buildList {
                    val kelvin = s.colorTempK
                    val rgb = s.rgb
                    if (kelvin != null && before.can(Capability.COLOR_TEMP)) {
                        if (now?.state?.colorTempK != kelvin) add(Command.SetColorTemp(kelvin))
                    } else if (rgb != null && before.can(Capability.COLOR)) {
                        if (now?.state?.rgb != rgb) add(Command.SetColor(rgb))
                    }
                    val level = s.level
                    if (level != null && level > 0f && before.can(Capability.DIM)) add(Command.SetLevel(level)) else add(Command.SetPower(true))
                }
            }
        }

        /** Removes markdown the speech synthesiser would read out. */
        fun tidy(text: String): String =
            text.replace(Regex("[*_#`]+"), "").replace(Regex("\\s+"), " ").trim()

        /**
         * The current time, given with each request rather than in the instructions so those can be reused: the language
         * pack's `command.time` with the date written in its `command.time_pattern` ("Now: Saturday 28 November 2026,
         * 18:25" in English, which FunctionGemma was trained on); the day and month names are in the household's language
         * ([ClockFormat.locale], English as before).
         */
        fun timePreamble(now: LocalDateTime): String {
            val prompts = Prompts.current
            return prompts.commandTime(now.format(DateTimeFormatter.ofPattern(prompts.commandTimePattern(), ClockFormat.current.locale)))
        }

        /**
         * What the model reads in the history in place of a reply built from outside text, which is never given back to
         * it: the names of the [untrusted] tools whose result was read out, or for none, a looked-up answer.
         */
        fun readOutNote(untrusted: List<String>?): String =
            if (untrusted != null) Prompts.current.commandReadOutResult(untrusted.joinToString()) else Prompts.current.commandReadOutLookup()

        /**
         * Fixed instructions: they change only when devices are added, removed or renamed, never
         * with the clock or device state, so an engine can process them once and reuse them.
         * [tvApps] are the household's TV app names ([TvApps.promptNames]), in an order that does not change with use.
         *
         * The instructions are the language pack's `command.system`. The home's names follow on lines whose labels
         * ([CompactFormat.Labels]) are the same in every language: FunctionGemma's short prompt is those lines.
         */
        fun systemPrompt(devices: List<Device>, tvApps: List<String> = emptyList()): String {
            val lights = devices.filter { it.kind == DeviceKind.LIGHT }
            val groups = devices.filter { it.kind == DeviceKind.LIGHT_GROUP }.map { it.name }
            val rooms = lights.mapNotNull { it.room }.distinct()
            val scenes = devices.filter { it.kind == DeviceKind.SCENE }.map { it.name }
            val hasTv = devices.any { it.kind == DeviceKind.TV }
            fun StringBuilder.line(label: String, items: List<String>) {
                if (items.isNotEmpty()) append(label).append(' ').append(items.take(40).joinToString(", ")).append('\n')
            }
            return buildString {
                // Wording measured with llmeval on Gemma 4 E2B (docs/LLM-EVAL.md, variant v4): each sentence
                // answers a failure seen with the earlier text. Change it only with a new measurement. FunctionGemma
                // never reads it (the compact formats keep only the name lines below), so in the app it reaches no
                // model; only llmeval's native format (`--format native`) gives it to one.
                append(Prompts.current.commandSystem()).append('\n')
                line(CompactFormat.Labels.LIGHTS, lights.map { it.name })
                line(CompactFormat.Labels.GROUPS, groups)
                line(CompactFormat.Labels.ROOMS, rooms)
                line(CompactFormat.Labels.SCENES, scenes)
                append(if (hasTv) CompactFormat.Labels.ONE_TV else CompactFormat.Labels.NO_TV).append('\n')
                if (hasTv) line(CompactFormat.Labels.TV_APPS, tvApps)
            }
        }
    }
}

package dev.privateassistant.app.models

import dev.privateassistant.core.i18n.LanguagePack
import dev.privateassistant.core.i18n.Languages
import dev.privateassistant.core.i18n.ModelRole

/**
 * One language pack's models, the "pack models" of docs/MODEL-PLAN.md's glossary (docs/ADDING-A-LANGUAGE.md §2.4; the
 * owner's decision 10 in docs/I18N-PLAN.md: one model set per language, installed when the language is chosen): the
 * [ModelCatalog] ids its pack.properties lists per role (`models.<role>`, the default first), with the models every
 * language shares. The app picks and checks its models through this: the Downloads page, the voice, the wake word, the
 * recogniser, the command tier and the talker. [of] the household's pack (AppGraph.packModels); [current] where no
 * graph is at hand.
 */
class PackModels private constructor(val pack: LanguagePack) {
    private fun role(role: ModelRole): List<ModelSpec> {
        val ids = pack.models[role] ?: throw IllegalArgumentException("${pack.tag} names no ${role.key} model (models.${role.key} in pack.properties)")
        return ids.map { id -> ModelCatalog.byId(id) ?: throw IllegalArgumentException("${pack.tag}: no model \"$id\" in ModelCatalog") }
    }

    /** The wake-word model. */
    val wake: ModelSpec = role(ModelRole.WAKE).first()

    /** Voice detection, the same for every language. */
    val vad: ModelSpec = ModelCatalog.VAD

    /**
     * The offline recognisers: the bundled one first, then the larger one used once it is installed, then the advanced
     * choices, used only when chosen in Settings ([recogniser]).
     */
    val speech: List<ModelSpec> = role(ModelRole.SPEECH)

    /** [speech] with how each is run, in the same order. */
    val recognisers: List<OfflineRecogniser> = speech.map { spec ->
        ModelCatalog.recognisers.firstOrNull { it.spec == spec } ?: throw IllegalArgumentException("${pack.tag}: ${spec.id} is not an offline recogniser")
    }

    /** What the voice needs before it can listen: the wake word, voice detection and the bundled recogniser. */
    val voiceModels: List<ModelSpec> = listOf(wake, vad, speech.first())

    /** The natural voices Settings → Voice → Speech offers, in the pack's order; the bundled one first. */
    val voices: List<NaturalVoice> = role(ModelRole.VOICE).map { spec ->
        ModelCatalog.naturalVoices.firstOrNull { it.spec == spec } ?: throw IllegalArgumentException("${pack.tag}: ${spec.id} is not a natural voice")
    }

    /** The voice answers fall back to when the chosen one is not installed. */
    val defaultVoice: NaturalVoice get() = voices.first()

    /** The command tier (FunctionGemma). */
    val commandTier: ModelSpec = role(ModelRole.COMMAND).first()

    /** The talker. */
    val talker: ModelSpec = role(ModelRole.TALKER).first()

    /** Every model this language uses, the shared ones included, in the catalog's order: the Downloads page and setup. */
    val all: List<ModelSpec> = ModelRole.entries.flatMap { pack.models[it].orEmpty() }.toSet()
        .let { ids -> ModelCatalog.all.filter { it.language == ModelCatalog.ANY_LANGUAGE || it.id in ids } }

    /**
     * The recogniser to transcribe with: the one chosen in Settings → Voice → Speech ([chosen], a model id) once it is
     * installed; otherwise, as before there was a choice, the second of [speech] (Moonshine Base) once it is installed,
     * else the bundled one. An advanced recogniser that is downloaded but not chosen is never used.
     */
    fun recogniser(chosen: String? = null, isReady: (ModelSpec) -> Boolean): OfflineRecogniser {
        recognisers.firstOrNull { it.spec.id == chosen }?.takeIf { isReady(it.spec) }?.let { return it }
        return recognisers.getOrNull(1)?.takeIf { isReady(it.spec) } ?: recognisers.first()
    }

    override fun toString(): String = "PackModels(${pack.tag})"

    companion object {
        private val made = java.util.concurrent.ConcurrentHashMap<String, PackModels>()

        /** [pack]'s models; throws when the pack names a role's model that is not in the catalog. */
        fun of(pack: LanguagePack): PackModels = made.getOrPut(pack.tag) { PackModels(pack) }

        /** The models of the pack in use ([Languages.current]: the household's, once AppGraph has read it). */
        val current: PackModels get() = of(Languages.current)
    }
}

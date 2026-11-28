package dev.privateassistant.core.i18n

import java.util.Locale

/**
 * The registry of language packs (docs/ADDING-A-LANGUAGE.md §2.2). English is the only one for now. Adding a language means a
 * folder `core/src/main/resources/lang/<tag>/` with the same files as English's (`LanguagePackTest` says which are
 * missing), one tag in [TAGS], and its models.
 */
object Languages {
    /** The language of a household that has not chosen one, and of every setting saved before the choice existed. */
    const val DEFAULT_TAG = "en"

    /** One line per language: the folder name under `lang/`, a canonical BCP 47 tag. */
    private val TAGS = listOf(DEFAULT_TAG)

    /** Every registered pack, the default first. Read from the resources once, on first use. */
    val all: List<LanguagePack> by lazy { TAGS.map(LanguagePack::load) }

    val DEFAULT: LanguagePack get() = all.first()

    @Volatile private var chosen: LanguagePack? = null

    /**
     * The household's pack, chosen once at start ([use]) as the recogniser's tag is: the one [Words.current] and
     * [dev.privateassistant.core.ClockFormat] read. English until then, and in tests.
     */
    val current: LanguagePack get() = chosen ?: DEFAULT

    /** Use [pack] from now on: its words, its locale for dates and numbers, and its replies ([Replies.use]). */
    fun use(pack: LanguagePack) {
        chosen = pack
        Replies.use(pack)
    }

    /**
     * The pack for [tag]: the one with that tag, else the one for its language ("en-GB" and "en_US" find English).
     * Null when no pack speaks it, or [tag] is null or not a language tag.
     */
    fun find(tag: String?): LanguagePack? {
        val locale = tag?.trim()?.replace('_', '-')?.let(Locale::forLanguageTag) ?: return null
        if (locale.language.isEmpty()) return null
        return all.firstOrNull { it.locale == locale } ?: all.firstOrNull { it.locale.language == locale.language }
    }

    /**
     * The pack a household's language setting means: [find], else the default. A tag this version has no pack for
     * (one saved by a later version, or edited by hand) gives English; the setting itself is left as it is.
     */
    fun of(tag: String?): LanguagePack = find(tag) ?: DEFAULT
}

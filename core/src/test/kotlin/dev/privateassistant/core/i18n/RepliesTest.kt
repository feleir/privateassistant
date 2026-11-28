package dev.privateassistant.core.i18n

import dev.privateassistant.core.CookingTimes
import dev.privateassistant.core.FoodSafety
import dev.privateassistant.core.KitchenUnits
import dev.privateassistant.core.WeatherProvider
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The replies catalogue (docs/ADDING-A-LANGUAGE.md §2.1, `replies.properties`): the typed keys in [Say] against English's
 * `lang/en/replies.properties`, and how a pack is read. Every pack's own completeness is [LanguagePackTest]'s.
 */
class RepliesTest {
    private val english = Replies.DEFAULT

    @Test
    fun everyTypedKeyIsInEnglishWithExactlyItsPlaceholders() {
        val declared = Say.groups.flatMap { it.keys }
        assertEquals(declared.size, declared.map { it.id }.toSet().size, "a key is declared twice")
        for (key in declared) {
            val message = english.message(key.id) ?: fail("${key.id} is declared in Say but not in lang/en/replies.properties")
            assertEquals(key.params.toSet(), message.placeholders.keys, "${key.id}'s placeholders")
            assertEquals(key.params.size, key.params.toSet().size, "${key.id} names a parameter twice")
        }
    }

    @Test
    fun everyEnglishReplyIsDeclared() {
        val keys = Say.groups.flatMap { it.keys }.map { it.id }.toSet()
        val families = Say.groups.flatMap { it.families }
        for (id in english.keys) {
            if (id in keys) continue
            val family = families.firstOrNull { id.startsWith(it.prefix + ".") } ?: fail("$id is in replies.properties but not declared in Say")
            val extra = english.message(id)!!.placeholders.keys - family.params.toSet()
            assertTrue(extra.isEmpty(), "$id uses $extra, which ${family.prefix} does not pass")
        }
        for (family in families) assertTrue(english.keys.any { it.startsWith(family.prefix + ".") }, "${family.prefix} has no reply")
    }

    /** The families' replies are exactly the tables' entries: none missing, none left over from an entry removed. */
    @Test
    fun theTablesAndTheirFamiliesMatch() {
        fun entries(family: ReplyFamily) = english.keys.filter { it.startsWith(family.prefix + ".") }.map { it.removePrefix(family.prefix + ".") }.toSet()

        val skies = (0..100).map(WeatherProvider::skyOf).toSet()
        assertEquals(skies, entries(Say.Weather.sky))
        assertEquals(KitchenUnits.units.map { it.key }.toSet(), entries(Say.Kitchen.unit))
        assertEquals(CookingTimes.foods.flatMap { f -> listOf(f.key) + f.styles.map { "${f.key}.$it" } }.toSet(), entries(Say.Kitchen.cooking))
        for (f in CookingTimes.foods) for (alias in f.styleAliases.values) assertTrue(alias in f.styles, "${f.key}: $alias")

        val questions = listOf("temperature", "fridge", "freezer", "left_out")
        val safety = entries(Say.Kitchen.safety)
        for (f in FoodSafety.foods) {
            assertTrue("${f.key}.name" in safety, "${f.key} has a name")
            assertTrue(listOf(f.temperature, f.fridge, f.freezer).any { it != null }, "${f.key} says something")
        }
        val known = FoodSafety.foods.flatMap { f -> listOf("${f.key}.name") + questions.map { "${f.key}.$it" } }.toSet()
        assertTrue((safety - known).isEmpty(), "replies for no food: ${safety - known}")
        // A food with its own left-out sentence does not also get the 2-hour rule, and the others have none of their own.
        assertEquals(setOf("bread.left_out"), safety.filter { it.endsWith(".left_out") }.toSet())
        assertEquals("Shop-bought bread keeps 14 to 18 days at room temperature.", FoodSafety.find("bread")!!.leftOut)
        assertNull(FoodSafety.find("butter")!!.leftOut)
    }

    @Test
    fun groupsArePrefixedByTheirName() {
        for (g in Say.groups) {
            for (k in g.keys) assertTrue(k.id.startsWith(g.prefix + "."), k.id)
            for (f in g.families) assertTrue(f.prefix.startsWith(g.prefix + "."), f.prefix)
        }
        assertEquals(Say.groups.size, Say.groups.map { it.prefix }.toSet().size)
    }

    @Test
    fun theAppSpeaksEnglishUntilAPackIsChosen() {
        assertSame(Replies.DEFAULT, Replies.current)
        assertEquals("en", Replies.current.pack.tag)
        assertSame(Replies.DEFAULT, Replies.of(Languages.DEFAULT))
    }

    private fun pack(tag: String, replies: String?): LanguagePack =
        LanguagePack.parse(tag, mapOf("tag" to tag, "name" to tag, "recognizer" to tag), open = { name: String ->
            if (replies != null && name.endsWith("/replies.properties")) replies.byteInputStream() as InputStream else null
        })

    @Test
    fun aPacksReplyIsUsedAndAMissingOneFallsBackToEnglish() {
        val ok = english.message(Say.Common.okay.id)!!.format(emptyMap(), PluralRules.of("en")!!)
        val es = Replies.load(pack("es", "common.okay=Vale.\nlights.not_found=No encuentro ninguna luz llamada {name}.\n"))
        assertEquals("Vale.", Say.Common.okay.format(es))
        assertEquals("No encuentro ninguna luz llamada Salón.", Say.Lights.notFound.format(es, "Salón"))
        // Not translated yet: English, rather than nothing said.
        assertEquals(Say.Tool.didntWork.format(english), Say.Tool.didntWork.format(es))
        assertEquals("Okay.", ok)
    }

    @Test
    fun aPackWithoutRepliesSpeaksEnglish() {
        val none = Replies.load(pack("es", null))
        assertEquals(Say.Common.okay.format(english), Say.Common.okay.format(none))
    }

    @Test
    fun aMalformedReplyFailsWhenThePackIsReadNamingTheKey() {
        val e = assertFailsWith<ReplyFormatException> { Replies.load(pack("es", "common.okay=Vale {.\n")) }
        assertTrue("common.okay" in e.message.orEmpty(), e.message)
    }

    @Test
    fun aPackWhoseLanguageHasNoPluralRuleIsRefused() {
        assertFailsWith<IllegalArgumentException> { Replies.load(pack("xx", "common.okay=Ok.\n")) }
    }

    @Test
    fun anUnknownKeyIsAnError() {
        assertFailsWith<IllegalArgumentException> { english.format("no.such.key") }
        assertNull(english.formatOrNull("no.such.key"))
    }

    @Test
    fun usingAPackChangesWhatTheTypedKeysSay() {
        val es = Replies.load(pack("es", "common.okay=Vale.\n"))
        try {
            Replies.use(es)
            assertEquals("Vale.", Say.Common.okay())
        } finally {
            Replies.use(Replies.DEFAULT)
        }
        assertEquals("Okay.", Say.Common.okay())
    }
}

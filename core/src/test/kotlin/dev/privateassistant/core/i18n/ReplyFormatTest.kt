package dev.privateassistant.core.i18n

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The replies catalogue's formatter (docs/ADDING-A-LANGUAGE.md §2.1, `replies.properties`): `{name}`, `{n, plural, …}` and `{x, select, …}`. */
class ReplyFormatTest {
    private val en = assertNotNull(PluralRules.of("en"))

    private fun f(text: String, vararg args: Pair<String, Any?>, rule: PluralRules.Rule = en) = ReplyFormat.parse(text).format(args.toMap(), rule)

    @Test
    fun plainTextIsKeptExactlyApostrophesAndHashesIncluded() {
        for (t in listOf("Okay.", "I couldn't find that.", "You're welcome.", "Wikipedia says:", "Room #2 isn't 'here'.", "  spaced  ", "")) {
            assertEquals(t, f(t))
        }
    }

    @Test
    fun argumentsAreReplacedByTheirValues() {
        assertEquals("I couldn't find a light called Lamp.", f("I couldn't find a light called {name}.", "name" to "Lamp"))
        assertEquals("Kitchen at 40 percent.", f("{name} at {level} percent.", "name" to "Kitchen", "level" to 40))
        assertEquals("Lamp, Lamp", f("{ name }, {name}", "name" to "Lamp"))
        assertEquals("7 and 2.5", f("{a} and {b}", "a" to 7L, "b" to 2.5))
        // An argument the message does not use is ignored: a family of keys passes the same arguments to each.
        assertEquals("Hi.", f("Hi.", "unused" to "x"))
    }

    @Test
    fun aMissingArgumentIsAnError() {
        assertFailsWith<IllegalArgumentException> { f("Hello {name}.") }
        assertFailsWith<IllegalArgumentException> { f("Hello {name}.", "name" to null) }
    }

    @Test
    fun pluralPicksTheCategoryAndHashIsTheNumber() {
        val m = "{count, plural, one {# alarm} other {# alarms}}"
        assertEquals("1 alarm", f(m, "count" to 1))
        assertEquals("2 alarms", f(m, "count" to 2))
        assertEquals("0 alarms", f(m, "count" to 0L))
        assertEquals("1.5 alarms", f(m, "count" to 1.5))
        assertEquals("1 alarm", f(m, "count" to 1.0))
    }

    @Test
    fun anExactValueBeatsTheCategory() {
        val m = "{n, plural, =0 {none} =1 {just one} one {one} other {# of them}}"
        assertEquals("none", f(m, "n" to 0))
        assertEquals("just one", f(m, "n" to 1))
        assertEquals("7 of them", f(m, "n" to 7))
    }

    @Test
    fun branchesKeepTheirSpacesAndHoldArguments() {
        val m = "Tomorrow{where, select, home {} other { in {place}}}: {n, plural, one {{n} day} other {{n} days}}."
        assertEquals("Tomorrow: 1 day.", f(m, "where" to "home", "place" to "x", "n" to 1))
        assertEquals("Tomorrow in Madrid: 3 days.", f(m, "where" to "away", "place" to "Madrid", "n" to 3))
    }

    @Test
    fun selectMatchesTheValueOrOther() {
        val m = "{action, select, on {{name} is already on.} other {{name} is already off.}}"
        assertEquals("Lamp is already on.", f(m, "action" to "on", "name" to "Lamp"))
        assertEquals("Lamp is already off.", f(m, "action" to "off", "name" to "Lamp"))
        assertEquals("Lamp is already off.", f(m, "action" to "anything", "name" to "Lamp"))
    }

    @Test
    fun hashInsideASelectInsideAPluralIsThePluralsNumber() {
        val m = "{n, plural, one {{kind, select, cup {# cup} other {# spoon}}} other {# items}}"
        assertEquals("1 cup", f(m, "n" to 1, "kind" to "cup"))
        assertEquals("1 spoon", f(m, "n" to 1, "kind" to "tea"))
        assertEquals("4 items", f(m, "n" to 4, "kind" to "cup"))
        // Outside a plural a hash is text.
        assertEquals("# 1", f("# {kind, select, a {1} other {2}}", "kind" to "a"))
    }

    @Test
    fun placeholdersAreListedWithTheirKindAndSelectors() {
        val m = ReplyFormat.parse("{name}: {n, plural, one {# {unit}} other {# {unit}s}} {on, select, on {on} other {off}}")
        assertEquals(
            mapOf("name" to ReplyFormat.Kind.PLAIN, "n" to ReplyFormat.Kind.PLURAL, "unit" to ReplyFormat.Kind.PLAIN, "on" to ReplyFormat.Kind.SELECT),
            m.placeholders,
        )
        assertEquals(mapOf("n" to setOf("one", "other"), "on" to setOf("on", "other")), m.selectors)
    }

    @Test
    fun malformedMessagesAreRefused() {
        for (bad in listOf(
            "Hello {name", "Hello name}", "{}", "{ }", "{na-me}", "{n, plural}", "{n, plural, one {x}}", "{n, plural, other {x}",
            "{n, plural, other x}", "{n, choice, other {x}}", "{n, select, a {x} a {y} other {z}}", "{n, plural, few {x} other {y}} {", "{n, plural, =x {a} other {b}}",
        )) {
            assertFailsWith<ReplyFormatException>(bad) { ReplyFormat.parse(bad) }
        }
    }

    @Test
    fun aNameUsedAsTwoKindsIsRefused() {
        assertFailsWith<ReplyFormatException> { ReplyFormat.parse("{n, select, a {x} other {y}} {n, plural, one {a} other {b}}") }
        // A plural's number may also be written plainly.
        assertEquals(mapOf("n" to ReplyFormat.Kind.PLURAL), ReplyFormat.parse("{n} {n, plural, one {day} other {days}}").placeholders)
    }

    @Test
    fun englishAndSpanishPluralRulesAreCldrs() {
        assertEquals(setOf("one", "other"), en.categories)
        assertEquals("one", en.category(1))
        for (n in listOf<Number>(0, 2, 1.5, 0.5, 1_000_000)) assertEquals("other", en.category(n), "$n")
        val es = assertNotNull(PluralRules.of("es"))
        assertEquals(setOf("one", "many", "other"), es.categories)
        assertEquals("one", es.category(1))
        assertEquals("many", es.category(1_000_000))
        assertEquals("many", es.category(3_000_000L))
        for (n in listOf<Number>(0, 2, 1.5, 1_000_001, 999_999)) assertEquals("other", es.category(n), "$n")
        assertNull(PluralRules.of("xx"))
        assertTrue("other" in en.categories && "other" in es.categories)
    }
}

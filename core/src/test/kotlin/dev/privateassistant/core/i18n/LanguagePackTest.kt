package dev.privateassistant.core.i18n

import dev.privateassistant.core.Colors
import dev.privateassistant.core.CookingTimes
import dev.privateassistant.core.FoodSafety
import dev.privateassistant.core.Ingredients
import dev.privateassistant.core.KitchenUnits
import dev.privateassistant.core.Text
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The completeness test of docs/ADDING-A-LANGUAGE.md §2.1: every registered pack has what the default pack (English) has,
 * so a new language is checked here before it reaches the tablet.
 *
 * What exists after phase 0.2 is each pack's identity (`lang/<tag>/pack.properties`). The checks for the files later
 * steps add are already here and run as soon as English has the file; each is marked with the step that fills it:
 *
 * - **0.4** `replies.properties`: [everyPackHasTheDefaultPacksReplies] (keys, and placeholders by the formatter's parser);
 * - **0.6** `values.json`, `guards.json`, `lookup.json`, `speech.json`: [everyPackHasTheDefaultPacksWordsAndPrompts]
 *   (the same tables, none empty) and [everyPackLoadsThroughItsReaders] (the shapes [Words] reads, and the keys they
 *   name); **0.6b** `prompts.properties`, in the first test (the same keys, each parsing with English's placeholders);
 * - **0.7** model specs (`models.<role>` in `pack.properties`) and the command model's folder (`nlu`):
 *   [everyPackNamesAModelForEachRoleTheDefaultPackHas]; that the ids are in `ModelCatalog` with the pack's language
 *   is checked in `:app` (ModelCatalogTest.everyModelAPackNamesIsInTheCatalogInThePacksLanguage).
 *
 * Android's `strings.xml` (0.3) is checked by lint's `MissingTranslation`, not here.
 */
class LanguagePackTest {
    private val packs = Languages.all
    private val default = Languages.DEFAULT

    @Test
    fun theRegistryIsWellFormed() {
        assertTrue(packs.isNotEmpty())
        assertEquals(packs.size, packs.map { it.tag.lowercase(Locale.ROOT) }.toSet().size, "tags are unique")
        assertEquals(packs.size, packs.map { it.locale.language }.toSet().size, "one pack per language (one model set per language)")
        assertTrue(default in packs, "the default pack is registered")
    }

    @Test
    fun everyPackHasAWellFormedIdentity() {
        for (pack in packs) {
            assertEquals(pack.tag, Locale.forLanguageTag(pack.tag).toLanguageTag(), "${pack.tag} is a canonical BCP 47 tag")
            assertTrue(pack.locale.language.isNotEmpty(), "${pack.tag} names a language")
            assertTrue(pack.name.isNotBlank(), "${pack.tag} has its name in its own language")
            val recognizer = Locale.forLanguageTag(pack.recognizerTag(Locale.ROOT))
            assertEquals(pack.locale.language, recognizer.language, "${pack.tag}'s recogniser speaks the pack's language")
            assertNotNull(pack.text(PackFile.PACK), "${pack.tag} has ${pack.folder}/${PackFile.PACK.fileName}")
        }
    }

    /** Each folder under `lang/` is a registered pack holding only files a pack is known to have (no typos, no strays). */
    @Test
    fun thePackFoldersMatchTheRegistry() {
        val root = langFolder() ?: return
        val folders = root.listFiles { f -> f.isDirectory }!!.map { it.name }.sorted()
        assertEquals(packs.map { it.tag }.sorted(), folders, "every pack folder is in Languages.TAGS, and every tag has a folder")
        val known = PackFile.entries.map { it.fileName }.toSet()
        for (folder in folders) {
            val strays = File(root, folder).list()!!.filterNot { it in known }
            assertTrue(strays.isEmpty(), "lang/$folder holds files no PackFile names: $strays")
        }
    }

    // --- Phase 0.4: the replies catalogue.

    /**
     * Every pack has English's reply keys, each parsing with the app's own formatter ([ReplyFormat], through
     * [Replies.load]) and having the same placeholders, names and kinds (plain, plural, select), as English's; a
     * plural uses only its language's CLDR categories ([PluralRules]), or exact `=N` values.
     */
    @Test
    fun everyPackHasTheDefaultPacksReplies() {
        val expected = Replies.DEFAULT
        assertTrue(expected.keys.isNotEmpty(), "${default.tag} has ${PackFile.REPLIES.fileName}")
        for (pack in packs) {
            val entries = pack.properties(PackFile.REPLIES) ?: fail("${pack.tag} has no ${PackFile.REPLIES.fileName}")
            assertEquals(expected.keys.sorted(), entries.keys.sorted(), "${pack.tag}'s reply keys")
            for ((key, text) in entries) assertTrue(text.isNotBlank(), "${pack.tag}: $key is blank")
            val replies = Replies.load(pack)
            for (key in expected.keys) {
                val own = replies.message(key)!!
                assertEquals(expected.message(key)!!.placeholders, own.placeholders, "${pack.tag}: $key's placeholders")
                for ((name, branches) in own.selectors) {
                    if (own.placeholders[name] != ReplyFormat.Kind.PLURAL) continue
                    val unknown = branches.filterNot { it.startsWith("=") }.toSet() - replies.plural.categories
                    assertTrue(unknown.isEmpty(), "${pack.tag}: $key's {$name} has $unknown, which are not plural forms of \"${pack.locale.language}\"")
                }
            }
        }
    }

    // --- Phase 0.6: value words, guard words, lookups and speech words; 0.6b: the talker's prompts.

    /** The JSON files of a pack, each read by [Words]. */
    private val wordFiles = listOf(PackFile.VALUES, PackFile.GUARDS, PackFile.LOOKUP, PackFile.SPEECH)

    @Test
    fun everyPackHasTheDefaultPacksWordsAndPrompts() {
        for (file in wordFiles) {
            val expected = tables(file, default, default.text(file) ?: fail("${default.tag} has no ${file.fileName}"))
            for (pack in packs) {
                val text = pack.text(file) ?: fail("${pack.tag} has no ${file.fileName}")
                val own = tables(file, pack, text)
                assertEquals(expected.keys.sorted(), own.keys.sorted(), "${pack.tag}'s tables in ${file.fileName}")
                for ((name, table) in own) {
                    val keys = (table as? JsonObject)?.keys ?: continue
                    assertEquals((expected[name] as JsonObject).keys.sorted(), keys.sorted(), "${pack.tag}'s ${file.fileName}: $name's entries")
                }
            }
        }
        // 0.6b: the prompts. The same keys as English's, none blank, each parsing with the formatter ([Prompts.load]) and
        // having English's placeholders, all plain values (a prompt has no plural or select).
        val prompts = default.properties(PackFile.PROMPTS) ?: fail("${default.tag} has no ${PackFile.PROMPTS.fileName}")
        val expected = Prompts.load(default)
        for (pack in packs) {
            val own = pack.properties(PackFile.PROMPTS) ?: fail("${pack.tag} has no ${PackFile.PROMPTS.fileName}")
            assertEquals(prompts.keys.sorted(), own.keys.sorted(), "${pack.tag}'s prompts")
            for ((key, text) in own) assertTrue(text.isNotBlank(), "${pack.tag}: $key is blank")
            val parsed = Prompts.load(pack)
            for (key in prompts.keys) {
                val placeholders = parsed.message(key)!!.placeholders
                assertEquals(expected.message(key)!!.placeholders, placeholders, "${pack.tag}: $key's placeholders")
                assertTrue(placeholders.values.all { it == ReplyFormat.Kind.PLAIN }, "${pack.tag}: $key has a plural or select")
            }
        }
    }

    /**
     * Each pack loads through the readers the code uses ([Words.load]: every table of the shape [ValueWords],
     * [GuardWords], [LookupWords] and [SpeechWords] declare, no key missing or unknown), so a table of the wrong shape
     * fails here and not on the tablet; and what the tables name exists in the code.
     */
    @Test
    fun everyPackLoadsThroughItsReaders() {
        for (pack in packs) {
            val words = Words.load(pack)
            val values = words.values
            val kitchen = values.kitchen
            fun known(table: String, keys: Set<String>, allowed: Collection<String>) =
                assertTrue(allowed.containsAll(keys), "${pack.tag}: $table names ${keys - allowed.toSet()}, which the code does not have")
            known("kitchen.units", kitchen.units.keys, KitchenUnits.keys)
            known("kitchen.ingredients", kitchen.ingredients.keys, Ingredients.keys)
            known("kitchen.cooking", kitchen.cooking.keys, CookingTimes.keys)
            known("kitchen.cooking_styles", kitchen.cookingStyles.keys, CookingTimes.keys)
            known("kitchen.safety", kitchen.safety.keys, FoodSafety.keys)
            known("kitchen.safety_questions", kitchen.safetyQuestions.values.toSet(), FoodSafety.QUESTIONS)
            for ((food, styles) in kitchen.cookingStyles) known("kitchen.cooking_styles.$food", styles.values.toSet(), CookingTimes.foods.first { it.key == food }.styles)
            val slots = values.slots
            known("slots.colors", slots.colors.values.toSet(), Colors.rgb.keys)
            known("slots.whites", slots.whites.values.toSet(), Colors.kelvin.keys)
            // A comparative ("warmer") is read as a white tone's word.
            known("slots.comparatives", slots.comparatives.values.toSet(), slots.whites.keys)
            for (word in slots.colors.keys + slots.whites.keys + values.reminders.genericAlarmLabels +
                values.watch.ordinals.keys + values.watch.yes + values.watch.no + values.watch.fillers) {
                assertEquals(word.lowercase(Locale.ROOT), word, "${pack.tag}: \"$word\" is compared in lower case")
            }
            assertTrue(values.watch.ordinals.values.all { it >= 1 }, "${pack.tag}: watch.ordinals are 1-based")
            for (start in slots.todoLists) {
                assertTrue(start.all(Char::isLetter) && Text.fold(start) == start, "${pack.tag}: slots.todo_lists \"$start\" is compared with a name's letters only, folded")
            }
            slots.itemPluralRules // a pattern that does not compile fails here
            assertEquals(DayOfWeek.entries.toSet(), values.days.byWord.values.toSet(), "${pack.tag}: days.names has every day")
            Regex(values.days.weekdaysPattern) // a pattern that does not compile fails here
            for ((pattern, _) in values.durations.rewrites) Regex(pattern)
            for (p in listOf(values.dates.long, values.dates.short, values.dates.monthDay, values.dates.weekdayShort, values.dates.weekdayDate)) {
                DateTimeFormatter.ofPattern(p, pack.locale).format(LocalDate.of(2026, 11, 28))
            }
            assertTrue(words.speech.wakeCarriers.all { "{w}" in it }, "${pack.tag}: every wake carrier has {w}")
            assertTrue(words.guards.reply.on.isNotBlank() && words.guards.reply.off.isNotBlank(), "${pack.tag}: the guard's state words")
        }
    }

    /**
     * The top-level tables of a pack's JSON file. Every table holds something, and so does every list and map in it at
     * any depth (an entry with nothing to say is left out instead), and no string is empty.
     */
    private fun tables(file: PackFile, pack: LanguagePack, text: String): JsonObject {
        val root = Json.parseToJsonElement(text) as? JsonObject ?: fail("${pack.tag}'s ${file.fileName} is not a JSON object")
        for ((key, value) in root) assertTrue(!value.isEmpty(top = true), "${pack.tag}'s ${file.fileName}: $key is empty")
        fun walk(path: String, e: JsonElement) {
            assertTrue(!e.isEmpty(top = false), "${pack.tag}'s ${file.fileName}: $path is empty")
            when (e) {
                is JsonArray -> e.forEachIndexed { i, x -> walk("$path[$i]", x) }
                is JsonObject -> e.forEach { (k, x) -> walk("$path.$k", x) }
                is JsonPrimitive -> {}
            }
        }
        for ((key, value) in root) walk(key, value)
        return root
    }

    /** At the top a table's text must not be blank; inside, a string may be a space (a replacement), not nothing. */
    private fun JsonElement.isEmpty(top: Boolean): Boolean = when (this) {
        is JsonArray -> isEmpty()
        is JsonObject -> isEmpty()
        is JsonPrimitive -> isString && (if (top) content.isBlank() else content.isEmpty())
    }

    // --- Phase 0.7: models per language.

    /**
     * Every pack names a model for every role and its command model's folder, which holds the three files
     * `nlu/train/export.py` writes there (and intents.json). That each id is in the app's `ModelCatalog`, pinned and
     * marked with the pack's language, is checked in `:app`, where the catalog is (ModelCatalogTest).
     */
    @Test
    fun everyPackNamesAModelForEachRoleTheDefaultPackHas() {
        assertEquals(ModelRole.entries.toSet(), default.models.keys, "${default.tag} names a model for every role")
        for (pack in packs) {
            assertEquals(default.models.keys, pack.models.keys, "${pack.tag} names a model for the same roles as ${default.tag}")
            for ((role, ids) in pack.models) assertEquals(ids.distinct(), ids, "${pack.tag}: ${role.key} lists an id twice")
            val nlu = assertNotNull(pack.nluAssets, "${pack.tag} names its command model's folder (nlu)")
            // The repository's nlu/assets is the app's asset folder (app/build.gradle.kts); this test runs in core/.
            val dir = File("../nlu/assets/$nlu")
            for (file in listOf("model.bin", "vocab.txt", "intents.json")) assertTrue(File(dir, file).isFile, "${pack.tag}: no $file in $dir")
        }
    }

    /** `lang/` on the test class path as a folder (it is one in this module's tests); null when it is packed in a jar. */
    private fun langFolder(): File? {
        val url = javaClass.getResource("/${LanguagePack.ROOT}/${default.tag}/${PackFile.PACK.fileName}") ?: fail("no English pack on the class path")
        if (url.protocol != "file") return null
        return File(url.toURI()).parentFile.parentFile
    }
}

package dev.privateassistant.core

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The food-safety kitchen tool (Kitchen.kt, [FoodSafety]): safe inside temperatures from the USDA FSIS chart and
 * fridge and freezer times from USDA FoodKeeper, from a small bundled table, deterministic and offline. No key-less
 * online source answers these (docs/LOOKUP-SOURCES.md).
 */
class FoodSafetyTest {
    private var system = MeasurementSystem.METRIC
    private val tool = FoodSafetyTool { system }

    private suspend fun ask(food: String, about: String? = null): ToolResult = tool.invoke(jsonArgs("food" to food, "about" to about))

    private suspend fun said(food: String, about: String? = null): String {
        val r = ask(food, about)
        assertTrue(r.ok, r.message)
        return r.message
    }

    // ---- safe inside temperatures (USDA FSIS) ------------------------------------------

    @Test
    fun poultryIs74CelsiusOr165Fahrenheit() = runTest {
        assertEquals("Cook chicken to 74 degrees Celsius in the thickest part.", said("chicken", "temperature"))
        system = MeasurementSystem.US
        assertEquals("Cook chicken to 165 degrees Fahrenheit in the thickest part.", said("chicken", "temperature"))
        for (food in listOf("whole_chicken", "turkey", "duck", "ground_poultry", "stuffing")) assertTrue("165 degrees Fahrenheit" in said(food, "temperature"), food)
    }

    @Test
    fun wholeCutsAre63CelsiusWithARest() = runTest {
        assertEquals(
            "Cook beef steaks, chops and roasts to 63 degrees Celsius inside, then let the meat rest for at least 3 minutes.",
            said("beef", "temperature"),
        )
        system = MeasurementSystem.US
        for (food in listOf("beef", "lamb", "pork", "raw_ham")) {
            val m = said(food, "temperature")
            assertTrue("145 degrees Fahrenheit" in m && "3 minutes" in m, "$food: $m")
        }
    }

    @Test
    fun mincedMeatIs71Celsius() = runTest {
        assertTrue("71 degrees Celsius" in said("ground_meat", "temperature"))
        assertTrue("71 degrees Celsius" in said("sausages", "temperature"))
        assertTrue("71 degrees Celsius" in said("game", "temperature"))
        system = MeasurementSystem.US
        assertTrue("160 degrees Fahrenheit" in said("ground_meat", "temperature"))
    }

    @Test
    fun fishEggsAndShellfish() = runTest {
        val fish = said("fish", "temperature")
        assertTrue("63 degrees Celsius" in fish && "fork" in fish, fish)
        assertTrue("63 degrees Celsius" in said("salmon", "temperature"))
        val eggs = said("eggs", "temperature")
        assertTrue("firm" in eggs && "71 degrees Celsius" in eggs, eggs)
        assertTrue("71 degrees Celsius" in said("egg_dishes", "temperature"))
        assertTrue("opaque" in said("prawns", "temperature"))
        assertTrue("shells open" in said("mussels", "temperature"))
    }

    @Test
    fun leftoversAreReheatedTo74Celsius() = runTest {
        val m = said("leftovers", "temperature")
        assertTrue("74 degrees Celsius" in m && "rolling boil" in m, m)
        for (food in listOf("cooked_chicken", "cooked_rice", "cooked_pasta", "cooked_fish", "cooked_vegetables", "pizza", "casserole")) {
            assertTrue("74 degrees Celsius" in said(food, "temperature"), food)
        }
        assertTrue("rolling boil" in said("soup", "temperature"))
        // A cooked ham packaged in a USDA-inspected plant needs only 60 degrees.
        val ham = said("ham", "temperature")
        assertTrue("74 degrees Celsius" in ham && "60 degrees Celsius" in ham, ham)
    }

    // ---- fridge and freezer (USDA FoodKeeper) --------------------------------------------

    @Test
    fun fridgeTimes() = runTest {
        assertEquals("Raw chicken keeps 1 to 2 days in the fridge.", said("chicken", "fridge"))
        assertEquals("Leftovers keep 3 to 4 days in the fridge.", said("leftovers", "fridge"))
        assertTrue("1 to 2 days" in said("ground_meat", "fridge"))
        assertTrue("1 to 2 days" in said("fish", "fridge"))
        assertTrue("3 to 5 weeks" in said("eggs", "fridge"))
        assertTrue("3 to 4 days" in said("cooked_rice", "fridge"))
        assertTrue("3 to 4 days" in said("soup", "fridge"))
        assertTrue("3 to 5 days" in said("beef", "fridge"))
        assertTrue("date on the carton" in said("milk", "fridge"))
    }

    @Test
    fun freezerTimesAreForQuality() = runTest {
        assertEquals("Raw chicken pieces keep 9 months in the freezer for best quality.", said("chicken", "freezer"))
        assertTrue("3 to 4 months" in said("ground_meat", "freezer"))
        assertTrue("2 to 3 months" in said("soup", "freezer"))
        assertTrue("4 to 12 months" in said("beef", "freezer"))
        assertTrue("Don't freeze" in said("hard_boiled_eggs", "freezer"))
        assertTrue("shell" in said("eggs", "freezer"))
    }

    @Test
    fun leftOutIsTheTwoHourRule() = runTest {
        assertEquals(
            "Don't leave cooked rice out of the fridge for more than 2 hours, or 1 hour when it's above 32 degrees Celsius. Throw away any left out longer.",
            said("cooked_rice", "left_out"),
        )
        system = MeasurementSystem.US
        assertTrue("90 degrees Fahrenheit" in said("chicken", "left_out"))
        assertTrue("room temperature" in said("bread", "left_out"))
    }

    @Test
    fun withNothingAskedItSaysTheTemperatureAndTheStorage() = runTest {
        assertEquals(
            "Cook chicken to 74 degrees Celsius in the thickest part. Raw chicken keeps 1 to 2 days in the fridge. " +
                "Raw chicken pieces keep 9 months in the freezer for best quality.",
            said("chicken"),
        )
        // No temperature for milk: its storage.
        assertEquals(said("milk", "fridge") + " " + said("milk", "freezer"), said("milk"))
        // An unknown question falls back to everything known, as cooking_time's unknown style does.
        assertEquals(said("chicken"), said("chicken", "best way to marinate"))
    }

    // ---- read leniently: aliases only normalise a value the model gave ----------------------

    @Test
    fun foodsAndQuestionsAreReadLeniently() = runTest {
        assertEquals(said("ground_meat", "temperature"), said("minced", "temperature"))
        assertEquals(said("ground_meat", "fridge"), said("mince", "fridge"))
        assertEquals(said("ground_meat", "fridge"), said("Ground beef", "fridge"))
        assertEquals(said("prawns", "freezer"), said("shrimp", "freezer"))
        assertEquals(said("raw_ham", "temperature"), said("gammon", "temperature"))
        assertEquals(said("cooked_rice", "fridge"), said("cooked rice", "fridge"))
        assertEquals(said("chicken", "fridge"), said("chicken", "refrigerator"))
        assertEquals(said("chicken", "freezer"), said("chicken", "frozen"))
        assertEquals(said("leftovers", "temperature"), said("leftovers", "reheat"))
        assertEquals(said("chicken", "left_out"), said("chicken", "room temperature"))
    }

    // ---- what it cannot say ------------------------------------------------------------------

    @Test
    fun whatTheTableLacksIsSaidPlainly() = runTest {
        val unknown = ask("haggis")
        assertFalse(unknown.ok)
        assertTrue("haggis" in unknown.message, unknown.message)
        val milk = ask("milk", "temperature")
        assertFalse(milk.ok)
        assertEquals("I don't have a safe cooking temperature for milk.", milk.message)
        assertFalse(ask("casserole", "freezer").ok)
        assertFalse(ask("butter", "left_out").ok)
        assertFalse(tool.invoke(JsonObject(emptyMap())).ok)
    }

    // ---- the table and the declaration (for the next training round) ------------------------------

    @Test
    fun theTableIsSmallAndEveryAnswerIsInTheChosenUnits() = runTest {
        val temperatures = FoodSafety.foods.count { it.temperature != null }
        val storage = FoodSafety.foods.count { it.fridge != null || it.freezer != null }
        assertTrue(temperatures in 20..30, "$temperatures temperatures")
        assertTrue(storage in 30..40, "$storage storage times")
        for (s in MeasurementSystem.entries) {
            system = s
            for (food in FoodSafety.keys) for (about in FoodSafety.QUESTIONS + listOf<String?>(null)) {
                val r = ask(food, about)
                if (!r.ok) continue
                val m = r.message
                assertTrue(m.endsWith("."), m)
                assertFalse("[" in m || "|" in m || "{" in m, m)
                if (s == MeasurementSystem.US) assertFalse("Celsius" in m, "$food $about: $m")
                else assertFalse("Fahrenheit" in m, "$food $about: $m")
            }
        }
    }

    @Test
    fun theSpecIsCleanAndListsTheTable() {
        val spec = tool.spec
        assertEquals("food_safety", spec.name)
        val props = spec.parameters["properties"]!!.jsonObject
        assertEquals(setOf("food", "about"), props.keys)
        assertEquals(listOf("food"), (spec.parameters["required"] as JsonArray).map { it.jsonPrimitive.content })
        assertEquals(FoodSafety.keys, props["food"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("temperature", "fridge", "freezer", "left_out"), props["about"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(spec.untrustedOutput)
        assertEquals(listOf("convert_units", "cooking_time", "food_safety"), KitchenTools.all().map { it.spec.name })
    }

    @Test
    fun itWorksThroughTheRegistry() = runTest {
        val registry = ToolRegistry(KitchenTools.all { MeasurementSystem.US })
        assertEquals(
            "Cook chicken to 165 degrees Fahrenheit in the thickest part.",
            registry.invoke(ToolCall("food_safety", jsonArgs("food" to "chicken", "about" to "temperature"))).message,
        )
    }
}

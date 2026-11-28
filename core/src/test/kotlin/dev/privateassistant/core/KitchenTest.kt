package dev.privateassistant.core

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The built-in kitchen tools (Kitchen.kt): unit conversions and cooking times from small tables, deterministic and
 * offline. Only 9 of 40 kitchen questions got a useful Wikipedia summary, and none of the times or conversions did.
 */
class KitchenTest {
    /** The household's measures, as Settings → Display → Units sets them. The older tests below are in US measures (the 240 ml cup). */
    private var system = MeasurementSystem.US
    private val convert = ConvertUnitsTool { system }
    private val times = CookingTimeTool { system }

    private suspend fun convert(amount: String, from: String, to: String?, ingredient: String? = null): ToolResult =
        convert.invoke(jsonArgs("amount" to amount, "from" to from, "to" to to, "ingredient" to ingredient))

    private suspend fun said(amount: String, from: String, to: String?, ingredient: String? = null): String {
        val r = convert(amount, from, to, ingredient)
        assertTrue(r.ok, r.message)
        return r.message
    }

    // ---- metric, the default: the 250 ml cup -----------------------------------------

    @Test
    fun metricIsTheDefault() = runTest {
        assertEquals("1 cup is 250 millilitres.", ConvertUnitsTool().invoke(jsonArgs("amount" to "1", "from" to "cup", "to" to "millilitre")).message)
        assertTrue("200 degrees Celsius" in CookingTimeTool().invoke(jsonArgs("food" to "salmon")).message)
        assertEquals(MeasurementSystem.METRIC, HomeConfig().measurement)
    }

    @Test
    fun theMetricCupIs250Millilitres() = runTest {
        system = MeasurementSystem.METRIC
        assertEquals("1 cup is 250 millilitres.", said("1", "cup", "millilitre"))
        assertEquals("300 millilitres is about 1 and a quarter cups.", said("300", "millilitre", "cup"))
        assertEquals("1 litre is 4 cups.", said("1", "litre", "cup"))
        // The spoons are the same in both: 15 and 5 ml.
        assertEquals("1 tablespoon is 15 millilitres.", said("1", "tablespoon", "millilitre"))
        assertEquals("1 teaspoon is 5 millilitres.", said("1", "teaspoon", "millilitre"))
        assertEquals("Half a cup is 125 millilitres.", said("1/2", "cup", "millilitre"))
    }

    @Test
    fun ingredientWeightsScaleWithTheCup() = runTest {
        system = MeasurementSystem.METRIC
        // 120 g in a 240 ml cup is 125 g in a 250 ml one: the table is used per millilitre, not per cup.
        assertEquals("1 cup of flour is 125 grams.", said("1", "cup", "gram", "flour"))
        assertEquals("250 grams of flour is 2 cups.", said("250", "gram", "cup", "flour"))
        assertEquals("1 tablespoon of butter is about 14 grams.", said("1", "tablespoon", "gram", "butter"))
        system = MeasurementSystem.US
        assertEquals("1 cup of flour is 120 grams.", said("1", "cup", "gram", "flour"))
    }

    @Test
    fun unitsTheUserNamesAlwaysWin() = runTest {
        for (s in MeasurementSystem.entries) {
            system = s
            assertEquals("350 degrees Fahrenheit is about 177 degrees Celsius.", said("350", "fahrenheit", "celsius"), s.name)
            assertEquals("180 degrees Celsius is 356 degrees Fahrenheit.", said("180", "celsius", "fahrenheit"), s.name)
            assertEquals("1 pound is about 455 grams.", said("1", "pound", "gram"), s.name)
            assertEquals("100 grams is about 3.5 ounces.", said("100", "gram", "ounce"), s.name)
        }
    }

    @Test
    fun withNoTargetTheAnswerIsInTheChosenMeasures() = runTest {
        system = MeasurementSystem.METRIC
        assertEquals("350 degrees Fahrenheit is about 177 degrees Celsius.", said("350", "fahrenheit", null))
        assertEquals("Gas mark 4 is about 177 degrees Celsius.", said("4", "gas_mark", null))
        assertEquals("8 ounces is about 225 grams.", said("8", "ounce", null))
        assertEquals("3 pounds is about 1.36 kilograms.", said("3", "pound", null))
        assertEquals("2 cups is 500 millilitres.", said("2", "cup", null))
        assertEquals("6 cups is 1.5 litres.", said("6", "cup", null))
        // Already in the chosen measures: the other ones, so the question still gets an answer.
        assertEquals("180 degrees Celsius is 356 degrees Fahrenheit.", said("180", "celsius", null))
        system = MeasurementSystem.US
        assertEquals("180 degrees Celsius is 356 degrees Fahrenheit.", said("180", "celsius", null))
        assertEquals("Gas mark 4 is 350 degrees Fahrenheit.", said("4", "gas_mark", null))
        assertEquals("200 grams is about 7 ounces.", said("200", "gram", null))
        assertEquals("1 kilogram is about 2.2 pounds.", said("1", "kilogram", null))
        assertEquals("500 millilitres is about 2 cups.", said("500", "millilitre", null))
        assertEquals("30 millilitres is 2 tablespoons.", said("30", "millilitre", null))
        assertEquals("10 millilitres is 2 teaspoons.", said("10", "millilitre", null))
        assertEquals("350 degrees Fahrenheit is about 177 degrees Celsius.", said("350", "fahrenheit", null))
    }

    @Test
    fun cookingTimesUseTheChosenMeasures() = runTest {
        system = MeasurementSystem.METRIC
        val metric = time("chicken_breast").message
        assertTrue("200 degrees Celsius" in metric && "74 degrees Celsius" in metric, metric)
        assertTrue("450 grams" in time("whole_chicken").message)
        assertTrue("2 centimetres" in time("steak").message)
        system = MeasurementSystem.US
        assertEquals(
            "A chicken breast takes 20 to 25 minutes in the oven at 400 degrees Fahrenheit, until it is 165 degrees Fahrenheit in the middle.",
            time("chicken_breast").message,
        )
        assertEquals(
            "A whole chicken takes about 20 minutes per pound plus 20 minutes at 375 degrees Fahrenheit, until it is 165 degrees Fahrenheit in the thickest part.",
            time("whole_chicken").message,
        )
        assertEquals("A salmon fillet takes 12 to 15 minutes in the oven at 400 degrees Fahrenheit.", time("salmon").message)
        assertTrue("three quarters of an inch thick" in time("steak", "rare").message, time("steak", "rare").message)
        for (food in CookingTimes.keys) {
            val m = time(food).message
            assertFalse("Celsius" in m || "grams" in m || "centimetre" in m, "$food in US measures: $m")
            assertFalse("[" in m || "|" in m, m)
        }
        system = MeasurementSystem.METRIC
        for (food in CookingTimes.keys) {
            val m = time(food).message
            assertFalse("Fahrenheit" in m || "pound" in m || "inch" in m, "$food in metric: $m")
            assertFalse("[" in m || "|" in m, m)
        }
    }

    // ---- volume and weight -------------------------------------------------

    @Test
    fun spoonsCupsAndMillilitres() = runTest {
        assertEquals("1 cup is 240 millilitres.", said("1", "cup", "millilitre"))
        assertEquals("1 tablespoon is 3 teaspoons.", said("1", "tablespoon", "teaspoon"))
        assertEquals("1 cup is 16 tablespoons.", said("1", "cup", "tablespoon"))
        assertEquals("1 litre is about 4 and a quarter cups.", said("1", "litre", "cup"))
        assertEquals("100 millilitres is about 6 and three quarter tablespoons.", said("100", "millilitre", "tablespoon"))
        assertEquals("2 fluid ounces is 60 millilitres.", said("2", "fluid_ounce", "millilitre"))
    }

    @Test
    fun gramsOuncesAndPounds() = runTest {
        assertEquals("1 pound is about 455 grams.", said("1", "pound", "gram"))
        assertEquals("8 ounces is about 225 grams.", said("8", "ounce", "gram"))
        assertEquals("1 kilogram is about 2.2 pounds.", said("1", "kilogram", "pound"))
        assertEquals("100 grams is about 3.5 ounces.", said("100", "gram", "ounce"))
        assertEquals("1 pound is 16 ounces.", said("1", "pound", "ounce"))
    }

    @Test
    fun amountsAsPeopleSayThem() = runTest {
        assertEquals("Half a cup is 120 millilitres.", said("1/2", "cup", "millilitre"))
        assertEquals("1 and a half cups is 360 millilitres.", said("1 1/2", "cup", "millilitre"))
        assertEquals("1 and a half cups is 360 millilitres.", said("1.5", "cup", "millilitre"))
        assertEquals("A quarter of a cup is 4 tablespoons.", said("a quarter", "cup", "tablespoon"))
        assertEquals("2 tablespoons is 6 teaspoons.", said("two", "tablespoon", "teaspoon"))
        assertEquals("Half a cup is 120 millilitres.", said("half", "cup", "millilitre"))
    }

    @Test
    fun unitsAreReadLeniently() = runTest {
        assertEquals("1 tablespoon is 3 teaspoons.", said("1", "tbsp", "tsp"))
        assertEquals("2 cups is 480 millilitres.", said("2", "cups", "ml"))
        assertEquals("1 pound is about 455 grams.", said("1", "lb", "g"))
    }

    // ---- between weight and volume, for the ingredients in the table ------------

    @Test
    fun gramsAndCupsForCommonIngredients() = runTest {
        assertEquals("1 cup of flour is 120 grams.", said("1", "cup", "gram", "flour"))
        assertEquals("250 grams of flour is about 2 cups.", said("250", "gram", "cup", "flour"))
        assertEquals("1 cup of sugar is 200 grams.", said("1", "cup", "gram", "sugar"))
        assertEquals("1 cup of butter is about 225 grams.", said("1", "cup", "gram", "butter"))
        assertEquals("100 grams of butter is about half a cup.", said("100", "gram", "cup", "butter"))
        assertEquals("1 cup of rice is 185 grams.", said("1", "cup", "gram", "rice"))
        assertEquals("1 cup of milk is about 245 grams.", said("1", "cup", "gram", "milk"))
        assertEquals("1 tablespoon of butter is about 14 grams.", said("1", "tablespoon", "gram", "butter"))
        assertEquals("1 cup of flour is about 4 ounces.", said("1", "cup", "ounce", "flour"))
        // An ingredient named the way people say it.
        assertEquals("1 cup of plain flour is 120 grams.", said("1", "cup", "gram", "plain flour"))
    }

    @Test
    fun theIngredientIsIgnoredWhereItDoesNotMatter() = runTest {
        assertEquals("1 cup is 240 millilitres.", said("1", "cup", "millilitre", "flour"))
    }

    @Test
    fun weightToVolumeNeedsAKnownIngredient() = runTest {
        val none = convert("200", "gram", "cup")
        assertFalse(none.ok)
        assertTrue("flour, sugar, butter, rice and milk" in none.message, none.message)
        val unknown = convert("200", "gram", "cup", "cocoa")
        assertFalse(unknown.ok)
        assertTrue("cocoa" in unknown.message && "flour" in unknown.message, unknown.message)
    }

    // ---- temperatures --------------------------------------------------------

    @Test
    fun celsiusAndFahrenheit() = runTest {
        assertEquals("180 degrees Celsius is 356 degrees Fahrenheit.", said("180", "celsius", "fahrenheit"))
        assertEquals("350 degrees Fahrenheit is about 177 degrees Celsius.", said("350", "fahrenheit", "celsius"))
        assertEquals("0 degrees Celsius is 32 degrees Fahrenheit.", said("0", "celsius", "fahrenheit"))
        assertEquals("-40 degrees Fahrenheit is -40 degrees Celsius.", said("-40", "fahrenheit", "celsius"))
        assertEquals("1 degree Celsius is about 34 degrees Fahrenheit.", said("1", "celsius", "fahrenheit"))
    }

    @Test
    fun gasMarks() = runTest {
        assertEquals("Gas mark 4 is 350 degrees Fahrenheit.", said("4", "gas_mark", "fahrenheit"))
        assertEquals("Gas mark 4 is about 177 degrees Celsius.", said("4", "gas_mark", "celsius"))
        assertEquals("Gas mark a quarter is about 107 degrees Celsius.", said("1/4", "gas_mark", "celsius"))
        assertEquals("200 degrees Celsius is about gas mark 6.", said("200", "celsius", "gas_mark"))
        assertEquals("180 degrees Celsius is about gas mark 4.", said("180", "celsius", "gas_mark"))
        assertEquals("250 degrees Fahrenheit is gas mark a half.", said("250", "fahrenheit", "gas_mark"))
        val tooCool = convert("100", "celsius", "gas_mark")
        assertFalse(tooCool.ok)
        assertTrue("gas mark" in tooCool.message, tooCool.message)
        assertFalse(convert("12", "gas_mark", "celsius").ok)
    }

    // ---- what it refuses -----------------------------------------------------------

    @Test
    fun conversionsThatMakeNoSenseAreRefused() = runTest {
        val r = convert("2", "cup", "celsius")
        assertFalse(r.ok)
        assertTrue("temperature" in r.message, r.message)
        assertFalse(convert("2", "cup", "parsec").ok)
        assertFalse(convert("lots", "cup", "millilitre").ok)
        assertFalse(convert("-2", "cup", "millilitre").ok)
        assertFalse(convert.invoke(JsonObject(emptyMap())).ok)
        assertEquals("2 cups is 2 cups.", said("2", "cup", "cup"))
    }

    // ---- cooking times ---------------------------------------------------------

    private suspend fun time(food: String, style: String? = null): ToolResult = times.invoke(jsonArgs("food" to food, "style" to style))

    @Test
    fun boiledEggs() = runTest {
        assertEquals("A soft-boiled egg takes about 6 minutes in boiling water.", time("egg", "soft").message)
        assertEquals("A hard-boiled egg takes 10 to 12 minutes in boiling water. Cool it in cold water after.", time("egg", "hard").message)
        val all = time("egg")
        assertTrue(all.ok)
        assertTrue("6" in all.message && "8" in all.message && "10 to 12" in all.message, all.message)
    }

    @Test
    fun theCommonItemsAreThere() = runTest {
        for (food in listOf("egg", "poached_egg", "pasta", "rice", "potatoes", "broccoli", "carrots", "green_beans", "peas", "corn", "chicken_breast", "whole_chicken", "salmon", "steak", "quinoa", "couscous", "porridge", "lentils")) {
            val r = time(food)
            assertTrue(r.ok, "$food: ${r.message}")
            assertTrue(r.message.endsWith("."), r.message)
            assertTrue(Regex("\\d").containsMatchIn(r.message), r.message)
        }
        assertTrue("165 degrees Fahrenheit" in time("chicken_breast").message)
        assertTrue("packet" in time("pasta").message)
    }

    @Test
    fun foodsAndStylesAreReadLeniently() = runTest {
        assertEquals(time("egg", "soft").message, time("boiled eggs", "soft boiled").message)
        assertEquals(time("pasta", "fresh").message, time("Fresh pasta", "fresh").message)
        assertTrue("2 to 4" in time("pasta", "fresh").message)
        assertTrue(time("spaghetti").ok)
        assertTrue("1 hour" in time("potatoes", "baked").message)
    }

    @Test
    fun anUnknownFoodOrStyleIsSaidPlainly() = runTest {
        val r = time("haggis")
        assertFalse(r.ok)
        assertTrue("haggis" in r.message, r.message)
        // An unknown style falls back to everything known about the food.
        assertEquals(time("egg").message, time("egg", "scrambled").message)
    }

    // ---- the tool declarations (for the next training round) -----------------------------

    @Test
    fun theSpecsAreCleanAndListTheTables() {
        val c = convert.spec
        assertEquals("convert_units", c.name)
        val props = c.parameters["properties"]!!.jsonObject
        assertEquals(setOf("amount", "from", "to", "ingredient"), props.keys)
        // "to" may be left out: the answer is then in the household's own measures.
        assertEquals(listOf("amount", "from"), (c.parameters["required"] as JsonArray).map { it.jsonPrimitive.content })
        val units = props["from"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(KitchenUnits.keys, units)
        assertEquals(units, props["to"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("flour", "sugar", "butter", "rice", "milk"), props["ingredient"]!!.jsonObject["enum"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertFalse(c.untrustedOutput)

        val t = times.spec
        assertEquals("cooking_time", t.name)
        val foods = t.parameters["properties"]!!.jsonObject["food"]!!.jsonObject["enum"]!!.jsonArray.map { (it as JsonPrimitive).content }
        assertEquals(CookingTimes.keys, foods)
        assertEquals(listOf("food"), (t.parameters["required"] as JsonArray).map { it.jsonPrimitive.content })
        assertEquals(listOf("convert_units", "cooking_time", "food_safety"), KitchenTools.all().map { it.spec.name })
    }

    @Test
    fun theyWorkThroughTheRegistry() = runTest {
        val registry = ToolRegistry(KitchenTools.all { MeasurementSystem.US })
        assertEquals("1 cup is 240 millilitres.", registry.invoke(ToolCall("convert_units", jsonArgs("amount" to 1, "from" to "cup", "to" to "millilitre"))).message)
        assertTrue(registry.invoke(ToolCall("cooking_time", jsonArgs("food" to "rice"))).ok)
    }
}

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
    private val convert = ConvertUnitsTool()
    private val times = CookingTimeTool()

    private suspend fun convert(amount: String, from: String, to: String, ingredient: String? = null): ToolResult =
        convert.invoke(jsonArgs("amount" to amount, "from" to from, "to" to to, "ingredient" to ingredient))

    private suspend fun said(amount: String, from: String, to: String, ingredient: String? = null): String {
        val r = convert(amount, from, to, ingredient)
        assertTrue(r.ok, r.message)
        return r.message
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
        assertTrue("74 degrees Celsius" in time("chicken_breast").message)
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
        assertEquals(listOf("amount", "from", "to"), (c.parameters["required"] as JsonArray).map { it.jsonPrimitive.content })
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
        assertEquals(listOf("convert_units", "cooking_time"), KitchenTools.all().map { it.spec.name })
    }

    @Test
    fun theyWorkThroughTheRegistry() = runTest {
        val registry = ToolRegistry(KitchenTools.all())
        assertEquals("1 cup is 240 millilitres.", registry.invoke(ToolCall("convert_units", jsonArgs("amount" to 1, "from" to "cup", "to" to "millilitre"))).message)
        assertTrue(registry.invoke(ToolCall("cooking_time", jsonArgs("food" to "rice"))).ok)
    }
}

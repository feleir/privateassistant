package dev.privateassistant.core

import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToLong

/*
 * Built-in kitchen tools: unit conversions, cooking times and food safety, from small tables in this file.
 * Deterministic, no network, never a model's guess. Only 9 of 40 kitchen questions got a useful Wikipedia summary, and
 * none of the cooking times or conversions did (docs/MODEL-PLAN.md, "General questions with a Wikipedia lookup"); no
 * key-less online source has safe temperatures or storage times (docs/LOOKUP-SOURCES.md).
 *
 * FunctionGemma learned `convert_units` and `cooking_time` in data v3. `food_safety` is registered (AppGraph) but no
 * model knows it yet: data v5 teaches it (docs/MODEL-PLAN.md, "FunctionGemma data v5 (pending)").
 */

/**
 * The units [ConvertUnitsTool] knows, with the size of each in millilitres or grams.
 *
 * The cup depends on the household's [MeasurementSystem] ([sizeOf]): metric, the default, is the metric (UK,
 * Australian) cup of 250 ml; US is the US *legal* (labelling) cup of 240 ml (US FDA, 21 CFR 101.9(b)(5)(viii)). The
 * customary US cup, 236.6 ml, is within 2% of the legal one. The tablespoon, teaspoon and fluid ounce are 15, 5 and
 * 30 ml in both (the US legal measures; the metric tablespoon and teaspoon are the same 15 and 5 ml), so in US
 * measures 1 cup = 16 tablespoons = 48 teaspoons exactly. The ounce (28.349523125 g) and the pound (453.59237 g) are
 * exact by the 1959 international yard and pound agreement. Gas marks: 1 is 275 °F, each mark 25 °F more, ½ is
 * 250 °F and ¼ is 225 °F (the British gas mark scale; Wikipedia, "Gas mark").
 */
object KitchenUnits {
    enum class Kind { VOLUME, WEIGHT, TEMPERATURE }

    class Measure(
        val key: String,
        val kind: Kind,
        /** Millilitres or grams in one unit; unused for temperatures. The cup's is the US one: see [sizeOf]. */
        val size: Double,
        val singular: String,
        val plural: String,
        val aliases: Set<String>,
        /** Spoken in quarters ("1 and a half cups") rather than as a decimal. */
        val inQuarters: Boolean = false,
    )

    val units = listOf(
        Measure("teaspoon", Kind.VOLUME, 5.0, "teaspoon", "teaspoons", setOf("teaspoons", "tsp", "tsps", "t"), inQuarters = true),
        Measure("tablespoon", Kind.VOLUME, 15.0, "tablespoon", "tablespoons", setOf("tablespoons", "tbsp", "tbsps", "tbs", "tbl"), inQuarters = true),
        Measure("cup", Kind.VOLUME, 240.0, "cup", "cups", setOf("cups", "c"), inQuarters = true),
        Measure("fluid_ounce", Kind.VOLUME, 30.0, "fluid ounce", "fluid ounces", setOf("fluid ounce", "fluid ounces", "fl oz", "fl. oz", "floz")),
        Measure("millilitre", Kind.VOLUME, 1.0, "millilitre", "millilitres", setOf("millilitres", "milliliter", "milliliters", "ml", "mls")),
        Measure("litre", Kind.VOLUME, 1000.0, "litre", "litres", setOf("litres", "liter", "liters", "l")),
        Measure("gram", Kind.WEIGHT, 1.0, "gram", "grams", setOf("grams", "gramme", "grammes", "g", "gr")),
        Measure("kilogram", Kind.WEIGHT, 1000.0, "kilogram", "kilograms", setOf("kilograms", "kilo", "kilos", "kg", "kgs")),
        Measure("ounce", Kind.WEIGHT, 28.349523125, "ounce", "ounces", setOf("ounces", "oz")),
        Measure("pound", Kind.WEIGHT, 453.59237, "pound", "pounds", setOf("pounds", "lb", "lbs")),
        Measure("celsius", Kind.TEMPERATURE, 0.0, "degree Celsius", "degrees Celsius", setOf("c", "°c", "degrees celsius", "degree celsius", "centigrade", "degrees c")),
        Measure("fahrenheit", Kind.TEMPERATURE, 0.0, "degree Fahrenheit", "degrees Fahrenheit", setOf("f", "°f", "degrees fahrenheit", "degree fahrenheit", "degrees f")),
        Measure("gas_mark", Kind.TEMPERATURE, 0.0, "gas mark", "gas mark", setOf("gas mark", "gas", "mark", "gasmark")),
    )

    /** The keys, in the order the tool declares them. */
    val keys: List<String> = units.map { it.key }

    /** A unit by key or by a common way of writing it; "c" is a cup, "°c" Celsius. */
    fun find(name: String?): Measure? {
        val n = name?.trim()?.lowercase()?.removeSuffix(".")?.replace('_', ' ')?.takeIf { it.isNotEmpty() } ?: return null
        return units.firstOrNull { it.key.replace('_', ' ') == n } ?: units.firstOrNull { n in it.aliases }
    }

    /** Millilitres or grams in one [unit] in [system]'s measures: only the cup differs. */
    fun sizeOf(unit: Measure, system: MeasurementSystem): Double = if (unit.key == "cup") system.cupMl else unit.size

    private fun unit(key: String) = units.first { it.key == key }

    /** The units [system] itself answers in, for each kind; the others are the other system's. */
    private fun isOwn(unit: Measure, system: MeasurementSystem): Boolean = when (system) {
        MeasurementSystem.METRIC -> unit.key in setOf("millilitre", "litre", "gram", "kilogram", "celsius")
        MeasurementSystem.US -> unit.key in setOf("cup", "tablespoon", "teaspoon", "fluid_ounce", "ounce", "pound", "fahrenheit")
    }

    /**
     * The unit to answer in when the user named none: [system]'s own for [from]'s kind, sized to the amount ([base] in
     * millilitres or grams). When [from] is already one of [system]'s own units the other system's is used, so
     * "180 degrees Celsius" still gets an answer in metric.
     */
    fun defaultTarget(from: Measure, base: Double, system: MeasurementSystem): Measure {
        val answerIn = if (isOwn(from, system)) MeasurementSystem.entries.first { it != system } else system
        return when (from.kind) {
            Kind.TEMPERATURE -> unit(if (answerIn == MeasurementSystem.METRIC) "celsius" else "fahrenheit")
            Kind.WEIGHT -> when (answerIn) {
                MeasurementSystem.METRIC -> unit(if (base >= 1000) "kilogram" else "gram")
                MeasurementSystem.US -> unit(if (base >= unit("pound").size) "pound" else "ounce")
            }
            Kind.VOLUME -> when (answerIn) {
                MeasurementSystem.METRIC -> unit(if (base >= 1000) "litre" else "millilitre")
                // A quarter of a cup or more in cups, then tablespoons, then teaspoons.
                MeasurementSystem.US -> unit(if (base >= system.cupMl / 4) "cup" else if (base >= 15) "tablespoon" else "teaspoon")
            }
        }
    }

    /** Fahrenheit for each gas mark (¼, ½, then 1 to 10). */
    val gasMarks: List<Pair<Double, Double>> = listOf(0.25 to 225.0, 0.5 to 250.0) + (1..10).map { it.toDouble() to 250.0 + 25 * it }
}

/**
 * Grams in one US cup (240 ml, [TABLE_CUP_ML]) of the ingredients [ConvertUnitsTool] can turn between weight and
 * volume. The tool uses them per millilitre, so a metric cup (250 ml) of flour is 125 g: one table for both systems.
 *
 * Sources: plain (all-purpose) flour, spooned and levelled, 120 g (King Arthur Baking, "Ingredient weight chart");
 * granulated sugar 200 g, butter 227 g (two US sticks), raw long-grain white rice 185 g and whole milk 244 g a cup
 * (USDA FoodData Central household measures). Measured cups vary by a few percent with how they are filled, so the
 * answers say "about" when rounded.
 */
object Ingredients {
    /** The cup [Ingredient.gramsPerCup] is measured in. */
    const val TABLE_CUP_ML = 240.0

    class Ingredient(val key: String, val gramsPerCup: Double, val aliases: Set<String>) {
        val gramsPerMl: Double get() = gramsPerCup / TABLE_CUP_ML
    }

    val all = listOf(
        Ingredient("flour", 120.0, setOf("plain flour", "all-purpose flour", "all purpose flour", "white flour", "wheat flour")),
        Ingredient("sugar", 200.0, setOf("white sugar", "granulated sugar", "caster sugar")),
        Ingredient("butter", 227.0, setOf("unsalted butter", "salted butter")),
        Ingredient("rice", 185.0, setOf("white rice", "long grain rice", "long-grain rice", "uncooked rice")),
        Ingredient("milk", 244.0, setOf("whole milk", "full fat milk", "full-fat milk")),
    )

    val keys: List<String> = all.map { it.key }

    fun find(name: String?): Ingredient? {
        val n = name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return all.firstOrNull { it.key == n || n in it.aliases }
    }
}

/**
 * Converts cooking amounts and oven temperatures ([KitchenUnits], [Ingredients]). The answer is a spoken sentence.
 * [measurement] is the household's choice: what "cup" means, and the units of the answer when none is asked for.
 */
class ConvertUnitsTool(private val measurement: () -> MeasurementSystem = { MeasurementSystem.METRIC }) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Convert a cooking amount or an oven temperature between units: cups, spoons, millilitres, litres, grams, " +
            "kilograms, ounces, pounds, degrees Celsius or Fahrenheit, and gas marks. Between weight and volume give the " +
            "ingredient.",
        schema {
            string("amount", "How much, as said: a number such as 2, 1.5 or 1/2", required = true)
            string("from", "The unit of the amount", required = true, enum = KitchenUnits.keys)
            string("to", "The unit wanted; leave out when none was named, for the household's own units", enum = KitchenUnits.keys)
            string("ingredient", "Only between weight and volume: what is measured", enum = Ingredients.keys)
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val system = measurement()
        val amountText = args.str("amount") ?: return ToolResult(false, "How much should I convert?")
        val from = KitchenUnits.find(args.str("from")) ?: return unknownUnit(args.str("from"))
        val amount = Amounts.parse(amountText) ?: return ToolResult(false, "I didn't catch the amount to convert.")
        // A unit the user named always wins; with none, the answer is in the household's measures.
        val to = args.str("to")?.let { KitchenUnits.find(it) ?: return unknownUnit(it) }
            ?: KitchenUnits.defaultTarget(from, amount * KitchenUnits.sizeOf(from, system), system)
        val temperature = from.kind == KitchenUnits.Kind.TEMPERATURE
        if (amount < 0 && !temperature) return ToolResult(false, "I can't convert a negative amount.")
        if (temperature != (to.kind == KitchenUnits.Kind.TEMPERATURE)) {
            return ToolResult(false, "I can't convert between a temperature and an amount.")
        }
        return if (temperature) temperature(amount, from, to) else amount(amount, from, to, args.str("ingredient"), system)
    }

    private fun unknownUnit(name: String?) = ToolResult(
        false,
        "I don't know the unit ${name ?: "you said"}. I can do cups, spoons, millilitres, litres, grams, kilograms, ounces, pounds, degrees and gas marks.",
    )

    private fun amount(amount: Double, from: KitchenUnits.Measure, to: KitchenUnits.Measure, ingredientName: String?, system: MeasurementSystem): ToolResult {
        val same = from.kind == to.kind
        val ingredient = if (same) null else Ingredients.find(ingredientName) ?: return ToolResult(
            false,
            (if (ingredientName == null) "To turn weight into volume I need the ingredient." else "I don't know how much a cup of $ingredientName weighs.") +
                " I know flour, sugar, butter, rice and milk.",
        )
        val base = amount * KitchenUnits.sizeOf(from, system)
        val toSize = KitchenUnits.sizeOf(to, system)
        val result = when {
            same -> base / toSize
            // Volume to weight: millilitres to grams, by the ingredient's weight per millilitre.
            from.kind == KitchenUnits.Kind.VOLUME -> base * ingredient!!.gramsPerMl / toSize
            else -> base / ingredient!!.gramsPerMl / toSize
        }
        val of = if (ingredient != null) " of ${ingredientName!!.trim().lowercase()}" else ""
        val (spoken, exact) = Amounts.speak(result, to)
        return ToolResult(true, sentence(Amounts.speakInput(amount, from) + of, spoken, exact))
    }

    private fun temperature(value: Double, from: KitchenUnits.Measure, to: KitchenUnits.Measure): ToolResult {
        val fahrenheit = when (from.key) {
            "celsius" -> value * 9 / 5 + 32
            "fahrenheit" -> value
            else -> KitchenUnits.gasMarks.firstOrNull { abs(it.first - value) < 1e-9 }?.second
                ?: return ToolResult(false, "Gas marks go from a quarter to 10.")
        }
        val input = Amounts.speakInput(value, from)
        return when (to.key) {
            "gas_mark" -> {
                val (mark, f) = KitchenUnits.gasMarks.minBy { abs(it.second - fahrenheit) }
                if (abs(f - fahrenheit) > 12.5) {
                    ToolResult(false, "${input.cap()} has no gas mark: they go from a quarter, 225 degrees Fahrenheit, to 10, 500 degrees.")
                } else {
                    ToolResult(true, sentence(input, Amounts.gasMark(mark), abs(f - fahrenheit) < 1e-6))
                }
            }
            else -> {
                val out = if (to.key == "celsius") (fahrenheit - 32) * 5 / 9 else fahrenheit
                val rounded = out.roundToLong()
                ToolResult(true, sentence(input, "$rounded ${if (rounded == 1L) to.singular else to.plural}", abs(rounded - out) < 1e-6))
            }
        }
    }

    private fun sentence(input: String, output: String, exact: Boolean) = "${input.cap()} is ${if (exact) "" else "about "}$output."

    companion object {
        const val NAME = "convert_units"
    }
}

/** Reading and speaking amounts for [ConvertUnitsTool]. */
internal object Amounts {
    private val WORDS = mapOf(
        "zero" to 0.0, "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0, "six" to 6.0,
        "seven" to 7.0, "eight" to 8.0, "nine" to 9.0, "ten" to 10.0, "eleven" to 11.0, "twelve" to 12.0,
        "half" to 0.5, "quarter" to 0.25, "third" to 1.0 / 3, "three quarters" to 0.75, "three quarter" to 0.75,
    )

    /** "2", "1.5", "1,5", "1/2", "1 1/2", "one and a half", "a quarter", "half"; null when it is not an amount. */
    fun parse(text: String): Double? {
        var s = text.trim().lowercase().replace(Regex("\\s+"), " ")
        if (s.startsWith("a ") || s.startsWith("an ")) s = s.substringAfter(' ')
        if (s.isEmpty()) return null
        // "one and a half": each side of "and" on its own, its "a" dropped ("a half" is a half, not one and a half).
        val parts = s.split(" and ").flatMap { side ->
            val t = side.trim().removePrefix("a ").removePrefix("an ")
            if (t in WORDS) listOf(t) else t.split(' ')
        }
        var total = 0.0
        for (p in parts) total += part(p) ?: return null
        return total
    }

    private fun part(p: String): Double? {
        WORDS[p]?.let { return it }
        if (p == "a" || p == "an") return 1.0
        Regex("""(\d+)/(\d+)""").matchEntire(p)?.let { m ->
            val d = m.groupValues[2].toDouble()
            return if (d == 0.0) null else m.groupValues[1].toDouble() / d
        }
        return p.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    /** [value] in [unit] rounded for speech, and whether the rounding left it exact. */
    fun speak(value: Double, unit: KitchenUnits.Measure): Pair<String, Boolean> {
        if (unit.inQuarters) {
            val quarters = (value * 4).roundToLong()
            if (quarters > 0) return quarters(quarters, unit) to close(quarters / 4.0, value)
        }
        val rounded = when (unit.key) {
            "gram", "millilitre" -> if (value < 100) value.roundToLong().toDouble() else (value / 5).roundToLong() * 5.0
            "ounce", "fluid_ounce" -> (value * 2).roundToLong() / 2.0
            "pound" -> if (value < 10) (value * 10).roundToLong() / 10.0 else value.roundToLong().toDouble()
            else -> (value * 100).roundToLong() / 100.0
        }
        return "${number(rounded)} ${if (rounded == 1.0) unit.singular else unit.plural}" to close(rounded, value)
    }

    /** The amount as the person gave it: quarters for cups and spoons when it is a whole number of quarters. */
    fun speakInput(value: Double, unit: KitchenUnits.Measure): String {
        if (unit.key == "gas_mark") return gasMark(value)
        val quarters = (value * 4).roundToLong()
        if (unit.inQuarters && quarters > 0 && close(quarters / 4.0, value)) return quarters(quarters, unit)
        return "${number(value)} ${if (value == 1.0) unit.singular else unit.plural}"
    }

    fun gasMark(mark: Double): String = when (mark) {
        0.25 -> "gas mark a quarter"
        0.5 -> "gas mark a half"
        else -> "gas mark ${number(mark)}"
    }

    private fun quarters(quarters: Long, unit: KitchenUnits.Measure): String {
        val whole = quarters / 4
        return when (val part = (quarters % 4).toInt()) {
            0 -> "$whole ${if (whole == 1L) unit.singular else unit.plural}"
            else -> if (whole == 0L) {
                when (part) {
                    1 -> "a quarter of a ${unit.singular}"
                    2 -> "half a ${unit.singular}"
                    else -> "three quarters of a ${unit.singular}"
                }
            } else {
                "$whole and " + when (part) {
                    1 -> "a quarter"
                    2 -> "a half"
                    else -> "three quarter"
                } + " ${unit.plural}"
            }
        }
    }

    private fun close(a: Double, b: Double) = abs(a - b) <= 1e-6 * maxOf(1.0, abs(b))

    /** "240", "2.2", "-40": no trailing zeros. */
    fun number(v: Double): String {
        val r = (v * 100).roundToLong() / 100.0
        return if (r == r.roundToLong().toDouble()) r.roundToLong().toString() else r.toString().trimEnd('0').trimEnd('.')
    }
}

/**
 * Typical cooking times for common foods, from a small table. Sources: the safe inside temperature for chicken,
 * 74 °C (165 °F), is the USDA Food Safety and Inspection Service's minimum; the times are the usual ranges given in
 * mainstream recipe guidance (for example BBC Good Food), and the answers say to check the packet where it varies.
 */
object CookingTimes {
    class Food(val key: String, val aliases: Set<String>, val general: String, val styles: Map<String, String> = emptyMap(), val styleAliases: Map<String, String> = emptyMap())

    val foods = listOf(
        Food(
            "egg", setOf("eggs", "boiled egg", "boiled eggs", "an egg"),
            "Boiled eggs take about 6 minutes for soft, 8 for medium and 10 to 12 for hard, in boiling water.",
            mapOf(
                "soft" to "A soft-boiled egg takes about 6 minutes in boiling water.",
                "medium" to "A medium-boiled egg takes about 8 minutes in boiling water.",
                "hard" to "A hard-boiled egg takes 10 to 12 minutes in boiling water. Cool it in cold water after.",
            ),
            mapOf("soft boiled" to "soft", "soft-boiled" to "soft", "runny" to "soft", "jammy" to "medium", "medium boiled" to "medium", "hard boiled" to "hard", "hard-boiled" to "hard"),
        ),
        Food("poached_egg", setOf("poached egg", "poached eggs"), "A poached egg takes 3 to 4 minutes in barely simmering water."),
        Food(
            "pasta", setOf("spaghetti", "penne", "fusilli", "macaroni", "noodles", "dried pasta", "fresh pasta"),
            "Dried pasta takes 8 to 12 minutes in boiling salted water, fresh pasta 2 to 4. Check the packet.",
            mapOf(
                "dried" to "Dried pasta takes 8 to 12 minutes in boiling salted water. Check the packet.",
                "fresh" to "Fresh pasta takes 2 to 4 minutes in boiling salted water. Check the packet.",
            ),
            mapOf("dry" to "dried"),
        ),
        Food(
            "rice", setOf("white rice", "basmati", "basmati rice", "brown rice"),
            "White rice takes 12 to 15 minutes simmered with the lid on, then 5 minutes standing; brown rice 25 to 30 minutes. Check the packet.",
            mapOf(
                "white" to "White rice takes 12 to 15 minutes simmered with the lid on, then 5 minutes standing. Check the packet.",
                "brown" to "Brown rice takes 25 to 30 minutes simmered with the lid on, then 5 minutes standing. Check the packet.",
            ),
            mapOf("basmati" to "white"),
        ),
        Food(
            "potatoes", setOf("potato", "boiled potatoes", "baked potato", "jacket potato", "roast potatoes", "new potatoes", "mashed potatoes"),
            "Potatoes take 15 to 20 minutes boiled in chunks, 45 minutes to 1 hour roasted at [200 degrees Celsius|400 degrees Fahrenheit], and 1 hour to 1 hour 15 baked whole at [200 degrees|400 degrees].",
            mapOf(
                "boiled" to "Potatoes take 15 to 20 minutes boiled in chunks, until a knife slides in easily.",
                "roast" to "Roast potatoes take 45 minutes to 1 hour at [200 degrees Celsius|400 degrees Fahrenheit], turned once.",
                "baked" to "A baked potato takes 1 hour to 1 hour 15 minutes at [200 degrees Celsius|400 degrees Fahrenheit].",
            ),
            mapOf("roasted" to "roast", "jacket" to "baked", "mashed" to "boiled", "boil" to "boiled", "bake" to "baked"),
        ),
        Food(
            "broccoli", setOf("broccoli florets"),
            "Broccoli takes 3 to 5 minutes boiled, or 5 to 7 steamed.",
            mapOf("boiled" to "Broccoli takes 3 to 5 minutes boiled.", "steamed" to "Broccoli takes 5 to 7 minutes steamed."),
        ),
        Food("carrots", setOf("carrot", "sliced carrots"), "Sliced carrots take 5 to 7 minutes boiled."),
        Food("green_beans", setOf("green beans", "beans", "runner beans"), "Green beans take 4 to 6 minutes boiled."),
        Food("peas", setOf("frozen peas", "pea"), "Frozen peas take 2 to 3 minutes in boiling water."),
        Food("corn", setOf("corn on the cob", "sweetcorn", "sweet corn"), "Corn on the cob takes 5 to 7 minutes boiled."),
        Food(
            "chicken_breast", setOf("chicken breast", "chicken breasts", "chicken"),
            "A chicken breast takes 20 to 25 minutes in the oven at [200 degrees Celsius|400 degrees Fahrenheit], until it is [74 degrees Celsius|165 degrees Fahrenheit] in the middle.",
        ),
        Food(
            "whole_chicken", setOf("whole chicken", "roast chicken"),
            "A whole chicken takes about 20 minutes per [450 grams|pound] plus 20 minutes at [190 degrees Celsius|375 degrees Fahrenheit], until it is [74 degrees Celsius|165 degrees Fahrenheit] in the thickest part.",
        ),
        Food("salmon", setOf("salmon fillet", "salmon fillets", "fish"), "A salmon fillet takes 12 to 15 minutes in the oven at [200 degrees Celsius|400 degrees Fahrenheit]."),
        Food(
            "steak", setOf("steaks"),
            "A steak [2 centimetres|three quarters of an inch] thick takes about 2 minutes a side for rare, 3 to 4 for medium and 5 to 6 for well done, in a very hot pan. Rest it for 5 minutes.",
            mapOf(
                "rare" to "A steak [2 centimetres|three quarters of an inch] thick takes about 2 minutes a side for rare, in a very hot pan. Rest it for 5 minutes.",
                "medium" to "A steak [2 centimetres|three quarters of an inch] thick takes 3 to 4 minutes a side for medium, in a very hot pan. Rest it for 5 minutes.",
                "well_done" to "A steak [2 centimetres|three quarters of an inch] thick takes 5 to 6 minutes a side for well done, in a very hot pan. Rest it for 5 minutes.",
            ),
            mapOf("well done" to "well_done", "medium rare" to "medium"),
        ),
        Food("quinoa", emptySet(), "Quinoa takes about 15 minutes simmered, then 5 minutes standing with the lid on."),
        Food("couscous", setOf("cous cous"), "Couscous takes 5 minutes covered in just-boiled water, off the heat."),
        Food("porridge", setOf("oats", "oatmeal", "porridge oats"), "Porridge takes 3 to 5 minutes, stirred."),
        Food("lentils", setOf("red lentils", "lentil"), "Red lentils take 15 to 20 minutes simmered."),
    )

    /** The keys, in the order the tool declares them. */
    val keys: List<String> = foods.map { it.key }

    fun find(name: String?): Food? {
        val n = name?.trim()?.lowercase()?.replace('_', ' ')?.takeIf { it.isNotEmpty() } ?: return null
        return foods.firstOrNull { it.key.replace('_', ' ') == n || n in it.aliases }
    }

    /**
     * The sentence for [food] cooked [style]: that style's, or everything known about the food, in [system]'s measures.
     * The table writes each measure as "[metric|US]"; the US oven temperatures are the usual round settings (200 °C is
     * given as 400 °F, 190 °C as 375 °F), 74 °C is 165 °F, 450 g a pound and 2 cm three quarters of an inch.
     */
    fun answer(food: Food, style: String?, asked: String?, system: MeasurementSystem = MeasurementSystem.METRIC): String {
        val s = style?.trim()?.lowercase()
        val fromName = asked?.trim()?.lowercase()?.split(' ')?.firstOrNull { it in food.styles }
        val key = s?.let { food.styleAliases[it] ?: it.replace(' ', '_').takeIf { k -> k in food.styles } } ?: fromName
        val sentence = key?.let { food.styles[it] } ?: food.general
        return MEASURE.replace(sentence) { m -> m.groupValues[if (system == MeasurementSystem.US) 2 else 1] }
    }

    private val MEASURE = Regex("""\[([^|\]]+)\|([^]]+)]""")
}

/** How long common foods take to cook ([CookingTimes]), with oven temperatures and sizes in the household's [measurement]. */
class CookingTimeTool(private val measurement: () -> MeasurementSystem = { MeasurementSystem.METRIC }) : Tool {
    override val spec = ToolSpec(
        NAME,
        "How long a common food takes to cook, from a built-in table: eggs, pasta, rice, potatoes, vegetables, chicken, salmon, steak and grains.",
        schema {
            string("food", "The food", required = true, enum = CookingTimes.keys)
            string("style", "How it is cooked or wanted, when it matters: soft, medium or hard (eggs), fresh or dried (pasta), white or brown (rice), boiled, roast or baked (potatoes), rare, medium or well done (steak)")
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val asked = args.str("food") ?: return ToolResult(false, "Which food do you mean?")
        val food = CookingTimes.find(asked)
            ?: return ToolResult(false, "I don't have a cooking time for $asked. I know eggs, pasta, rice, potatoes, common vegetables, chicken, salmon, steak and grains.")
        return ToolResult(true, CookingTimes.answer(food, args.str("style"), asked, measurement()))
    }

    companion object {
        const val NAME = "cooking_time"
    }
}

/**
 * Food safety for common foods, from a small table: the safe inside temperature to cook or reheat a food to, how long
 * it keeps in the fridge and the freezer, and how long it may stay out of the fridge. Every fact is the US government's
 * (public domain), read from this Mac on 28 November 2026. The official pages refused automated requests (HTTP 403), so
 * they were read from the Internet Archive's copies of 23 November 2026:
 * - **Temperatures:** USDA FSIS, "Safe Minimum Internal Temperature Chart",
 *   https://www.fsis.usda.gov/food-safety/safe-food-handling-and-preparation/food-safety-basics/safe-temperature-chart
 *   (last updated 14 April 2025), and its fuller copy at FoodSafety.gov, "Cook to a Safe Minimum Internal Temperature",
 *   https://www.foodsafety.gov/food-safety-charts/safe-minimum-internal-temperatures (last reviewed 21 November 2024):
 *   egg dishes, rabbit and venison, poultry sausage, and the visual checks for fish, shellfish and eggs. Reheating
 *   leftovers and the 2-hour rule: USDA FSIS, "Leftovers and Food Safety",
 *   https://www.fsis.usda.gov/food-safety/safe-food-handling-and-preparation/food-safety-basics/leftovers-and-food-safety
 *   (last updated 31 July 2020). The °C are FoodSafety.gov's own conversions, rounded (FSIS gives 62.8 °C for 145 °F).
 * - **Storage times:** USDA FoodKeeper data, https://www.fsis.usda.gov/shared/data/EN/foodkeeper.json (data version
 *   128; listed at https://catalog.data.gov/dataset/fsis-foodkeeper-data, CC0, updated 22 January 2025; the Archive's
 *   copy of 2 July 2025). Fridge times are at 4 °C (40 °F) or below, from purchase for raw foods. Freezer times are
 *   for quality only: food kept frozen at -18 °C (0 °F) stays safe indefinitely (FoodSafety.gov, "Cold Food Storage
 *   Chart", https://www.foodsafety.gov/food-safety-charts/cold-food-storage-charts, last reviewed 19 September 2023).
 *   Where FoodKeeper has two rows for one food, the table takes the row with the shorter fridge time: cooked rice is
 *   "leftovers without meat (such as cooked vegetables, rice or potatoes)", 3 to 4 days, not "cooked rice", 4 to 6
 *   days; live mussels, clams and oysters 1 to 2 days, not 5 to 10. FoodKeeper has no opened-milk time, only the
 *   carton's date, and that is what is said.
 *
 * Only the units follow the household's [MeasurementSystem]; the facts stay the USDA's. Where UK guidance differs
 * (Food Standards Agency, "Cooking your food" and "How to chill, freeze and defrost food safely", gov.uk, read 28
 * November 2026): the FSA checks doneness as steaming hot, with the middle at 70 °C for 2 minutes or 75 °C for 30
 * seconds, rather than one temperature per food; it says reheat leftovers only once, eat them within 2 days (48 hours),
 * and cook pork and burgers through (only whole cuts of beef and lamb may be pink). These answers say the USDA's
 * 74 °C, 3 to 4 days and 63 °C for pork; a UK or EU language pack may want the FSA's facts instead (an owner's call).
 *
 * Every spoken sentence and alias is in this object, so it can move to the English language pack (docs/I18N-PLAN.md).
 * FoodKeeper is also published in Spanish (https://www.fsis.usda.gov/shared/data/ES/foodkeeper.json, not read), for a
 * Spanish pack. Each measure is written "[metric|US]" as in [CookingTimes].
 */
object FoodSafety {
    /** What a question can be about, as the tool's `about` enum declares them. */
    val QUESTIONS = listOf("temperature", "fridge", "freezer", "left_out")

    /** Words for a question that normalise a value the model gave ("refrigerator" is the fridge). */
    private val QUESTION_ALIASES = mapOf(
        "temp" to "temperature", "temperatures" to "temperature", "cooking" to "temperature", "cook" to "temperature", "cooked" to "temperature",
        "reheat" to "temperature", "reheating" to "temperature", "internal temperature" to "temperature", "safe temperature" to "temperature",
        "refrigerator" to "fridge", "refrigerated" to "fridge", "chilled" to "fridge", "in the fridge" to "fridge",
        "frozen" to "freezer", "freeze" to "freezer", "freezing" to "freezer", "in the freezer" to "freezer",
        "left out" to "left_out", "out" to "left_out", "room temperature" to "left_out", "sitting out" to "left_out", "counter" to "left_out", "out of the fridge" to "left_out",
    )

    /**
     * One food: [name] as spoken in the general sentences, then a sentence per question, each null when the sources
     * have nothing. [leftOut] is the 2-hour rule ([twoHours]) unless the food has its own sentence or none.
     */
    class Food(
        val key: String,
        val name: String,
        val aliases: Set<String>,
        val temperature: String?,
        val fridge: String?,
        val freezer: String?,
        val leftOut: String? = twoHours(name),
    )

    /** [fahrenheit] as "[metric|US]": FoodSafety.gov's °C, rounded (145 °F is 63 °C, 160 °F 71 °C, 165 °F 74 °C). */
    private fun t(fahrenheit: Int): String {
        val celsius = ((fahrenheit - 32) * 5.0 / 9).roundToLong()
        return "[$celsius degrees Celsius|$fahrenheit degrees Fahrenheit]"
    }

    private val POULTRY = t(165)
    private val WHOLE_CUT = t(145)
    private val MINCED = t(160)
    private val REHEAT = t(165)
    private const val REST = "then let the meat rest for at least 3 minutes"
    private const val FISH = "or until it is no longer see-through and flakes easily with a fork"

    /** USDA FSIS: perishable food goes in the fridge within 2 hours, 1 hour above 90 °F; otherwise thrown away. */
    private fun twoHours(name: String) =
        "Don't leave $name out of the fridge for more than 2 hours, or 1 hour when it's above ${t(90)}. Throw away any left out longer."

    private fun reheat(what: String) = "Reheat $what to $REHEAT all the way through."

    val foods = listOf(
        // Poultry: 165 °F (FSIS). FoodKeeper: raw 1 to 2 days; frozen pieces 9 months, whole birds 12, ducks 6.
        Food(
            "chicken", "raw chicken", setOf("raw chicken", "chicken breast", "chicken breasts", "chicken thighs", "chicken legs", "chicken wings", "chicken pieces", "poultry"),
            "Cook chicken to $POULTRY in the thickest part.", "Raw chicken keeps 1 to 2 days in the fridge.", "Raw chicken pieces keep 9 months in the freezer for best quality.",
        ),
        Food(
            "whole_chicken", "raw chicken", setOf("whole chicken", "a whole chicken"),
            "Cook a whole chicken to $POULTRY in the thickest part of the thigh.", "A raw whole chicken keeps 1 to 2 days in the fridge.", "A raw whole chicken keeps a year in the freezer for best quality.",
        ),
        Food(
            "turkey", "raw turkey", setOf("whole turkey", "turkey breast", "raw turkey"),
            "Cook turkey to $POULTRY in the thickest part.", "Raw turkey keeps 1 to 2 days in the fridge.", "A raw whole turkey keeps a year in the freezer for best quality, turkey pieces 9 months.",
        ),
        Food(
            "duck", "raw duck", setOf("goose", "duck breast", "raw duck"),
            "Cook duck and goose to $POULTRY inside.", "Raw duck keeps 1 to 2 days in the fridge.", "Raw duck keeps 6 months in the freezer for best quality.",
        ),
        Food(
            "ground_poultry", "minced chicken or turkey", setOf("ground poultry", "ground chicken", "ground turkey", "minced chicken", "minced turkey", "chicken mince", "turkey mince", "chicken burgers", "turkey burgers"),
            "Cook minced chicken or turkey to $POULTRY all the way through.", "Raw minced chicken or turkey keeps 1 to 2 days in the fridge.", "Raw minced chicken or turkey keeps 3 to 4 months in the freezer for best quality.",
        ),
        Food(
            "stuffing", "stuffing", setOf("dressing"),
            "Stuffing cooked inside a bird must reach $POULTRY in its middle.", null, null,
        ),
        // Ground meat and sausage: 160 °F (FSIS; poultry sausage 165 °F, FoodSafety.gov). FoodKeeper: raw 1 to 2 days.
        Food(
            "ground_meat", "minced meat", setOf("ground meat", "minced", "mince", "minced meat", "minced beef", "beef mince", "ground beef", "ground pork", "ground lamb", "pork mince", "lamb mince", "burgers", "burger", "hamburger", "hamburgers", "meatballs"),
            "Cook minced meat, burgers and meatballs to $MINCED all the way through.", "Raw minced meat keeps 1 to 2 days in the fridge.", "Raw minced meat keeps 3 to 4 months in the freezer for best quality.",
        ),
        Food(
            "sausages", "raw sausages", setOf("sausage", "raw sausages", "bangers"),
            "Cook raw sausages to $MINCED inside, or $POULTRY for chicken or turkey sausages.", "Raw sausages keep 1 to 2 days in the fridge.", "Raw sausages keep 1 to 2 months in the freezer for best quality.",
        ),
        Food(
            "game", "rabbit or venison", setOf("rabbit", "venison", "deer"),
            "Cook rabbit and venison to $MINCED inside.", null, null,
        ),
        // Steaks, chops and roasts: 145 °F and a 3-minute rest (FSIS). FoodKeeper: raw 3 to 5 days, frozen 4 to 12 months.
        Food(
            "beef", "raw beef", setOf("steak", "steaks", "beef steak", "roast beef", "beef joint", "joint of beef", "raw beef"),
            "Cook beef steaks, chops and roasts to $WHOLE_CUT inside, $REST.", "Raw beef steaks and roasts keep 3 to 5 days in the fridge.", "Raw beef keeps 4 to 12 months in the freezer for best quality.",
        ),
        Food(
            "lamb", "raw lamb", setOf("lamb chops", "leg of lamb", "lamb joint", "lamb steaks", "raw lamb"),
            "Cook lamb steaks, chops and roasts to $WHOLE_CUT inside, $REST.", "Raw lamb keeps 3 to 5 days in the fridge.", "Raw lamb keeps 4 to 12 months in the freezer for best quality.",
        ),
        Food(
            "pork", "raw pork", setOf("pork chops", "pork chop", "pork loin", "pork joint", "roast pork", "pork tenderloin", "pork ribs", "ribs", "raw pork"),
            "Cook pork steaks, chops and roasts to $WHOLE_CUT inside, $REST.", "Raw pork keeps 3 to 5 days in the fridge.", "Raw pork keeps 4 to 12 months in the freezer for best quality.",
        ),
        Food(
            "raw_ham", "raw ham", setOf("raw ham", "uncooked ham", "fresh ham", "gammon", "gammon joint", "gammon steak"),
            "Cook raw ham or gammon to $WHOLE_CUT inside, $REST.", "Uncooked ham or gammon keeps 1 week in the fridge.", "Uncooked ham or gammon keeps 1 to 2 months in the freezer for best quality.",
        ),
        Food(
            "ham", "cooked ham", setOf("cooked ham", "sliced ham", "precooked ham", "spiral ham"),
            "Reheat a cooked ham to $REHEAT; one packaged in a USDA-inspected plant needs only ${t(140)}.", "Sliced cooked ham keeps 3 to 4 days in the fridge, a whole cooked ham 1 week.", "Cooked ham keeps 1 to 2 months in the freezer for best quality.",
        ),
        Food(
            "bacon", "bacon", setOf("rashers", "streaky bacon"),
            null, "Bacon keeps 1 week in the fridge, opened or not.", "Bacon keeps 1 month in the freezer for best quality.",
        ),
        Food(
            "deli_meat", "sliced deli meat", setOf("deli meat", "deli meats", "lunch meat", "luncheon meat", "cold cuts", "cooked meats", "sliced meat"),
            null, "Sliced deli meat keeps 3 to 5 days in the fridge once opened or sliced at the counter, an unopened pack 2 weeks.", "Deli meat keeps 1 to 2 months in the freezer for best quality.",
        ),
        // Fish 145 °F or flaking; shellfish by sight (FoodSafety.gov). FoodKeeper: raw 1 to 2 days; lean 6 to 8 months frozen, fatty 2 to 3.
        Food(
            "fish", "raw fish", setOf("white fish", "cod", "haddock", "hake", "plaice", "sole", "halibut", "pollock", "tilapia", "sea bass", "raw fish", "fish fillet"),
            "Cook fish to $WHOLE_CUT inside, $FISH.", "Raw fish keeps 1 to 2 days in the fridge.", "Raw white fish such as cod keeps 6 to 8 months in the freezer for best quality.",
        ),
        Food(
            "salmon", "raw salmon", setOf("salmon fillet", "tuna", "mackerel", "trout", "oily fish", "fatty fish", "raw salmon"),
            "Cook salmon and other oily fish to $WHOLE_CUT inside, $FISH.", "Raw salmon keeps 1 to 2 days in the fridge.", "Raw salmon and other oily fish keep 2 to 3 months in the freezer for best quality.",
        ),
        Food(
            "prawns", "raw prawns", setOf("prawn", "shrimp", "shrimps", "king prawns", "lobster", "crab", "scallops", "shellfish"),
            "Cook prawns, lobster, crab and scallops until the flesh is pearly or white and opaque.", "Raw prawns keep 1 to 3 days in the fridge.", "Raw prawns keep 6 to 18 months in the freezer for best quality.",
        ),
        Food(
            "mussels", "live mussels", setOf("mussel", "clams", "oysters", "cockles"),
            "Cook mussels, clams and oysters until their shells open.", "Live mussels, clams and oysters keep 1 to 2 days in the fridge.", "Mussels, clams and oysters keep 2 to 3 months in the freezer for best quality.",
        ),
        // Eggs: firm, egg dishes 160 °F (FoodSafety.gov). FoodKeeper: in shell 3 to 5 weeks; beaten, frozen 12 months.
        Food(
            "eggs", "eggs", setOf("egg", "raw eggs", "fresh eggs", "an egg"),
            "Cook eggs until the yolk and white are firm, and egg dishes to $MINCED.", "Eggs keep 3 to 5 weeks in the fridge, in their shells.", "Don't freeze eggs in their shells. Beaten, they keep 12 months in the freezer.",
        ),
        Food(
            "hard_boiled_eggs", "hard-boiled eggs", setOf("hard boiled eggs", "hard-boiled egg", "hard boiled egg", "boiled eggs", "boiled egg"),
            null, "Hard-boiled eggs keep 1 week in the fridge.", "Don't freeze hard-boiled eggs.",
        ),
        Food(
            "egg_dishes", "egg dishes", setOf("egg dish", "quiche", "frittata", "omelette", "omelet", "scrambled eggs"),
            "Cook egg dishes such as quiche and frittata to $MINCED in the middle.", "Egg dishes keep 3 to 4 days in the fridge.", "Egg dishes keep 2 to 3 months in the freezer for best quality.",
        ),
        // Cooked food: reheat to 165 °F, sauces and soups to a rolling boil (FSIS). FoodKeeper's leftover rows.
        Food(
            "leftovers", "leftovers", setOf("leftover", "cooked food", "cooked meat", "takeaway", "takeout", "left overs", "cooked leftovers"),
            "Reheat leftovers to $REHEAT all the way through, and bring sauces, soups and gravy to a rolling boil.", "Leftovers keep 3 to 4 days in the fridge.", "Leftovers with meat, fish or egg keep 2 to 3 months in the freezer for best quality.",
        ),
        Food(
            "cooked_chicken", "cooked chicken", setOf("cooked chicken", "roasted chicken leftovers", "rotisserie chicken", "chicken leftovers", "cooked turkey", "leftover chicken"),
            reheat("cooked chicken"), "Cooked chicken keeps 3 to 4 days in the fridge.", "Cooked chicken keeps 4 to 6 months in the freezer for best quality.",
        ),
        Food(
            "cooked_rice", "cooked rice", setOf("cooked rice", "rice", "leftover rice", "fried rice"),
            reheat("cooked rice"), "Cooked rice keeps 3 to 4 days in the fridge.", "Cooked rice keeps 1 to 2 months in the freezer for best quality.",
        ),
        Food(
            "cooked_pasta", "cooked pasta", setOf("cooked pasta", "pasta", "leftover pasta", "spaghetti", "noodles"),
            reheat("cooked pasta"), "Cooked pasta keeps 3 to 5 days in the fridge.", "Cooked pasta keeps 1 to 2 months in the freezer for best quality.",
        ),
        Food(
            "cooked_fish", "cooked fish", setOf("cooked fish", "leftover fish", "cooked salmon", "cooked prawns", "cooked shellfish"),
            reheat("cooked fish"), "Cooked fish keeps 3 to 4 days in the fridge.", "Cooked fish keeps 1 to 2 months in the freezer for best quality.",
        ),
        Food(
            "cooked_vegetables", "cooked vegetables", setOf("cooked vegetables", "cooked veg", "cooked potatoes", "mashed potatoes", "mash", "roast potatoes"),
            reheat("cooked vegetables"), "Cooked vegetables and potatoes keep 3 to 4 days in the fridge.", "Cooked vegetables and potatoes keep 1 to 2 months in the freezer for best quality.",
        ),
        Food(
            "soup", "soup", setOf("soups", "stew", "stews"),
            "Reheat soups and stews to a rolling boil.", "Soups and stews keep 3 to 4 days in the fridge.", "Soups and stews keep 2 to 3 months in the freezer for best quality.",
        ),
        Food(
            "casserole", "casseroles", setOf("casseroles", "lasagne", "lasagna", "pasta bake", "shepherd's pie", "cottage pie"),
            "Cook casseroles to $REHEAT in the middle, and reheat them to the same.", "Casseroles keep 3 to 4 days in the fridge.", null,
        ),
        Food(
            "pizza", "pizza", setOf("leftover pizza", "pizza slices"),
            reheat("leftover pizza"), "Leftover pizza keeps 3 to 4 days in the fridge.", "Leftover pizza keeps 1 to 2 months in the freezer for best quality.",
        ),
        // Dairy and bread (FoodKeeper).
        Food(
            "milk", "milk", setOf("opened milk", "semi skimmed milk", "skimmed milk", "whole milk", "a pint of milk"),
            null, "Keep milk in the fridge and use it by the date on the carton.", "Milk keeps 3 months in the freezer for best quality.",
        ),
        Food(
            "butter", "butter", setOf("salted butter", "unsalted butter"),
            null, "Butter keeps 1 to 2 months in the fridge.", "Butter keeps 6 to 9 months in the freezer for best quality.", leftOut = null,
        ),
        Food(
            "hard_cheese", "hard cheese", setOf("cheese", "cheddar", "parmesan", "swiss cheese", "block of cheese"),
            null, "Hard cheese such as cheddar keeps 6 months in the fridge unopened, and 3 to 4 weeks once opened.", "Hard cheese keeps 6 months in the freezer for best quality.", leftOut = null,
        ),
        Food(
            "soft_cheese", "soft cheese", setOf("brie", "camembert", "goat's cheese", "goats cheese", "goat cheese"),
            null, "Soft cheese such as brie keeps 1 to 2 weeks in the fridge.", "Soft cheese keeps 6 months in the freezer for best quality.",
        ),
        Food(
            "yogurt", "yogurt", setOf("yoghurt", "yogurts", "yoghurts"),
            null, "Yogurt keeps 1 to 2 weeks in the fridge.", "Yogurt keeps 1 to 2 months in the freezer for best quality.",
        ),
        Food(
            "bread", "bread", setOf("loaf", "a loaf", "sliced bread", "rolls", "bread rolls"),
            null, "Shop-bought bread keeps 2 to 3 weeks in the fridge.", "Bread keeps 3 to 5 months in the freezer for best quality.",
            leftOut = "Shop-bought bread keeps 14 to 18 days at room temperature.",
        ),
    )

    /** The keys, in the order the tool declares them. */
    val keys: List<String> = foods.map { it.key }

    fun find(name: String?): Food? {
        val n = name?.trim()?.lowercase()?.replace('_', ' ')?.takeIf { it.isNotEmpty() } ?: return null
        return foods.firstOrNull { it.key.replace('_', ' ') == n } ?: foods.firstOrNull { n in it.aliases }
    }

    /** [about] as one of [QUESTIONS], or null when it is none of them (then everything known is said). */
    fun question(about: String?): String? {
        val a = about?.trim()?.lowercase()?.replace('-', ' ')?.takeIf { it.isNotEmpty() } ?: return null
        return a.replace(' ', '_').takeIf { it in QUESTIONS } ?: QUESTION_ALIASES[a]
    }

    /** What [food] has for [question], in [system]'s measures; null when the table has nothing. */
    fun sentence(food: Food, question: String, system: MeasurementSystem): String? {
        val s = when (question) {
            "temperature" -> food.temperature
            "fridge" -> food.fridge
            "freezer" -> food.freezer
            else -> food.leftOut
        } ?: return null
        return MEASURE.replace(s) { m -> m.groupValues[if (system == MeasurementSystem.US) 2 else 1] }
    }

    /** With no question: the temperature, then the fridge and freezer times, as far as the table has them. */
    fun everything(food: Food, system: MeasurementSystem): String =
        listOf("temperature", "fridge", "freezer").mapNotNull { sentence(food, it, system) }.joinToString(" ")

    /** The sentences for what the table lacks. */
    fun missing(food: Food, question: String): String = when (question) {
        "temperature" -> "I don't have a safe cooking temperature for ${food.name}."
        "fridge" -> "I don't have a fridge time for ${food.name}."
        "freezer" -> "I don't have a freezer time for ${food.name}."
        else -> "I don't have a time out of the fridge for ${food.name}."
    }

    fun unknownFood(asked: String) =
        "I don't have food safety advice for $asked. I know meat, poultry, fish, eggs, leftovers, dairy and bread."

    const val WHICH_FOOD = "Which food do you mean?"

    private val MEASURE = Regex("""\[([^|\]]+)\|([^]]+)]""")
}

/** Safe cooking temperatures and storage times ([FoodSafety]), with temperatures in the household's [measurement]. */
class FoodSafetyTool(private val measurement: () -> MeasurementSystem = { MeasurementSystem.METRIC }) : Tool {
    override val spec = ToolSpec(
        NAME,
        "Food safety from a built-in USDA table: the safe inside temperature to cook or reheat a food to, how long it " +
            "keeps in the fridge or the freezer, and how long it may stay out of the fridge.",
        schema {
            string("food", "The food", required = true, enum = FoodSafety.keys)
            string(
                "about",
                "What is asked: temperature (cooking or reheating), fridge, freezer, or left_out (out of the fridge); leave out when it is not said",
                enum = FoodSafety.QUESTIONS,
            )
        },
    )

    override suspend fun invoke(args: JsonObject): ToolResult {
        val asked = args.str("food") ?: return ToolResult(false, FoodSafety.WHICH_FOOD)
        val food = FoodSafety.find(asked) ?: return ToolResult(false, FoodSafety.unknownFood(asked))
        val system = measurement()
        val question = FoodSafety.question(args.str("about")) ?: return ToolResult(true, FoodSafety.everything(food, system))
        val sentence = FoodSafety.sentence(food, question, system) ?: return ToolResult(false, FoodSafety.missing(food, question))
        return ToolResult(true, sentence)
    }

    companion object {
        const val NAME = "food_safety"
    }
}

/** The kitchen tools, as the app registers them, reading the household's [measurement] at each call. */
object KitchenTools {
    fun all(measurement: () -> MeasurementSystem = { MeasurementSystem.METRIC }): List<Tool> =
        listOf(ConvertUnitsTool(measurement), CookingTimeTool(measurement), FoodSafetyTool(measurement))
}

private fun String.cap(): String = replaceFirstChar { it.uppercase() }

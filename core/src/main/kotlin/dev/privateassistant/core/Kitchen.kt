package dev.privateassistant.core

import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToLong

/*
 * Built-in kitchen tools: unit conversions and cooking times, from small tables in this file. Deterministic, no
 * network, never a model's guess. Only 9 of 40 kitchen questions got a useful Wikipedia summary, and none of the
 * cooking times or conversions did (docs/MODEL-PLAN.md, "General questions with a Wikipedia lookup").
 *
 * FunctionGemma does not know these tools yet: the app registers them (AppGraph), and the next training round (data
 * v3) teaches them. Until then nothing calls them.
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

/** The kitchen tools, as the app registers them, reading the household's [measurement] at each call. */
object KitchenTools {
    fun all(measurement: () -> MeasurementSystem = { MeasurementSystem.METRIC }): List<Tool> =
        listOf(ConvertUnitsTool(measurement), CookingTimeTool(measurement))
}

private fun String.cap(): String = replaceFirstChar { it.uppercase() }

package dev.privateassistant.core

import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.Words
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToLong

/*
 * Built-in kitchen tools: unit conversions, cooking times and food safety, from small tables in this file.
 * Deterministic, no network, never a model's guess. Only 9 of 40 kitchen questions got a useful Wikipedia summary, and
 * none of the cooking times or conversions did (docs/MODEL-PLAN.md, "General questions with a Wikipedia lookup"); no
 * key-less online source has safe temperatures or storage times (docs/LOOKUP-SOURCES.md).
 *
 * FunctionGemma learned `convert_units` and `cooking_time` in data v3 and `food_safety` in data v5; v6 is the first
 * shipped file that calls `food_safety` (docs/MODEL-PLAN.md, "FunctionGemma data v5" and "FunctionGemma data v6").
 *
 * Every sentence, unit name and food name the tools say is in the replies catalogue ([Say.Kitchen], English in
 * lang/en/replies.properties), and the words that are read (aliases, amounts in words) are in the language pack's
 * `values.json` (`kitchen`, through [Words]); the tables here keep the facts (sizes, temperatures) and the keys.
 */

/** The language pack's kitchen words ([dev.privateassistant.core.i18n.KitchenWords]). */
private val kitchenWords get() = Words.current.values.kitchen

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
        /** Spoken in quarters ("1 and a half cups") rather than as a decimal. */
        val inQuarters: Boolean = false,
    ) {
        /** Other ways of writing it, in the language pack ("tbsp", "°c"). */
        val aliases: Set<String> get() = kitchenWords.units[key].orEmpty().toSet()

        /** The unit's name for [count] of it ("cup", "cups"), from the catalogue ([Say.Kitchen.unit]). */
        fun name(count: Number): String = Say.Kitchen.unit(key, "count" to count)
    }

    /** In this order: a word two units share is the first's ("c" is a cup; "°c" is Celsius). */
    val units = listOf(
        Measure("teaspoon", Kind.VOLUME, 5.0, inQuarters = true),
        Measure("tablespoon", Kind.VOLUME, 15.0, inQuarters = true),
        Measure("cup", Kind.VOLUME, 240.0, inQuarters = true),
        Measure("fluid_ounce", Kind.VOLUME, 30.0),
        Measure("millilitre", Kind.VOLUME, 1.0),
        Measure("litre", Kind.VOLUME, 1000.0),
        Measure("gram", Kind.WEIGHT, 1.0),
        Measure("kilogram", Kind.WEIGHT, 1000.0),
        Measure("ounce", Kind.WEIGHT, 28.349523125),
        Measure("pound", Kind.WEIGHT, 453.59237),
        Measure("celsius", Kind.TEMPERATURE, 0.0),
        Measure("fahrenheit", Kind.TEMPERATURE, 0.0),
        Measure("gas_mark", Kind.TEMPERATURE, 0.0),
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

    class Ingredient(val key: String, val gramsPerCup: Double) {
        val gramsPerMl: Double get() = gramsPerCup / TABLE_CUP_ML

        /** Other names for it, in the language pack ("plain flour"). */
        val aliases: Set<String> get() = kitchenWords.ingredients[key].orEmpty().toSet()
    }

    val all = listOf(
        Ingredient("flour", 120.0),
        Ingredient("sugar", 200.0),
        Ingredient("butter", 227.0),
        Ingredient("rice", 185.0),
        Ingredient("milk", 244.0),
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
        val amountText = args.str("amount") ?: return ToolResult(false, Say.Kitchen.howMuch())
        val from = KitchenUnits.find(args.str("from")) ?: return unknownUnit(args.str("from"))
        val amount = Amounts.parse(amountText) ?: return ToolResult(false, Say.Kitchen.noAmount())
        // A unit the user named always wins; with none, the answer is in the household's measures.
        val to = args.str("to")?.let { KitchenUnits.find(it) ?: return unknownUnit(it) }
            ?: KitchenUnits.defaultTarget(from, amount * KitchenUnits.sizeOf(from, system), system)
        val temperature = from.kind == KitchenUnits.Kind.TEMPERATURE
        if (amount < 0 && !temperature) return ToolResult(false, Say.Kitchen.negative())
        if (temperature != (to.kind == KitchenUnits.Kind.TEMPERATURE)) {
            return ToolResult(false, Say.Kitchen.temperatureAndAmount())
        }
        return if (temperature) temperature(amount, from, to) else amount(amount, from, to, args.str("ingredient"), system)
    }

    private fun unknownUnit(name: String?) = ToolResult(false, name?.let { Say.Kitchen.unknownUnit(it) } ?: Say.Kitchen.unknownUnitSaid())

    private fun amount(amount: Double, from: KitchenUnits.Measure, to: KitchenUnits.Measure, ingredientName: String?, system: MeasurementSystem): ToolResult {
        val same = from.kind == to.kind
        val ingredient = if (same) null else Ingredients.find(ingredientName) ?: return ToolResult(
            false,
            if (ingredientName == null) Say.Kitchen.needIngredient() else Say.Kitchen.unknownIngredient(ingredientName),
        )
        val base = amount * KitchenUnits.sizeOf(from, system)
        val toSize = KitchenUnits.sizeOf(to, system)
        val result = when {
            same -> base / toSize
            // Volume to weight: millilitres to grams, by the ingredient's weight per millilitre.
            from.kind == KitchenUnits.Kind.VOLUME -> base * ingredient!!.gramsPerMl / toSize
            else -> base / ingredient!!.gramsPerMl / toSize
        }
        val input = Amounts.speakInput(amount, from).let { if (ingredient != null) Say.Kitchen.of(it, ingredientName!!.trim().lowercase()) else it }
        val (spoken, exact) = Amounts.speak(result, to)
        return ToolResult(true, sentence(input, spoken, exact))
    }

    private fun temperature(value: Double, from: KitchenUnits.Measure, to: KitchenUnits.Measure): ToolResult {
        val fahrenheit = when (from.key) {
            "celsius" -> value * 9 / 5 + 32
            "fahrenheit" -> value
            else -> KitchenUnits.gasMarks.firstOrNull { abs(it.first - value) < 1e-9 }?.second
                ?: return ToolResult(false, Say.Kitchen.gasRange())
        }
        val input = Amounts.speakInput(value, from)
        return when (to.key) {
            "gas_mark" -> {
                val (mark, f) = KitchenUnits.gasMarks.minBy { abs(it.second - fahrenheit) }
                if (abs(f - fahrenheit) > 12.5) {
                    ToolResult(false, Say.Kitchen.noGasMark(input.cap()))
                } else {
                    ToolResult(true, sentence(input, Amounts.gasMark(mark), abs(f - fahrenheit) < 1e-6))
                }
            }
            else -> {
                val out = if (to.key == "celsius") (fahrenheit - 32) * 5 / 9 else fahrenheit
                val rounded = out.roundToLong()
                ToolResult(true, sentence(input, Say.Kitchen.amount(rounded.toString(), to.name(rounded)), abs(rounded - out) < 1e-6))
            }
        }
    }

    private fun sentence(input: String, output: String, exact: Boolean) =
        if (exact) Say.Kitchen.exactly(input.cap(), output) else Say.Kitchen.about(input.cap(), output)

    companion object {
        const val NAME = "convert_units"
    }
}

/** Reading and speaking amounts for [ConvertUnitsTool]. */
internal object Amounts {
    /**
     * Amounts in words: the number words up to twelve (`numbers.units`) and the fractions (`kitchen.fractions`), from
     * the language pack. Twelve is as far as amounts were ever read in words.
     */
    private val words: Map<String, Double>
        get() = Words.current.values.numbers.units.filterValues { it <= 12 }.mapValues { it.value.toDouble() } + kitchenWords.fractions

    /** "2", "1.5", "1,5", "1/2", "1 1/2", "one and a half", "a quarter", "half"; null when it is not an amount. */
    fun parse(text: String): Double? {
        val numbers = Words.current.values.numbers
        val words = words
        fun withoutArticle(s: String): String = numbers.one.fold(s) { t, article -> t.removePrefix("$article ") }
        var s = text.trim().lowercase().replace(Regex("\\s+"), " ")
        if (numbers.one.any { s.startsWith("$it ") }) s = s.substringAfter(' ')
        if (s.isEmpty()) return null
        // "one and a half": each side of "and" on its own, its "a" dropped ("a half" is a half, not one and a half).
        val parts = s.split(*numbers.and.map { " $it " }.toTypedArray()).flatMap { side ->
            val t = withoutArticle(side.trim())
            if (t in words) listOf(t) else t.split(' ')
        }
        var total = 0.0
        for (p in parts) total += part(p, words, numbers.one) ?: return null
        return total
    }

    private fun part(p: String, words: Map<String, Double>, one: List<String>): Double? {
        words[p]?.let { return it }
        if (p in one) return 1.0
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
        return Say.Kitchen.amount(number(rounded), unit.name(rounded)) to close(rounded, value)
    }

    /** The amount as the person gave it: quarters for cups and spoons when it is a whole number of quarters. */
    fun speakInput(value: Double, unit: KitchenUnits.Measure): String {
        if (unit.key == "gas_mark") return gasMark(value)
        val quarters = (value * 4).roundToLong()
        if (unit.inQuarters && quarters > 0 && close(quarters / 4.0, value)) return quarters(quarters, unit)
        return Say.Kitchen.amount(number(value), unit.name(value))
    }

    fun gasMark(mark: Double): String = when (mark) {
        0.25 -> Say.Kitchen.gasMarkQuarter()
        0.5 -> Say.Kitchen.gasMarkHalf()
        else -> Say.Kitchen.gasMark(number(mark))
    }

    /** "2 cups", "half a cup", "1 and a half cups": [quarters] of [unit]. The unit's name is for 1, or for 2 and more. */
    private fun quarters(quarters: Long, unit: KitchenUnits.Measure): String {
        val whole = quarters / 4
        val one = unit.name(1)
        val many = unit.name(2)
        return when (val part = (quarters % 4).toInt()) {
            0 -> Say.Kitchen.amount(whole.toString(), unit.name(whole))
            else -> if (whole == 0L) {
                when (part) {
                    1 -> Say.Kitchen.quarterOf(one)
                    2 -> Say.Kitchen.halfOf(one)
                    else -> Say.Kitchen.threeQuartersOf(one)
                }
            } else {
                when (part) {
                    1 -> Say.Kitchen.andAQuarter(whole, many)
                    2 -> Say.Kitchen.andAHalf(whole, many)
                    else -> Say.Kitchen.andThreeQuarters(whole, many)
                }
            }
        }
    }

    private fun close(a: Double, b: Double) = abs(a - b) <= 1e-6 * maxOf(1.0, abs(b))

    /** "240", "2.2", "-40": no trailing zeros, and the language's decimal separator ([ClockFormat.decimal]). */
    fun number(v: Double): String {
        val r = (v * 100).roundToLong() / 100.0
        return if (r == r.roundToLong().toDouble()) r.roundToLong().toString() else ClockFormat.current.decimal(r.toString().trimEnd('0').trimEnd('.'))
    }
}

/**
 * Typical cooking times for common foods, from a small table. Sources: the safe inside temperature for chicken,
 * 74 °C (165 °F), is the USDA Food Safety and Inspection Service's minimum; the times are the usual ranges given in
 * mainstream recipe guidance (for example BBC Good Food), and the answers say to check the packet where it varies.
 */
object CookingTimes {
    /**
     * A food: [key] names its sentences in the catalogue ([Say.Kitchen.cooking]): `<key>` says everything known, and
     * `<key>.<style>` each of [styles]. Its [aliases] and [styleAliases] (other words for a style, each turned into one
     * of [styles]) are the language pack's (`kitchen.cooking`, `kitchen.cooking_styles`).
     */
    class Food(val key: String, val styles: List<String> = emptyList()) {
        val aliases: Set<String> get() = kitchenWords.cooking[key].orEmpty().toSet()
        val styleAliases: Map<String, String> get() = kitchenWords.cookingStyles[key].orEmpty()

        val general: String get() = Say.Kitchen.cooking(key)

        fun style(style: String): String = Say.Kitchen.cooking("$key.$style")
    }

    val foods = listOf(
        Food("egg", listOf("soft", "medium", "hard")),
        Food("poached_egg"),
        Food("pasta", listOf("dried", "fresh")),
        Food("rice", listOf("white", "brown")),
        Food("potatoes", listOf("boiled", "roast", "baked")),
        Food("broccoli", listOf("boiled", "steamed")),
        Food("carrots"),
        Food("green_beans"),
        Food("peas"),
        Food("corn"),
        Food("chicken_breast"),
        Food("whole_chicken"),
        Food("salmon"),
        Food("steak", listOf("rare", "medium", "well_done")),
        Food("quinoa"),
        Food("couscous"),
        Food("porridge"),
        Food("lentils"),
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
        val sentence = key?.let { food.style(it) } ?: food.general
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
        val asked = args.str("food") ?: return ToolResult(false, Say.Kitchen.whichFood())
        val food = CookingTimes.find(asked)
            ?: return ToolResult(false, Say.Kitchen.noCookingTime(asked))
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
 * The sentences are in the replies catalogue ([Say.Kitchen.safety]: `<food>.name`, `.temperature`, `.fridge`,
 * `.freezer`, `.left_out`), with the safe temperatures passed in by name ([temperatures]); the foods'
 * aliases and the questions' other words are in the language pack's `values.json` (`kitchen.safety`,
 * `kitchen.safety_questions`). FoodKeeper is also published in Spanish
 * (https://www.fsis.usda.gov/shared/data/ES/foodkeeper.json, not read), for a Spanish pack. Each measure is written
 * "[metric|US]" as in [CookingTimes].
 */
object FoodSafety {
    /** What a question can be about, as the tool's `about` enum declares them. */
    val QUESTIONS = listOf("temperature", "fridge", "freezer", "left_out")

    /**
     * Words for a question that normalise a value the model gave ("refrigerator" is the fridge): the language pack's
     * `kitchen.safety_questions`.
     */
    private val QUESTION_ALIASES: Map<String, String> get() = kitchenWords.safetyQuestions

    /** What a food has for "how long may it stay out of the fridge". */
    enum class LeftOut {
        /** The 2-hour rule ([twoHours]). */
        TWO_HOURS,

        /** Its own sentence (`<food>.left_out`). */
        OWN,

        /** Nothing: the sources say nothing. */
        NONE,
    }

    /**
     * One food: [name] as spoken in the general sentences, then a sentence per question, each null when the sources
     * have nothing (the catalogue has no such sentence). [leftOut] is the 2-hour rule ([twoHours]) unless the food has
     * its own sentence or none.
     */
    class Food(val key: String, private val leftOutBy: LeftOut = LeftOut.TWO_HOURS) {
        /** Other names for the food, in the language pack (`kitchen.safety`). */
        val aliases: Set<String> get() = kitchenWords.safety[key].orEmpty().toSet()

        val name: String get() = Say.Kitchen.safety("$key.name")
        val temperature: String? get() = said("temperature")
        val fridge: String? get() = said("fridge")
        val freezer: String? get() = said("freezer")
        val leftOut: String?
            get() = when (leftOutBy) {
                LeftOut.TWO_HOURS -> twoHours(name)
                LeftOut.OWN -> said("left_out")
                LeftOut.NONE -> null
            }

        private fun said(question: String): String? = Say.Kitchen.safety.orNull("$key.$question", *temperatures())
    }

    /** [fahrenheit] as "[metric|US]": FoodSafety.gov's °C, rounded (145 °F is 63 °C, 160 °F 71 °C, 165 °F 74 °C). */
    private fun t(fahrenheit: Int): String {
        val celsius = ((fahrenheit - 32) * 5.0 / 9).roundToLong()
        return Say.Kitchen.degrees(celsius, fahrenheit)
    }

    /**
     * The safe temperatures the sentences name: poultry and reheating 165 °F, whole cuts 145 °F, minced meat 160 °F, the
     * 2-hour rule's 90 °F, and 140 °F for a ham packaged in a USDA-inspected plant.
     */
    private fun temperatures(): Array<Pair<String, Any?>> = arrayOf(
        "poultry" to t(165), "whole_cut" to t(145), "minced" to t(160), "reheat" to t(165), "warm" to t(90), "inspected" to t(140),
    )

    /** USDA FSIS: perishable food goes in the fridge within 2 hours, 1 hour above 90 °F; otherwise thrown away. */
    private fun twoHours(name: String) = Say.Kitchen.twoHours(name, t(90))

    val foods = listOf(
        // Poultry: 165 °F (FSIS). FoodKeeper: raw 1 to 2 days; frozen pieces 9 months, whole birds 12, ducks 6.
        Food("chicken"),
        Food("whole_chicken"),
        Food("turkey"),
        Food("duck"),
        Food("ground_poultry"),
        Food("stuffing"),
        // Ground meat and sausage: 160 °F (FSIS; poultry sausage 165 °F, FoodSafety.gov). FoodKeeper: raw 1 to 2 days.
        Food("ground_meat"),
        Food("sausages"),
        Food("game"),
        // Steaks, chops and roasts: 145 °F and a 3-minute rest (FSIS). FoodKeeper: raw 3 to 5 days, frozen 4 to 12 months.
        Food("beef"),
        Food("lamb"),
        Food("pork"),
        Food("raw_ham"),
        Food("ham"),
        Food("bacon"),
        Food("deli_meat"),
        // Fish 145 °F or flaking; shellfish by sight (FoodSafety.gov). FoodKeeper: raw 1 to 2 days; lean 6 to 8 months frozen, fatty 2 to 3.
        Food("fish"),
        Food("salmon"),
        Food("prawns"),
        Food("mussels"),
        // Eggs: firm, egg dishes 160 °F (FoodSafety.gov). FoodKeeper: in shell 3 to 5 weeks; beaten, frozen 12 months.
        Food("eggs"),
        Food("hard_boiled_eggs"),
        Food("egg_dishes"),
        // Cooked food: reheat to 165 °F, sauces and soups to a rolling boil (FSIS). FoodKeeper's leftover rows.
        Food("leftovers"),
        Food("cooked_chicken"),
        Food("cooked_rice"),
        Food("cooked_pasta"),
        Food("cooked_fish"),
        Food("cooked_vegetables"),
        Food("soup"),
        Food("casserole"),
        Food("pizza"),
        // Dairy and bread (FoodKeeper).
        Food("milk"),
        Food("butter", leftOutBy = LeftOut.NONE),
        Food("hard_cheese", leftOutBy = LeftOut.NONE),
        Food("soft_cheese"),
        Food("yogurt"),
        Food("bread", leftOutBy = LeftOut.OWN),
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
        "temperature" -> Say.Kitchen.noTemperature(food.name)
        "fridge" -> Say.Kitchen.noFridge(food.name)
        "freezer" -> Say.Kitchen.noFreezer(food.name)
        else -> Say.Kitchen.noLeftOut(food.name)
    }

    fun unknownFood(asked: String): String = Say.Kitchen.unknownFood(asked)

    val WHICH_FOOD: String get() = Say.Kitchen.whichFood()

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

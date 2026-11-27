package dev.privateassistant.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import java.text.Normalizer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Accented names match however they are said or typed: the command model strips accents ("Salón" reaches
 * the tools as "salon"), the recogniser may or may not write them, and the household types them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccentFoldingTest {
    @Test
    fun foldDropsAccentsLowerCasesAndSpellsOutLigatures() {
        assertEquals("salon", Text.fold("Salón"))
        assertEquals("lampara del salon", Text.fold("Lámpara del Salón"))
        assertEquals("bano", Text.fold("Baño"))
        assertEquals("habitacion de lucia", Text.fold("Habitación de Lucía"))
        assertEquals("nandu", Text.fold("ÑANDÚ"))
        assertEquals("creme brulee", Text.fold("Crème Brûlée"))
        assertEquals("strasse", Text.fold("Straße"))
        assertEquals("aeble", Text.fold("Æble"))
        assertEquals("coeur", Text.fold("Cœur"))
        assertEquals("ol", Text.fold("Øl"))
        assertEquals("lodz", Text.fold("Łódź"))
        assertEquals("istanbul", Text.fold("İstanbul"))
        // Only letters change: punctuation, digits and spaces are each caller's business.
        assertEquals("it's 7:30, 40% - ok?", Text.fold("It's 7:30, 40% - OK?"))
        // Written precomposed or as a letter and a combining accent, it is the same key.
        val decomposed = Normalizer.normalize("Salón", Normalizer.Form.NFD)
        assertTrue(decomposed.length == 6)
        assertEquals("salon", Text.fold(decomposed))
        for (s in listOf("Salón", "Straße", "Ñandú", "Œuvre")) assertEquals(Text.fold(s), Text.fold(Text.fold(s)), s)
    }

    private val dim = setOf(Capability.ON_OFF, Capability.DIM)
    private val lamp = Device("casambi:unit:1", "Lámpara del salón", DeviceKind.LIGHT, dim, room = "Salón")
    private val floor = Device("casambi:unit:2", "Lámpara de pie", DeviceKind.LIGHT, dim, room = "Salón")
    private val mirror = Device("casambi:unit:3", "Espejo", DeviceKind.LIGHT, dim, room = "Baño")
    private val shower = Device("casambi:unit:4", "Ducha", DeviceKind.LIGHT, dim, room = "Baño")
    private val group = Device("casambi:group:1", "Salón", DeviceKind.LIGHT_GROUP, dim, room = "Salón", memberIds = listOf(lamp.id, floor.id))
    private val dinner = Device("casambi:scene:1", "Cena romántica", DeviceKind.SCENE, setOf(Capability.ACTIVATE))
    private val devices = listOf(lamp, floor, mirror, shower, group, dinner)

    @Test
    fun roomsLightsAndScenesWithAccentsAreFoundWithOrWithoutThem() {
        val r = EntityResolver()
        for (said in listOf("salon", "salón", "the Salón", "SALON")) {
            assertEquals(listOf(group.id), r.resolveLights(said, devices)?.devices?.map { it.id }, said)
            assertTrue(r.namesLightExactly(said, devices), said)
        }
        for (said in listOf("bano", "baño", "the Baño")) {
            val match = assertNotNull(r.resolveLights(said, devices), said)
            assertEquals(listOf(mirror.id, shower.id), match.devices.map { it.id }, said)
            // The label is the home's own spelling, for what is said back.
            assertEquals("Baño", match.label, said)
        }
        for (said in listOf("lampara del salon", "lámpara del salón")) {
            assertEquals(listOf(lamp.id), r.resolveLights(said, devices)?.devices?.map { it.id }, said)
        }
        assertEquals(EntityResolver.Reference.Several(listOf("Lámpara del salón", "Lámpara de pie")), r.lookupLights("lampara", devices))
        assertEquals(dinner, r.resolveScene("cena romantica", devices))
        assertEquals(dinner, r.sceneNamedExactly("cena romantica", devices))
        assertEquals(dinner, r.sceneNamedExactly("Cena Romántica", devices))
        // Aliases too.
        val aliased = EntityResolver(HomeConfig(aliases = mapOf(mirror.id to listOf("Tocador de Ángela"))))
        assertEquals(listOf(mirror.id), aliased.resolveLights("tocador de angela", devices)?.devices?.map { it.id })
        // "All lights except the salon".
        assertEquals(listOf(mirror.id, shower.id), r.resolveLights("all", devices, except = listOf("salon"))?.devices?.map { it.id })
    }

    private fun routine(name: String, vararg phrases: String) = Routine("r-" + name.length, name, phrases = phrases.toList())

    @Test
    fun routinesAreFoundByAccentedNamesAndPhrases() {
        val night = routine("Buenas noches", "buenas noches", "hasta mañana")
        val film = routine("Noche de película", "hora de la película")
        val all = listOf(night, film)
        assertEquals(night, RoutineDirectory.find("buenas noches", all))
        assertEquals(film, RoutineDirectory.find("pelicula", all))
        assertEquals(film, RoutineDirectory.find("the película routine", all))
        assertEquals(film, RoutineDirectory.find("noche de pelicula", all))
        for (said in listOf("hasta manana", "Hasta mañana.", "¡Hasta mañana!")) {
            assertEquals("Buenas noches", RoutineDirectory.callForPhrase(said, all)?.args?.str("name"), said)
        }
        assertEquals("Noche de película", RoutineDirectory.callForPhrase("hora de la pelicula", all)?.args?.str("name"))
        assertEquals(RoutineDirectory.key("Película"), RoutineDirectory.key("pelicula"))
        assertEquals("hasta manana", RoutineDirectory.phraseForm("¡Hasta mañana!"))
    }

    /** Routines are saved with names and phrases as typed (nothing folded is stored), so a file saved before still matches. */
    @Test
    fun routinesSavedBeforeStillMatch() {
        val saved = """[{"id":"r-1","name":"Noche de película","phrases":["hora de la película","a dormir, señor"],"steps":[]}]"""
        val routines = Json { ignoreUnknownKeys = true }.decodeFromString<List<Routine>>(saved)
        for (said in listOf("hora de la película", "hora de la pelicula", "a dormir senor", "a dormir, señor")) {
            assertEquals("Noche de película", RoutineDirectory.callForPhrase(said, routines)?.args?.str("name"), said)
        }
        assertEquals(routines.single(), RoutineDirectory.find("noche de pelicula", routines))
    }

    @Test
    fun tvAppsWithAccentsAreFoundWithoutThem() {
        val apps = listOf(TvApp("com.example.cocina", "Cocina Fácil"), TvApp("com.example.futbol", "Fútbol Total"))
        assertEquals(TvApps.key("Cocina Fácil"), TvApps.key("cocina facil"))
        assertEquals(listOf("cocina", "facil"), TvApps.words("the Cocina Fácil app"))
        assertEquals("Cocina Fácil", TvApps.resolve("facil", apps)?.name)
        assertEquals("Cocina Fácil", TvApps.resolve("cocina facil", apps)?.name)
        assertEquals("Fútbol Total", TvApps.resolve("futbol total", apps)?.name)
        assertEquals("Fútbol Total", TvApps.resolve("FÚTBOL", apps)?.name)
    }

    /** List items are stored as said or typed; the same item with or without its accent is not added twice and can be ticked off. */
    @Test
    fun listItemsWithAccentsMatch() {
        // A list saved before this change, with the accents as typed.
        val store = MemoryTextStore("""{"nextId":3,"lists":{"shopping":[{"id":1,"text":"Café"},{"id":2,"text":"jalapeños"}]}}""")
        val book = ListBook(store)
        assertTrue(ListBook.same("café", "Cafe"))
        assertTrue(ListBook.same("Jalapeños", "jalapeno"))
        assertEquals(emptyList<String>() to listOf("cafe"), book.add(ListBook.SHOPPING, listOf("cafe")))
        assertEquals(listOf("Café", "jalapeños") to emptyList<String>(), book.remove(ListBook.SHOPPING, listOf("cafe", "jalapeno")))
        assertTrue(book.items(ListBook.SHOPPING).isEmpty())
    }

    @Test
    fun remindersAreCancelledByAnAccentedWordSaidWithoutIt() = runTest {
        val agenda = Agenda(backgroundScope, TimerManager(backgroundScope))
        agenda.addReminder("comprar café", System.currentTimeMillis() + 3_600_000)
        agenda.addReminder("llamar a mamá", System.currentTimeMillis() + 7_200_000)
        val tool = ReminderTool(agenda)
        assertEquals("Your reminder to comprar café is cancelled.", tool.invoke(jsonArgs("action" to "cancel", "about" to "cafe")).message)
        assertEquals("Your reminder to llamar a mamá is cancelled.", tool.invoke(jsonArgs("action" to "cancel", "about" to "mama")).message)
        assertTrue(agenda.reminders.value.isEmpty())
    }

    @Test
    fun clockWordsKeepAccentedWordsWhole() {
        assertEquals("7 de la manana", ClockWords.normalize("seven de la mañana"))
    }
}

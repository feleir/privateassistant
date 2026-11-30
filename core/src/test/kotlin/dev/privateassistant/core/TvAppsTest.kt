package dev.privateassistant.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TvAppsTest {
    // ---- catalog ---------------------------------------------------------------

    @Test
    fun catalogFindsAppsByNameAndAlias() {
        assertEquals("com.netflix.ninja", TvAppCatalog.byName("Netflix")?.packageName)
        assertEquals("com.netflix.ninja", TvAppCatalog.byName("netflix")?.packageName)
        assertEquals("com.disney.disneyplus", TvAppCatalog.byName("disney+")?.packageName)
        assertEquals("com.disney.disneyplus", TvAppCatalog.byName("Disney plus")?.packageName)
        assertEquals("com.disney.disneyplus", TvAppCatalog.byName("disney")?.packageName)
        assertEquals("com.amazon.amazonvideo.livingroom", TvAppCatalog.byName("prime")?.packageName)
        assertEquals("com.amazon.amazonvideo.livingroom", TvAppCatalog.byName("Amazon")?.packageName)
        assertEquals("com.amazon.amazonvideo.livingroom", TvAppCatalog.byName("primevideo")?.packageName)
        assertEquals("HBO Max", TvAppCatalog.byName("hbo")?.name)
        assertEquals("HBO Max", TvAppCatalog.byName("max")?.name)
        assertEquals("BBC iPlayer", TvAppCatalog.byName("iplayer")?.name)
        assertEquals("YouTube", TvAppCatalog.byName("you tube")?.name)
        assertEquals("YouTube Music", TvAppCatalog.byName("youtube music")?.name)
        assertEquals("Paramount+", TvAppCatalog.byName("paramount plus")?.name)
        assertEquals("Movistar Plus+", TvAppCatalog.byName("movistar")?.name)
        // "the" and "app" around a name are not part of it.
        assertEquals("Netflix", TvAppCatalog.byName("the Netflix app")?.name)
        // The catalog is never matched loosely: a near miss is not an app.
        assertNull(TvAppCatalog.byName("netflics"))
        assertNull(TvAppCatalog.byName("teletext"))
        assertNull(TvAppCatalog.byName(""))
    }

    @Test
    fun catalogFindsAppsByPackage() {
        assertEquals("YouTube", TvAppCatalog.byPackage("com.google.android.youtube.tv")?.name)
        assertEquals("YouTube Kids", TvAppCatalog.byPackage("com.google.android.youtube.tvkids")?.name)
        // Another build of the same app.
        assertEquals("HBO Max", TvAppCatalog.byPackage("com.hbo.hbonow")?.name)
        // A TV build of a catalog package ("<package>.tv") is the same app.
        assertEquals("Movistar Plus+", TvAppCatalog.byPackage("es.plus.yomvi.tv")?.name)
        // But a prefix that stops inside a segment is not.
        assertNull(TvAppCatalog.byPackage("com.netflix.ninjafoo"))
        assertNull(TvAppCatalog.byPackage("com.example.player"))
    }

    @Test
    fun catalogIsConsistent() {
        assertTrue(TvAppCatalog.entries.size >= 30, "about thirty common apps")
        val packages = TvAppCatalog.entries.flatMap { it.packages }
        assertEquals(packages.size, packages.toSet().size, "a package belongs to one app")
        val spoken = TvAppCatalog.entries.flatMap { e -> (listOf(e.name) + e.aliases).map { TvApps.key(it) } }
        assertEquals(spoken.size, spoken.toSet().size, "a spoken name belongs to one app: " + spoken.groupBy { it }.filter { it.value.size > 1 }.keys)
        for (e in TvAppCatalog.entries) {
            assertTrue(e.packages.isNotEmpty() && e.packages.all { TvApps.looksLikePackage(it) }, "${e.name} has a package")
            e.link?.let { assertTrue(':' in it, "${e.name} link has a scheme") }
        }
        assertTrue(TvAppCatalog.spokenNames.contains("Netflix") && TvAppCatalog.spokenNames.contains("hbo"))
    }

    @Test
    fun launchByLinkFirstThenByPackage() {
        // Measured on the household's Xiaomi TV Box (26 November): it ignores market://launch for every
        // app and opens Netflix and YouTube by link within 3 s. So a link goes first where there is one.
        assertEquals(TvAppCatalog.Launch.LINK, TvAppCatalog.LAUNCH_ORDER.first())
        assertEquals("https://www.netflix.com/title", TvAppCatalog.launchTarget("com.netflix.ninja"))
        assertEquals("market://launch?id=com.example.player", TvAppCatalog.launchTarget("com.example.player"))
        // Every way, in order: what to try when the first did not open the app.
        assertEquals(listOf("https://www.netflix.com/title", "market://launch?id=com.netflix.ninja"), TvAppCatalog.launchTargets("com.netflix.ninja"))
        assertEquals(listOf("market://launch?id=org.videolan.vlc"), TvAppCatalog.launchTargets("org.videolan.vlc"))
        // The order can still put the package first.
        val packageFirst = listOf(TvAppCatalog.Launch.PACKAGE, TvAppCatalog.Launch.LINK)
        assertEquals("market://launch?id=com.netflix.ninja", TvAppCatalog.launchTarget("com.netflix.ninja", packageFirst))
        assertEquals(listOf("market://launch?id=com.netflix.ninja", "https://www.netflix.com/title"), TvAppCatalog.launchTargets("com.netflix.ninja", packageFirst))
    }

    // ---- learning --------------------------------------------------------------

    @Test
    fun learnsAppsTheTvReports() {
        var apps = TvApps.learn(emptyList(), "com.netflix.ninja", at = 100)
        assertEquals(listOf(TvApp("com.netflix.ninja", "Netflix", lastUsedAt = 100)), apps)
        apps = TvApps.learn(apps, "com.example.cooking.tv", at = 200)
        assertEquals("Cooking", apps.last().name, "a name derived from the package")
        // Seen again: only the time changes.
        apps = TvApps.learn(apps, "com.netflix.ninja", at = 300)
        assertEquals(listOf(300L, 200L), apps.map { it.lastUsedAt })
        assertEquals(2, apps.size)
        // The launcher, settings and screensaver are not apps anyone asks for.
        for (system in listOf("com.google.android.tvlauncher", "com.google.android.apps.tv.launcherx", "com.android.tv.settings", "com.google.android.backdrop", "com.mitv.tvhome", "")) {
            assertSame(apps, TvApps.learn(apps, system, at = 400), system)
        }
    }

    @Test
    fun launchersAreNeverLearned() {
        // Home screens are flagged in the catalog: the household's box runs Projectivy, which it reports like an app.
        val launchers = listOf(
            "com.spocky.projengmenu", "com.google.android.apps.tv.launcherx", "com.google.android.tvlauncher",
            "com.google.android.leanbacklauncher", "com.amazon.tv.launcher", "com.android.tv.launcher",
        )
        for (pkg in launchers) {
            assertTrue(TvAppCatalog.isLauncher(pkg), pkg)
            assertTrue(TvApps.isSystem(pkg), pkg)
            assertTrue(TvApps.learn(emptyList(), pkg, at = 1).isEmpty(), "$pkg is never learned")
            assertNull(TvApps.add(emptyList(), pkg, at = 1), "$pkg is not added by hand either")
        }
        assertTrue(TvAppCatalog.launchers.all { it.launcher } && TvAppCatalog.launchers.isNotEmpty())
        // Not apps: never offered, never opened by name, never in the models' or the recogniser's names.
        assertTrue(TvAppCatalog.entries.none { it.launcher })
        assertNull(TvAppCatalog.byName("Projectivy Launcher"))
        assertNull(TvAppCatalog.byName("Google TV Home"))
        assertFalse(TvAppCatalog.spokenNames.any { it.contains("Projectivy") })
        assertTrue(TvAppCatalog.choices(emptyList()).none { it.launcher })
        assertFalse(TvAppCatalog.isLauncher("com.netflix.ninja"))
    }

    @Test
    fun anOlderListIsTidiedAtStart() {
        val kept = listOf(
            TvApp("com.netflix.ninja", "Netflix", 9),
            // Learned before launchers were flagged: removed.
            TvApp("com.spocky.projengmenu", "Projengmenu", 8),
            TvApp("com.google.android.apps.tv.launcherx", "Launcherx", 7),
            // Named after its package before the catalog knew it: the catalog's name now.
            TvApp("ch.rsi.player", "Player", 6),
            // Renamed by the household: theirs stays.
            TvApp("com.example.cooking.tv", "Cooking Channel", 5, hidden = true),
            TvApp("com.disney.disneyplus", "Disney", 4),
            TvApp("com.example.player", "Player", 3),
        )
        assertEquals(
            listOf(
                TvApp("com.netflix.ninja", "Netflix", 9),
                TvApp("ch.rsi.player", "RSI Play", 6),
                TvApp("com.example.cooking.tv", "Cooking Channel", 5, hidden = true),
                TvApp("com.disney.disneyplus", "Disney", 4),
                // Not in the catalog: the name made from the package is all there is.
                TvApp("com.example.player", "Player", 3),
            ),
            TvApps.tidy(kept),
        )
        // Tidy twice is tidy once; a tidy list is left as it is.
        assertEquals(TvApps.tidy(kept), TvApps.tidy(TvApps.tidy(kept)))
        val clean = listOf(TvApp("com.netflix.ninja", "Netflix", 9))
        assertEquals(clean, TvApps.tidy(clean))
    }

    @Test
    fun catalogNamesForTheBoxsApps() {
        assertEquals("RSI Play", TvApps.nameFor("ch.rsi.player"))
        assertEquals("Player", TvApps.madeUpName("ch.rsi.player"))
        assertEquals("Play Suisse", TvApps.nameFor("ch.srgssr.playsuisse"))
        assertEquals("RSI Play", TvApps.learn(emptyList(), "ch.rsi.player", at = 1).single().name)
    }

    @Test
    fun theCatalogsAppsToAddByHand() {
        val have = listOf(TvApp("com.netflix.ninja", "Netflix"), TvApp("com.hbo.hbonow", "HBO"), TvApp("com.disney.disneyplus.tv", "Disney+"))
        val choices = TvAppCatalog.choices(have).map { it.name }
        // Not what the TV already has (by any of the app's packages, or another build of one).
        assertFalse("Netflix" in choices)
        assertFalse("HBO Max" in choices)
        assertFalse("Disney+" in choices)
        assertTrue("Prime Video" in choices && "RSI Play" in choices && "Play Suisse" in choices)
        assertEquals(TvAppCatalog.entries.size - 3, choices.size)
        // Added by its catalog name: its TV package, never opened yet.
        val added = TvApps.add(have, "Prime Video", at = 0)
        assertEquals(TvApp("com.amazon.amazonvideo.livingroom", "Prime Video", 0), added?.last())
    }

    @Test
    fun learningKeepsTheHouseholdsChoices() {
        val apps = listOf(TvApp("com.netflix.ninja", "Films", lastUsedAt = 1), TvApp("com.example.junk", "Junk", hidden = true))
        val after = TvApps.learn(TvApps.learn(apps, "com.netflix.ninja", at = 50), "com.example.junk", at = 60)
        assertEquals(TvApp("com.netflix.ninja", "Films", lastUsedAt = 50), after[0], "a renamed app keeps its name")
        assertEquals(TvApp("com.example.junk", "Junk", lastUsedAt = 60, hidden = true), after[1], "a hidden app stays hidden")
    }

    @Test
    fun theListStaysSmall() {
        var apps = emptyList<TvApp>()
        for (i in 1..(TvApps.MAX_APPS + 10)) apps = TvApps.learn(apps, "com.example.app$i", at = i.toLong())
        assertEquals(TvApps.MAX_APPS, apps.size)
        assertFalse(apps.any { it.packageName == "com.example.app1" }, "the least recently used go first")
    }

    @Test
    fun derivedNames() {
        assertEquals("Netflix", TvApps.nameFor("com.netflix.ninja"))
        assertEquals("Cooking", TvApps.nameFor("com.example.cooking.tv"))
        assertEquals("Yomvi", TvApps.nameFor("es.example.yomvi.tv"))
        assertEquals("Mytube", TvApps.nameFor("org.mytube.android.tv.app"))
    }

    // ---- editing ---------------------------------------------------------------

    @Test
    fun addByCatalogNameOrPackage() {
        val byName = TvApps.add(emptyList(), "hbo", at = 5)
        assertEquals(listOf(TvApp("com.wbd.stream", "HBO Max", lastUsedAt = 5)), byName)
        val byPackage = TvApps.add(byName!!, "com.example.cooking.tv", at = 6)
        assertEquals(TvApp("com.example.cooking.tv", "Cooking", lastUsedAt = 6), byPackage!!.last())
        assertNull(TvApps.add(byPackage, "my favourite thing", at = 7), "not in the catalog and not a package")
        // Added again: shown again and moved to the front, not duplicated.
        val hidden = TvApps.setHidden(byPackage, "com.wbd.stream", true)
        val again = TvApps.add(hidden, "HBO Max", at = 8)!!
        assertEquals(2, again.size)
        assertEquals(TvApp("com.wbd.stream", "HBO Max", lastUsedAt = 8), again.first { it.packageName == "com.wbd.stream" })
    }

    @Test
    fun renameHideRemove() {
        val apps = listOf(TvApp("com.netflix.ninja", "Netflix", 2), TvApp("org.videolan.vlc", "VLC", 1))
        assertEquals("Films", TvApps.rename(apps, "com.netflix.ninja", "  Films ")[0].name)
        assertSame(apps, TvApps.rename(apps, "com.netflix.ninja", " "), "a blank name is ignored")
        assertTrue(TvApps.setHidden(apps, "org.videolan.vlc", true)[1].hidden)
        assertEquals(listOf("com.netflix.ninja"), TvApps.remove(apps, "org.videolan.vlc").map { it.packageName })
    }

    @Test
    fun panelShowsTheHouseholdsAppsMostRecentFirst() {
        val apps = listOf(TvApp("org.videolan.vlc", "VLC", 1), TvApp("com.netflix.ninja", "Netflix", 3), TvApp("com.example.junk", "Junk", 5, hidden = true))
        assertEquals(listOf("Netflix", "VLC"), TvApps.forPanel(apps).map { it.name })
        // Nothing learned yet: a few well-known apps.
        assertEquals(listOf("Netflix", "YouTube", "Prime Video", "Disney+", "Spotify"), TvApps.forPanel(emptyList()).map { it.name })
        assertEquals(TvApps.forPanel(emptyList()), TvApps.forPanel(listOf(TvApp("com.example.junk", "Junk", hidden = true))))
    }

    @Test
    fun promptNamesAreStableWhateverWasUsedLast() {
        val apps = listOf(TvApp("org.videolan.vlc", "VLC", 1), TvApp("com.netflix.ninja", "Netflix", 3), TvApp("com.example.junk", "Junk", 5, hidden = true))
        assertEquals(listOf("Netflix", "VLC"), TvApps.promptNames(apps))
        assertEquals(TvApps.promptNames(apps), TvApps.promptNames(apps.map { if (it.name == "VLC") it.copy(lastUsedAt = 99) else it }))
    }

    // ---- resolving -------------------------------------------------------------

    private val household = listOf(
        TvApp("com.netflix.ninja", "Netflix", 9),
        TvApp("com.wbd.stream", "HBO Max", 8),
        TvApp("com.a3.sgt", "ATRESplayer", 7),
        TvApp("com.example.cooking.tv", "Cooking Channel", 6),
        TvApp("com.example.junk", "Junk", 5, hidden = true),
        TvApp("com.example.kidstube", "Kids Tube", 4),
    )

    @Test
    fun resolvesExactNamesAndCatalogAliases() {
        assertEquals("com.netflix.ninja", TvApps.resolve("netflix", household)?.packageName)
        assertEquals("com.netflix.ninja", TvApps.resolve("Netflix app", household)?.packageName)
        assertEquals("com.wbd.stream", TvApps.resolve("hbo", household)?.packageName, "a catalog alias of a household app")
        assertEquals("com.wbd.stream", TvApps.resolve("max", household)?.packageName)
        assertEquals("com.a3.sgt", TvApps.resolve("atres player", household)?.packageName, "spaces don't matter")
        // A hidden app still opens when named exactly.
        assertEquals("com.example.junk", TvApps.resolve("junk", household)?.packageName)
    }

    @Test
    fun resolvesNearMissesOnlyAgainstTheHouseholdsApps() {
        assertEquals("com.netflix.ninja", TvApps.resolve("netflics", household)?.packageName)
        assertEquals("com.a3.sgt", TvApps.resolve("atress player", household)?.packageName)
        assertEquals("com.example.cooking.tv", TvApps.resolve("cooking", household)?.packageName, "part of a longer name")
        assertNull(TvApps.resolve("junc", household), "hidden apps are matched exactly only")
        assertNull(TvApps.resolve("channel", household.filterNot { it.name == "Junk" } + TvApp("com.example.news", "News Channel")), "ambiguous")
    }

    @Test
    fun resolvesCatalogAppsTheHouseholdHasNotUsedYet() {
        val app = TvApps.resolve("Disney plus", household)
        assertEquals(TvApp("com.disney.disneyplus", "Disney+"), app)
        assertEquals("com.amazon.amazonvideo.livingroom", TvApps.resolve("prime", emptyList())?.packageName)
        // Exact names only: a near miss of a catalog app the household never used is not a guess worth launching.
        assertNull(TvApps.resolve("disnee plush", emptyList()))
    }

    @Test
    fun unknownNamesResolveToNothing() {
        assertNull(TvApps.resolve("teletext", household))
        assertNull(TvApps.resolve("", household))
        assertNull(TvApps.resolve("the", household))
        // A package name is taken as said: that is the app, not a guess.
        assertEquals("org.example.player", TvApps.resolve("org.example.player", household)?.packageName)
    }

    @Test
    fun knownNamesCoverTheHouseholdAndTheCatalog() {
        assertTrue(TvApps.isKnown("netflix", household))
        assertTrue(TvApps.isKnown("cooking channel", household))
        assertTrue(TvApps.isKnown("disney plus", emptyList()))
        assertTrue(TvApps.isKnown("prime", emptyList()))
        assertFalse(TvApps.isKnown("cooking channel", emptyList()))
        assertFalse(TvApps.isKnown("teletext", household))
    }

    // ---- the tool --------------------------------------------------------------

    private class TvDriver : DeviceDriver {
        override val id = "tv"
        override val devices = MutableStateFlow(listOf(Device("tv:1", "TV", DeviceKind.TV, setOf(Capability.APP_LAUNCH))))
        override val status = MutableStateFlow(DriverStatus.CONNECTED)
        val sent = ArrayList<Command>()
        override suspend fun execute(deviceId: String, command: Command) {
            sent += command
        }
    }

    @Test
    fun toolOpensTheHouseholdsAppsByPackage() = runTest {
        val home = Home(backgroundScope, HomeConfig(tvApps = household))
        val tv = TvDriver()
        home.addDriver(tv)
        runCurrent()
        val tool = TvAppTool(home)
        assertEquals(ToolResult(true, "Opening HBO Max on the TV."), tool.invoke(jsonArgs("app" to "hbo")))
        assertEquals(ToolResult(true, "Opening Netflix on the TV."), tool.invoke(jsonArgs("app" to "netflics")))
        assertEquals(ToolResult(true, "Opening Disney+ on the TV."), tool.invoke(jsonArgs("app" to "disney plus")))
        assertEquals(listOf<Command>(Command.LaunchApp("com.wbd.stream"), Command.LaunchApp("com.netflix.ninja"), Command.LaunchApp("com.disney.disneyplus")), tv.sent)

        val unknown = tool.invoke(jsonArgs("app" to "teletext"))
        assertFalse(unknown.ok)
        assertEquals("I don't see teletext on the TV. Say the app's name as it appears, or add it in Settings under TV.", unknown.message)
        assertEquals(3, tv.sent.size, "an unknown name launches nothing")
    }

    @Test
    fun toolWithoutATv() = runTest {
        val home = Home(backgroundScope)
        val result = TvAppTool(home).invoke(jsonArgs("app" to "netflix"))
        assertNotNull(result)
        assertTrue(result.notApplicable)
    }
}

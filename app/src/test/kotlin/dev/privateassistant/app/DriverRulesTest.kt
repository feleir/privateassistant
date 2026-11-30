package dev.privateassistant.app

import dev.privateassistant.app.drivers.CasambiNodePicker
import dev.privateassistant.app.drivers.FoundTv
import dev.privateassistant.app.drivers.Reach
import dev.privateassistant.androidtv.ConnectionState
import dev.privateassistant.app.drivers.ScanStartLimiter
import dev.privateassistant.app.drivers.SeenNode
import dev.privateassistant.app.drivers.SwitchPress
import dev.privateassistant.app.drivers.SamsungLinkStatus
import dev.privateassistant.app.drivers.SoundOp
import dev.privateassistant.app.drivers.TvDuckMemory
import dev.privateassistant.app.drivers.TvRules
import dev.privateassistant.androidtv.VolumeInfo
import dev.privateassistant.core.Command
import dev.privateassistant.core.TvKey
import dev.privateassistant.samsungtv.SamsungTvInfo
import dev.privateassistant.samsungtv.SoundShown
import dev.privateassistant.samsungtv.Whereabouts
import dev.privateassistant.androidtv.playback.MediaPlayback
import dev.privateassistant.androidtv.playback.MediaSessionInfo
import dev.privateassistant.androidtv.playback.MediaSessions
import dev.privateassistant.casambi.SwitchEvent
import dev.privateassistant.core.Playback
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.TvApp
import dev.privateassistant.core.TvAppCatalog
import dev.privateassistant.core.TvApps
import dev.privateassistant.casambi.SwitchEventSource
import dev.privateassistant.casambi.SwitchEventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriverRulesTest {
    @Test
    fun reconnectPrefersTheStrongestNodeOfTheSavedNetwork() {
        val members = CasambiNodePicker.networkAddresses("aabbccddee01", listOf("aabbccddee05", "AA:BB:CC:DD:EE:06", ""))
        assertEquals(setOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:05", "AA:BB:CC:DD:EE:06"), members)
        val seen = listOf(
            SeenNode("AA:BB:CC:DD:EE:05", -80, 1_000),
            SeenNode("AA:BB:CC:DD:EE:06", -55, 1_000),
            SeenNode("11:22:33:44:55:66", -40, 1_000), // a neighbour's network, or one of ours with a new private address
            SeenNode("AA:BB:CC:DD:EE:01", -50, -60_000), // too old
        )
        assertEquals(
            listOf("AA:BB:CC:DD:EE:06", "AA:BB:CC:DD:EE:05", "11:22:33:44:55:66", "AA:BB:CC:DD:EE:01"),
            CasambiNodePicker.candidates(seen, members, "aabbccddee01", now = 2_000),
        )
        // Nothing heard: the saved address is still tried.
        assertEquals(listOf("AA:BB:CC:DD:EE:01"), CasambiNodePicker.candidates(emptyList(), members, "AA:BB:CC:DD:EE:01", now = 0))
    }

    /**
     * Tablet, 25 Nov 2026: a neighbouring network's node (same advertised name, stronger signal)
     * rejects our key. Once it has, it is not tried again, even though unknown nodes are otherwise
     * tried in case ours changed their private address; the saved address always stays.
     * The addresses are from the documentation range (RFC 7042), not the ones seen that day.
     */
    @Test
    fun aNodeThatRejectedOurKeyIsNotTriedAgain() {
        val members = CasambiNodePicker.networkAddresses("00005e005301", emptyList())
        val seen = listOf(
            SeenNode("00:00:5E:00:53:F0", -56, 1_000), // the other network, closer
            SeenNode("00:00:5E:00:53:01", -81, 1_000),
            SeenNode("11:22:33:44:55:66", -90, 1_000),
        )
        assertEquals(
            listOf("00:00:5E:00:53:01", "11:22:33:44:55:66"),
            CasambiNodePicker.candidates(seen, members, "00005e005301", now = 2_000, rejected = setOf("00:00:5E:00:53:F0")),
        )
        // A member is never excluded: if our own key is rejected, the error must still be seen.
        assertEquals(
            listOf("00:00:5E:00:53:01"),
            CasambiNodePicker.candidates(emptyList(), members, "00005e005301", now = 0, rejected = setOf("00:00:5E:00:53:01")),
        )
    }

    @Test
    fun scanStartsStayUnderAndroidsLimit() {
        var now = 0L
        val limiter = ScanStartLimiter(maxStarts = 4, windowMs = 30_000) { now }
        repeat(4) { assertEquals(0L, limiter.tryStart()); now += 1_000 }
        assertEquals(26_000L, limiter.tryStart())
        now = 30_000
        assertEquals(0L, limiter.tryStart())
    }

    private fun event(type: SwitchEventType, unit: Int = 32, index: Int = 1) = SwitchEvent(
        unitId = unit, button = 1, buttonIndex = index, type = type, source = SwitchEventSource.BUTTON_EVENT, held = false,
        pressDurationMs = null, inputCode = null, inputChannel = null, inputValue16 = null, opcode = 30, origin = 0, target = 0,
        age = 0, invocationFlags = 0, packetSequence = null, eventId = "x",
    )

    @Test
    fun switchEventsBecomePressesWithPlainActions() {
        assertEquals(SwitchPress(32, "Hall switch", 1, "press", 5), SwitchPress.from(event(SwitchEventType.BUTTON_PRESS), "Hall switch", 5))
        assertEquals("release", SwitchPress.from(event(SwitchEventType.BUTTON_RELEASE), null, 0).action)
        assertEquals("hold", SwitchPress.from(event(SwitchEventType.BUTTON_HOLD), null, 0).action)
        assertEquals("release_after_hold", SwitchPress.from(event(SwitchEventType.BUTTON_RELEASE_AFTER_HOLD), null, 0).action)
        assertEquals("input", SwitchPress.from(event(SwitchEventType.INPUT_EVENT), null, 0).action)
        assertEquals("Switch 32", SwitchPress.from(event(SwitchEventType.BUTTON_PRESS), " ", 0).unitName)
    }

    @Test
    fun duckingMutesOnlyWhatItCanUndo() {
        assertTrue(TvRules.shouldMuteForDuck(isOn = true, muted = false))
        assertFalse(TvRules.shouldMuteForDuck(isOn = true, muted = true)) // already muted by the user
        assertFalse(TvRules.shouldMuteForDuck(isOn = true, muted = null)) // unknown: the mute key toggles
        assertFalse(TvRules.shouldMuteForDuck(isOn = false, muted = false))
        assertTrue(TvRules.shouldUnmuteAfterDuck(mutedByUs = true, muted = true))
        assertFalse(TvRules.shouldUnmuteAfterDuck(mutedByUs = true, muted = false)) // someone unmuted it meanwhile
        assertFalse(TvRules.shouldUnmuteAfterDuck(mutedByUs = false, muted = true))
    }

    /** 15 → 9 is the owner's test on the box (26 November 2026): clearly quieter, still there. */
    @Test
    fun duckingLowersToSixtyPercentAndAtLeastTwoSteps() {
        assertEquals(9, TvRules.duckLevel(15))
        assertEquals(6, TvRules.duckLevel(10))
        assertEquals(3, TvRules.duckLevel(5))
        assertEquals(1, TvRules.duckLevel(3)) // 60 % would be one step: two instead
        assertEquals(0, TvRules.duckLevel(2))
        assertEquals(0, TvRules.duckLevel(1))
    }

    @Test
    fun theDuckPlanLowersAKnownLevelAndMutesOnlyWhenTheLevelIsNotUsable() {
        assertEquals(TvRules.DuckPlan.Lower(15, 9), TvRules.duckPlan(isOn = true, VolumeInfo(15, 15, muted = false)))
        assertEquals(TvRules.DuckPlan.Mute, TvRules.duckPlan(isOn = true, VolumeInfo(0, 0, muted = false)))
        assertEquals(TvRules.DuckPlan.Leave, TvRules.duckPlan(isOn = true, VolumeInfo(15, 15, muted = true)))
        assertEquals(TvRules.DuckPlan.Leave, TvRules.duckPlan(isOn = true, VolumeInfo(0, 15, muted = false)))
        assertEquals(TvRules.DuckPlan.Leave, TvRules.duckPlan(isOn = true, volume = null))
        assertEquals(TvRules.DuckPlan.Leave, TvRules.duckPlan(isOn = false, VolumeInfo(15, 15, muted = false)))
        assertEquals(TvRules.DuckPlan.Leave, TvRules.duckPlan(isOn = null, VolumeInfo(15, 15, muted = false)))
    }

    @Test
    fun theLevelIsRestoredOnlyWhereDuckingLeftIt() {
        val settled = TvDuckMemory(before = 15, loweredTo = 9, settled = true)
        assertTrue(TvRules.shouldRestore(9, settled))
        assertFalse(TvRules.shouldRestore(10, settled)) // someone turned it up
        assertFalse(TvRules.shouldRestore(5, settled))
        assertFalse(TvRules.shouldRestore(15, settled))
        // Stopped part-way down (a crash): anywhere on the way down is ours.
        val stepping = settled.copy(settled = false)
        assertTrue(TvRules.shouldRestore(12, stepping))
        assertTrue(TvRules.shouldRestore(9, stepping))
        assertFalse(TvRules.shouldRestore(15, stepping)) // never moved
        assertFalse(TvRules.shouldRestore(8, stepping))
        assertFalse(TvRules.shouldRestore(9, TvDuckMemory(muted = true)))
    }

    /**
     * "Turn the volume up" asks for steps on the box's 15-step scale; the Samsung has 100, so each requested step is
     * three of its key presses there (a default "up" of 3 is 9 of 100, not an unheard 3). A remote-panel tap stays one
     * press, like the TV's own remote.
     */
    @Test
    fun aRequestedStepIsThreeSamsungKeyPressesAndAPanelTapIsOne() {
        assertEquals(9, TvRules.samsungKeyPresses(SoundOp.Adjust(3, requested = true)))
        assertEquals(-6, TvRules.samsungKeyPresses(SoundOp.Adjust(-2, requested = true)))
        assertEquals(1, TvRules.samsungKeyPresses(SoundOp.Adjust(1)))
        assertEquals(-1, TvRules.samsungKeyPresses(SoundOp.Adjust(-1)))
    }

    @Test
    fun soundCommandsAreTheVolumeAndMuteOnes() {
        assertEquals(SoundOp.Adjust(3, requested = true), TvRules.soundOp(Command.AdjustVolume(3)))
        assertEquals(SoundOp.Adjust(-20, requested = true), TvRules.soundOp(Command.AdjustVolume(-50)))
        assertEquals(SoundOp.SetLevel(0.2f), TvRules.soundOp(Command.SetVolume(0.2f)))
        assertEquals(SoundOp.Adjust(1), TvRules.soundOp(Command.PressKey(TvKey.VOLUME_UP)))
        assertEquals(SoundOp.Adjust(-1), TvRules.soundOp(Command.PressKey(TvKey.VOLUME_DOWN)))
        assertEquals(SoundOp.Mute, TvRules.soundOp(Command.PressKey(TvKey.MUTE)))
        assertNull(TvRules.soundOp(Command.PressKey(TvKey.PAUSE)))
        assertNull(TvRules.soundOp(Command.PressKey(TvKey.POWER)))
        assertNull(TvRules.soundOp(Command.SetPower(false)))
    }

    @Test
    fun theTvsSoundStateIsTheSamsungsWhenItIsTheRoute() {
        val box = VolumeInfo(9, 15, muted = false)
        assertEquals(TvRules.Sound(0.6f, false), TvRules.sound(box, samsung = null))
        assertEquals(TvRules.Sound(0.32f, true), TvRules.sound(box, SoundShown(0.32f, true)))
        // A Samsung whose reading does not follow its keys: unknown, not the box's.
        assertEquals(TvRules.Sound(null, null), TvRules.sound(box, SoundShown(null, null)))
        assertEquals(TvRules.Sound(null, null), TvRules.sound(null, null))
        assertEquals(TvRules.Sound(null, true), TvRules.sound(VolumeInfo(0, 0, muted = true), null))
    }

    @Test
    fun theSamsungsStatusSaysWhereTheVolumeGoes() {
        val here = Whereabouts("192.168.1.54", identified = true)
        assertEquals(SamsungLinkStatus.NOT_SET_UP, TvRules.samsungStatus(paired = false, attempt = null, reachable = null, allowed = true, where = null))
        assertEquals(SamsungLinkStatus.WAITING_FOR_APPROVAL, TvRules.samsungStatus(false, SamsungLinkStatus.WAITING_FOR_APPROVAL, null, true, null))
        assertEquals(SamsungLinkStatus.CHECKING, TvRules.samsungStatus(paired = true, attempt = null, reachable = null, allowed = true, where = here))
        assertEquals(SamsungLinkStatus.CONNECTED, TvRules.samsungStatus(true, null, reachable = true, allowed = true, where = here))
        assertEquals(SamsungLinkStatus.NOT_ANSWERING, TvRules.samsungStatus(true, null, reachable = false, allowed = true, where = here))
        assertEquals(SamsungLinkStatus.ASKS_AGAIN, TvRules.samsungStatus(true, null, reachable = true, allowed = false, where = here))
        assertEquals(SamsungLinkStatus.REFUSED, TvRules.samsungStatus(true, SamsungLinkStatus.REFUSED, true, true, here))
        // Finding the TV: its address not checked yet, or a search under way.
        assertEquals(SamsungLinkStatus.CHECKING, TvRules.samsungStatus(true, null, true, true, here.copy(identified = null)))
        assertEquals(SamsungLinkStatus.CHECKING, TvRules.samsungStatus(true, null, false, true, here.copy(identified = false, searching = true)))
        // Not found, or another device at its address (even one whose UPnP answers): not answering, volume to the box.
        assertEquals(SamsungLinkStatus.NOT_ANSWERING, TvRules.samsungStatus(true, null, true, true, here.copy(identified = false, wrongDevice = true)))
        // Found at a new address that no longer takes the token.
        assertEquals(SamsungLinkStatus.ASKS_AGAIN, TvRules.samsungStatus(true, null, true, true, here.copy(tokenRejected = true)))

        assertTrue(TvRules.samsungIsTheRoute(paired = true, reachable = true, allowed = true, where = here))
        assertFalse(TvRules.samsungIsTheRoute(paired = true, reachable = false, allowed = true, where = here))
        assertFalse(TvRules.samsungIsTheRoute(paired = true, reachable = true, allowed = false, where = here))
        assertFalse(TvRules.samsungIsTheRoute(paired = false, reachable = true, allowed = true, where = here))
        // Keys go only to the device confirmed to be the paired TV.
        assertFalse(TvRules.samsungIsTheRoute(true, true, true, where = null))
        assertFalse(TvRules.samsungIsTheRoute(true, true, true, here.copy(identified = null)))
        assertFalse(TvRules.samsungIsTheRoute(true, true, true, here.copy(identified = false, wrongDevice = true)))
        assertFalse(TvRules.samsungIsTheRoute(true, true, true, here.copy(tokenRejected = true)))
    }

    @Test
    fun theSamsungsTokenIsKeptForTheSameTvAtAnyAddress() {
        val info = SamsungTvInfo.parse(
            """{"device":{"type":"Samsung SmartTV","duid":"uuid:00000000-0000-0000-0000-000000000000","modelName":"QE85Q60AAUXXN"},"name":"[TV] Samsung Q60AA 85"}""",
        )
        val id = "uuid:00000000-0000-0000-0000-000000000000"
        assertTrue(TvRules.samsungKeepsToken(savedId = id, savedHost = "192.168.1.54", host = "192.168.1.77", info = info))
        assertFalse(TvRules.samsungKeepsToken(savedId = "uuid:11111111-1111-1111-1111-111111111111", savedHost = "192.168.1.77", host = "192.168.1.77", info = info))
        // Paired before ids were kept: as before, by address.
        assertTrue(TvRules.samsungKeepsToken(savedId = null, savedHost = "192.168.1.54", host = "192.168.1.54", info = info))
        assertFalse(TvRules.samsungKeepsToken(savedId = null, savedHost = "192.168.1.54", host = "192.168.1.77", info = info))
        assertFalse(TvRules.samsungKeepsToken(savedId = null, savedHost = null, host = "192.168.1.54", info = info))
    }

    @Test
    fun aTypedSamsungAddressMustBeOnTheHomeNetwork() {
        assertNull(TvRules.samsungAddressProblem("192.168.1.20"))
        assertNull(TvRules.samsungAddressProblem("10.0.0.7"))
        for (off in listOf("8.8.8.8", "tv.example.com", "192.168.1", "http://192.168.1.54")) {
            assertEquals(off, "Type the TV's address on the home network, such as 192.168.1.54.", TvRules.samsungAddressProblem(off))
        }
    }

    @Test
    fun theTvIsFoundAgainByItsServiceName() {
        val found = listOf(FoundTv("Bedroom TV", "192.168.1.20"), FoundTv("Mi Box", "192.168.1.31"))
        assertEquals("192.168.1.31", TvRules.rediscoveredHost(found, "Mi Box", "MIBOX4"))
        assertEquals("192.168.1.31", TvRules.rediscoveredHost(found, null, "Mi Box"))
        assertNull(TvRules.rediscoveredHost(found, "Kitchen TV", null))
        assertNull(TvRules.rediscoveredHost(found + FoundTv("Mi Box", "192.168.1.32"), "Mi Box", null))
    }

    @Test
    fun theBoxesThatMayBeThePairedOneComeBestNameFirst() {
        val found = listOf(
            FoundTv("Xiaomi TV Box (2)", "192.0.2.61"),
            FoundTv("Bedroom TV", "192.0.2.20"),
            FoundTv("MiTV-AFKR0", "192.0.2.62"),
            FoundTv("Xiaomi TV Box", "192.0.2.60"),
            FoundTv("Xiaomi TV Box (Living room)", "192.0.2.63"),
            FoundTv("Xiaomi TV Box 2", "192.0.2.64"),
        )
        // The saved service name, then the TV's name, then the names mDNS gives a second box of either name.
        assertEquals(
            listOf("192.0.2.60", "192.0.2.62", "192.0.2.61"),
            TvRules.pairedCandidates(found, "Xiaomi TV Box", "MiTV-AFKR0").map { it.host },
        )
        assertEquals(listOf("192.0.2.62"), TvRules.pairedCandidates(found, null, "MiTV-AFKR0").map { it.host })
        assertEquals(emptyList<FoundTv>(), TvRules.pairedCandidates(found, "Kitchen TV", null))
        assertEquals(emptyList<FoundTv>(), TvRules.pairedCandidates(found, null, null))
        assertTrue(TvRules.isRenamed("Xiaomi TV Box (12)", "Xiaomi TV Box"))
        assertFalse(TvRules.isRenamed("Xiaomi TV Box ()", "Xiaomi TV Box"))
        assertFalse(TvRules.isRenamed("Xiaomi TV Box", "Xiaomi TV Box"))
    }

    @Test
    fun logsShowOnlyTheEndOfAnAddress() {
        assertEquals("…58", TvRules.shortHost("192.168.68.58"))
        assertEquals("…:1a2", TvRules.shortHost("fe80::1a2"))
        assertEquals("none", TvRules.shortHost(null))
    }

    @Test
    fun connectingAndDisconnectedAreBothAway() {
        // Each attempt of the reconnect loop flips between them; neither may restart looking for the box.
        assertEquals(Reach.AWAY, TvRules.reach(ConnectionState.CONNECTING))
        assertEquals(Reach.AWAY, TvRules.reach(ConnectionState.DISCONNECTED))
        assertEquals(Reach.CONNECTED, TvRules.reach(ConnectionState.CONNECTED))
        assertEquals(Reach.REFUSED, TvRules.reach(ConnectionState.PAIRING_REQUIRED))
    }

    @Test
    fun appsTheTvShowsAreLearned() {
        var cfg = HomeConfig()
        cfg = TvRules.learnCurrentApp(cfg, "com.netflix.ninja", at = 10)
        cfg = TvRules.learnCurrentApp(cfg, "com.google.android.apps.tv.launcherx", at = 20) // the TV's home screen
        cfg = TvRules.learnCurrentApp(cfg, "com.spocky.projengmenu", at = 25) // Projectivy, the household's launcher
        cfg = TvRules.learnCurrentApp(cfg, "", at = 30)
        cfg = TvRules.learnCurrentApp(cfg, null, at = 40)
        cfg = TvRules.learnCurrentApp(cfg, "com.example.cooking.tv", at = 50)
        assertEquals(listOf(TvApp("com.netflix.ninja", "Netflix", 10), TvApp("com.example.cooking.tv", "Cooking", 50)), cfg.tvApps)
        // Home shows the household's name for what is on.
        val renamed = cfg.copy(tvApps = TvApps.rename(cfg.tvApps, "com.example.cooking.tv", "Cooking Channel"))
        assertEquals("Cooking Channel", TvRules.currentAppName("com.example.cooking.tv", renamed.tvApps))
        assertEquals("YouTube", TvRules.currentAppName("com.google.android.youtube.tv", renamed.tvApps))
        assertEquals("Player", TvRules.currentAppName("org.example.player", renamed.tvApps))
        assertNull(TvRules.currentAppName("", renamed.tvApps))
        assertNull(TvRules.currentAppName(null, renamed.tvApps))
    }

    @Test
    fun appsAreLaunchedByLinkWhereThereIsOneWithThePackageAsTheFallback() {
        val apps = listOf(TvApp("com.example.cooking.tv", "Cooking Channel"))
        val netflix = TvRules.Launch("https://www.netflix.com/title", "com.netflix.ninja", fallback = "market://launch?id=com.netflix.ninja")
        // What open_tv_app and the remote's buttons send: the package, here resolved to the catalog's link.
        assertEquals(netflix, TvRules.launch("com.netflix.ninja", apps))
        // An app with no link goes by package, with nothing else to try.
        assertEquals(TvRules.Launch("market://launch?id=com.example.cooking.tv", "com.example.cooking.tv"), TvRules.launch("com.example.cooking.tv", apps))
        // A name still works (older routines), through the same resolver; a link is sent as given.
        assertEquals(TvRules.Launch("market://launch?id=com.example.cooking.tv", "com.example.cooking.tv"), TvRules.launch("cooking channel", apps))
        assertEquals(
            TvRules.Launch("https://www.disneyplus.com", "com.disney.disneyplus", fallback = "market://launch?id=com.disney.disneyplus"),
            TvRules.launch("Disney+", apps),
        )
        assertEquals(TvRules.Launch("plex://", null), TvRules.launch("plex://", apps))
        assertNull(TvRules.launch("teletext", apps))
        // With the package first, the link becomes the fallback.
        val packageFirst = listOf(TvAppCatalog.Launch.PACKAGE, TvAppCatalog.Launch.LINK)
        assertEquals(
            TvRules.Launch("market://launch?id=com.netflix.ninja", "com.netflix.ninja", fallback = "https://www.netflix.com/title"),
            TvRules.launch("com.netflix.ninja", apps, packageFirst),
        )
    }

    @Test
    fun whatThePlaybackLinkReadsBecomesTheTvsState() {
        val prime = "com.amazon.amazonvideo.livingroom"
        val netflix = "com.netflix.ninja"
        val apps = listOf(TvApp(prime, "Prime Video", 1), TvApp(netflix, "Netflix", 2))
        fun dump(pkg: String, state: Int, title: String? = null) =
            MediaSessions(listOf(MediaSessionInfo(pkg, active = true, playback = MediaPlayback.of(state), stateCode = state, title = title)))

        // Prime Video's metadata names only itself: that is not a title.
        assertEquals(TvRules.Playing(Playback.PLAYING, null, "Prime Video"), TvRules.playing(dump(prime, 3, "PrimeVideo"), prime, apps))
        assertEquals(TvRules.Playing(Playback.PAUSED, "The Crown", "Netflix"), TvRules.playing(dump(netflix, 2, "The Crown"), netflix, apps))
        assertEquals(TvRules.Playing(Playback.BUFFERING, "The Crown", "Netflix"), TvRules.playing(dump(netflix, 6, "The Crown"), netflix, apps))
        // Stopped (state 0 on the app in front, as after Stop on the box): no title, it would be the last one.
        assertEquals(TvRules.Playing(Playback.STOPPED, null, "Prime Video"), TvRules.playing(dump(prime, 0, "PrimeVideo"), prime, apps))
        assertEquals(TvRules.Playing(Playback.STOPPED, null, "Netflix"), TvRules.playing(dump(netflix, 1, "The Crown"), netflix, apps))
        // Nothing read, or no session that matters: not known.
        assertNull(TvRules.playing(null, prime, apps))
        assertNull(TvRules.playing(MediaSessions(emptyList()), prime, apps))
        assertNull(TvRules.playing(dump(netflix, 2), prime, apps))
    }

    @Test
    fun titlesThatOnlyNameTheAppAreDropped() {
        assertTrue(TvRules.namesTheApp("PrimeVideo", "Prime Video"))
        assertTrue(TvRules.namesTheApp("Netflix", "Netflix"))
        assertTrue(TvRules.namesTheApp("prime video", "Prime Video"))
        assertFalse(TvRules.namesTheApp("The Crown", "Netflix"))
        assertFalse(TvRules.namesTheApp("Prime Video", null))
    }
}

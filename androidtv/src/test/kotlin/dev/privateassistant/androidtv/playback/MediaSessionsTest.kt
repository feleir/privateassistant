package dev.privateassistant.androidtv.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `dumpsys media_session` as the TV prints it. The android11-prime-* fixtures are the household's box (MiTV-AFKR0,
 * Android 11) with Prime Video open: idle, playing and paused, as read on the TV itself. The Android 9 and 14 ones
 * follow AOSP's MediaSessionRecord.dump and PlaybackState.toString for those versions: "metadata:" without a space on 9,
 * "state=PAUSED(2)" and a session id in the header on 14.
 */
class MediaSessionsTest {
    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/media_session/$name.txt")) { "missing fixture $name" }.readText()

    private val prime = "com.amazon.amazonvideo.livingroom"

    @Test
    fun theBoxWithPrimeVideoOpenAndNothingPlaying() {
        val dump = MediaSessions.parse(fixture("android11-prime-idle"))
        val session = dump.sessions.single()
        assertEquals(prime, session.packageName)
        assertEquals(false, session.active)
        assertEquals(MediaPlayback.NONE, session.playback)
        assertEquals(0, session.stateCode)
        assertEquals(0L, session.positionMs)
        assertEquals(615597503L, session.updatedAt)
        // Prime Video names only itself, never what is on.
        assertEquals("PrimeVideo", session.title)
        assertEquals(prime, dump.mediaButtonPackage)
        assertEquals(listOf(prime), dump.recentAudioPackages)

        // State 0 on the app in front: after Stop, Prime Video stays open with state 0, so it reads as stopped.
        val now = dump.nowPlaying(currentApp = prime)!!
        assertEquals(MediaPlayback.STOPPED, now.playback)
        assertEquals(prime, now.packageName)
    }

    @Test
    fun theBoxPlayingAndPaused() {
        val playing = MediaSessions.parse(fixture("android11-prime-playing"))
        with(playing.sessions.single()) {
            assertTrue(active)
            assertEquals(MediaPlayback.PLAYING, playback)
            assertEquals(1609979L, positionMs)
            assertEquals(1.0f, speed)
            assertEquals(615792200L, updatedAt)
        }
        assertEquals(MediaPlayback.PLAYING, playing.nowPlaying(prime)?.playback)

        val paused = MediaSessions.parse(fixture("android11-prime-paused"))
        assertEquals(MediaPlayback.PAUSED, paused.nowPlaying(prime)?.playback)
        assertEquals(1663713L, paused.nowPlaying(prime)?.positionMs)
        // With the launcher in front, a paused Prime Video is not what matters; nothing else plays.
        assertNull(paused.nowPlaying("com.google.android.tvlauncher"))
        // ...but a playing one is, whatever is in front.
        assertEquals(prime, playing.nowPlaying("com.google.android.tvlauncher")?.packageName)
    }

    @Test
    fun android9WithMusicPlayingBehindAPausedFilm() {
        val dump = MediaSessions.parse(fixture("android9-two-sessions"))
        assertEquals(listOf("com.spotify.tv.android", "com.netflix.ninja", "com.example.player"), dump.sessions.map { it.packageName })
        val spotify = dump.sessions[0]
        assertEquals(MediaPlayback.PLAYING, spotify.playback)
        // The custom action's commas and quotes do not confuse the fields after it.
        assertEquals(81234L, spotify.positionMs)
        assertEquals(9120044L, spotify.updatedAt)
        assertEquals("Bohemian Rhapsody", spotify.title)
        val netflix = dump.sessions[1]
        assertEquals(MediaPlayback.PAUSED, netflix.playback)
        assertEquals("The Crown", netflix.title)
        // No PlaybackState at all: unknown, not stopped.
        val player = dump.sessions[2]
        assertNull(player.stateCode)
        assertEquals(MediaPlayback.NONE, player.playback)
        assertNull(player.title)

        // The app in front matters most, even paused while something else plays.
        assertEquals("com.netflix.ninja", dump.nowPlaying("com.netflix.ninja")?.packageName)
        assertEquals(MediaPlayback.PAUSED, dump.nowPlaying("com.netflix.ninja")?.playback)
        // In front with no state of its own: the one that plays.
        assertEquals("com.spotify.tv.android", dump.nowPlaying("com.example.player")?.packageName)
        // Not knowing what is in front: the one that plays.
        assertEquals("Bohemian Rhapsody", dump.nowPlaying(null)?.title)
        assertEquals("com.spotify.tv.android", dump.mediaButtonPackage)
        assertTrue(dump.recentAudioPackages.isEmpty())
    }

    @Test
    fun android14NamesTheStateAndNumbersTheSession() {
        val dump = MediaSessions.parse(fixture("android14-state-names"))
        assertEquals(listOf("com.google.android.youtube.tv", "com.plexapp.android"), dump.sessions.map { it.packageName })
        val youtube = dump.sessions[0]
        assertEquals(2, youtube.stateCode)
        assertEquals(MediaPlayback.PAUSED, youtube.playback)
        assertEquals(125000L, youtube.positionMs)
        // A title with a comma: the subtitle and description are the last two fields.
        assertEquals("Pasta, three ways", youtube.title)
        assertEquals(MediaPlayback.BUFFERING, dump.sessions[1].playback)
        assertEquals(MediaPlayback.BUFFERING, dump.nowPlaying("com.plexapp.android")?.playback)
        assertEquals("com.google.android.youtube.tv", dump.mediaButtonPackage)
        assertEquals(listOf("com.google.android.youtube.tv", "com.plexapp.android"), dump.recentAudioPackages)
    }

    @Test
    fun everyPlaybackStateCodeHasAMeaning() {
        val expected = mapOf(
            0 to MediaPlayback.NONE, 1 to MediaPlayback.STOPPED, 2 to MediaPlayback.PAUSED, 3 to MediaPlayback.PLAYING,
            4 to MediaPlayback.PLAYING, 5 to MediaPlayback.PLAYING, 6 to MediaPlayback.BUFFERING, 7 to MediaPlayback.NONE,
            8 to MediaPlayback.BUFFERING, 9 to MediaPlayback.BUFFERING, 10 to MediaPlayback.BUFFERING, 11 to MediaPlayback.BUFFERING,
        )
        for ((code, playback) in expected) assertEquals(playback, MediaPlayback.of(code), "state $code")
        assertEquals(MediaPlayback.NONE, MediaPlayback.of(42))
        assertEquals(3, MediaSessions.stateCode("PLAYING"))
        assertEquals(10, MediaSessions.stateCode("SKIPPING_TO_NEXT"))
        assertNull(MediaSessions.stateCode("DANCING"))
    }

    @Test
    fun aStateWrittenAsANameAloneIsRead() {
        val dump = MediaSessions.parse(
            """
            Sessions Stack - have 1 sessions:
                tag com.example.tv/tag (userId=0)
                  ownerPid=1, ownerUid=2, userId=0
                  package=com.example.tv
                  active=true
                  state=PlaybackState {state=PLAYING, position=5, buffered position=0, speed=1.0, updated=10, actions=0, custom actions=[], active item id=-1, error=null}
                  metadata: size=0, description=null
            """.trimIndent(),
        )
        assertEquals(MediaPlayback.PLAYING, dump.sessions.single().playback)
        assertEquals(5L, dump.sessions.single().positionMs)
    }

    @Test
    fun nothingUsefulGivesNoSessions() {
        assertTrue(MediaSessions.parse("").sessions.isEmpty())
        assertTrue(MediaSessions.parse("Can't find service: media_session\n").sessions.isEmpty())
        val empty = MediaSessions.parse("MEDIA SESSION SERVICE (dumpsys media_session)\n\nUser Records:\nRecord for full_user=0\n  Sessions Stack - have 0 sessions:\n")
        assertTrue(empty.sessions.isEmpty())
        assertNull(empty.nowPlaying("com.netflix.ninja"))
    }

    private val netflix = "com.netflix.ninja"
    private val youtube = "com.google.android.youtube.tv"

    /** The household's box on 27 November, read on the TV: Netflix and YouTube, each playing and paused. */
    @Test
    fun netflixPlayingAndPausedOnTheBox() {
        val playing = MediaSessions.parse(fixture("android11-netflix-playing"))
        val now = playing.nowPlaying(currentApp = netflix)!!
        assertEquals(netflix, now.packageName)
        assertEquals(MediaPlayback.PLAYING, now.playback)
        // Netflix publishes no metadata: no title to say.
        assertNull(now.title)
        val paused = MediaSessions.parse(fixture("android11-netflix-paused")).nowPlaying(currentApp = netflix)!!
        assertEquals(MediaPlayback.PAUSED, paused.playback)
        assertEquals(61327L, paused.positionMs)
    }

    @Test
    fun youtubePlayingAndPausedWithNetflixStoppedBehindIt() {
        val playing = MediaSessions.parse(fixture("android11-youtube-playing"))
        assertEquals(3, playing.sessions.size)
        val now = playing.nowPlaying(currentApp = youtube)!!
        assertEquals(youtube, now.packageName)
        assertEquals(MediaPlayback.PLAYING, now.playback)
        // YouTube names the video ("title, channel"); the fixture's are placeholders.
        assertEquals("A video title", now.title)
        val paused = MediaSessions.parse(fixture("android11-youtube-paused"))
        assertEquals(MediaPlayback.PAUSED, paused.nowPlaying(currentApp = youtube)?.playback)
        // Netflix left stopped (state 1) behind YouTube is not what is on.
        assertEquals(youtube, paused.nowPlaying(currentApp = youtube)?.packageName)
    }

    @Test
    fun whetherTheAppCanStopComesFromItsAdvertisedActions() {
        // PlaybackState.ACTION_STOP (1): Prime Video offers it; YouTube (382) and Netflix (1049468) do not, and
        // ignore the stop key on the household's box.
        assertEquals(true, MediaSessions.parse(fixture("android11-prime-playing")).nowPlaying(prime)?.canStop)
        assertEquals(false, MediaSessions.parse(fixture("android11-youtube-playing")).nowPlaying(youtube)?.canStop)
        assertEquals(false, MediaSessions.parse(fixture("android11-netflix-playing")).nowPlaying(netflix)?.canStop)
    }
}

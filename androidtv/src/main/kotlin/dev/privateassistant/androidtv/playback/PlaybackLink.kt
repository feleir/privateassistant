package dev.privateassistant.androidtv.playback

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What decides whether the link reads the TV. [tvOn] is "the remote protocol is connected and says the TV is on". */
data class LinkConditions(val enabled: Boolean, val approved: Boolean, val host: String?, val tvOn: Boolean)

/** What Settings → TV → "What's playing" says. */
enum class PlaybackLinkStatus {
    /** The switch is off. */
    OFF,
    /** On, but the TV is off or the remote isn't connected: nothing to read. */
    TV_OFF,
    /** On, but the TV has never allowed this tablet: waiting for the Connect button. */
    NEEDS_CONNECT,
    CONNECTING,
    /** Connect was pressed and the TV is asking "Allow debugging?". */
    WAITING_FOR_APPROVAL,
    /** Reading what's playing. */
    CONNECTED,
    /** Nothing answers on the debugging port: network debugging is off on the TV. */
    NOT_AVAILABLE,
    /** The TV said no, or did not answer in time, or no longer allows the key: press Connect again. */
    REFUSED,
    /** A working connection stopped answering; trying again by itself. */
    LOST,
}

/**
 * Reads the TV's media sessions over the debugging link while it makes sense: only while [LinkConditions] say the TV is
 * on, every [FAST_MS] while someone may be looking ([run]'s `fast`), every [SLOW_MS] otherwise, every [BURST_MS] for a
 * moment after a media key ([burst]). Every failure is quiet: [sessions] goes null (playback "not known") and [status]
 * says why. The TV asks "Allow debugging?" on each new connection with an unknown key, so a connection is opened by
 * itself only with a key the TV has allowed before; otherwise it waits for [connect].
 */
class PlaybackLink(
    private val openShell: (host: String, handshakeTimeoutMs: Int) -> TvShell,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Called with true after the TV first lets this key in, and false when it no longer does: to remember it. */
    private val onApproved: (Boolean) -> Unit = {},
) {
    private val _status = MutableStateFlow(PlaybackLinkStatus.OFF)
    val status: StateFlow<PlaybackLinkStatus> = _status.asStateFlow()

    private val _sessions = MutableStateFlow<MediaSessions?>(null)
    /** The latest reading, or null while there is none to trust. */
    val sessions: StateFlow<MediaSessions?> = _sessions.asStateFlow()

    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var connectAsked = false
    @Volatile private var burstUntil = Long.MIN_VALUE

    private var shell: TvShell? = null
    /** True once [shell] has completed a read: its handshake is done, so a hung read can be cut by closing it. */
    private var shellProven = false
    /** Allowed in this run, before the caller's [LinkConditions.approved] catches up. */
    private var allowedHere = false
    /** Why the last Connect did not work, shown until the next one. */
    private var lastRefusal: PlaybackLinkStatus? = null

    /** The user pressed Connect: open the link now, waiting up to [APPROVAL_WAIT_MS] for Allow on the TV. */
    fun connect() {
        connectAsked = true
        wake.trySend(Unit)
    }

    /** A play, pause or stop key was just sent: read often for a moment so the change shows (and can be confirmed). */
    fun burst() {
        burstUntil = clock() + BURST_FOR_MS
        wake.trySend(Unit)
    }

    suspend fun run(conditions: Flow<LinkConditions>, fast: StateFlow<Boolean>) = coroutineScope {
        // Someone starts looking (the app comes to the front, or the assistant listens): read at once.
        launch { fast.drop(1).filter { it }.collect { wake.trySend(Unit) } }
        try {
            conditions.distinctUntilChanged().collectLatest { c -> session(c, fast) }
        } finally {
            closeShell()
        }
    }

    private suspend fun session(c: LinkConditions, fast: StateFlow<Boolean>) {
        if (!c.enabled || c.host == null) {
            stop(PlaybackLinkStatus.OFF)
            allowedHere = false
            lastRefusal = null
            connectAsked = false
            return
        }
        if (!c.tvOn) {
            stop(PlaybackLinkStatus.TV_OFF)
            return
        }
        var allowed = c.approved || allowedHere
        var retry = RETRY_MS
        while (true) {
            val asked = connectAsked
            if (!allowed && !asked) {
                stop(lastRefusal ?: PlaybackLinkStatus.NEEDS_CONNECT)
                wake.receive()
                continue
            }
            connectAsked = false
            if (asked) closeShell()
            val failure = readOnce(c.host, asked)
            if (failure == null) {
                retry = RETRY_MS
                lastRefusal = null
                if (!allowed || !c.approved) {
                    allowed = true
                    if (!allowedHere) {
                        allowedHere = true
                        onApproved(true)
                    }
                }
                pause(interval(fast.value))
                continue
            }
            closeShell()
            _sessions.value = null
            when (failure) {
                TvLinkFailure.UNREACHABLE -> {
                    _status.value = PlaybackLinkStatus.NOT_AVAILABLE
                    if (!allowed) lastRefusal = PlaybackLinkStatus.NOT_AVAILABLE
                    else pause(UNREACHABLE_RETRY_MS)
                }
                TvLinkFailure.NOT_ALLOWED_YET, TvLinkFailure.REFUSED -> {
                    _status.value = PlaybackLinkStatus.REFUSED
                    lastRefusal = PlaybackLinkStatus.REFUSED
                    if (allowed || allowedHere || c.approved) onApproved(false)
                    allowed = false
                    allowedHere = false
                }
                TvLinkFailure.DROPPED -> {
                    _status.value = PlaybackLinkStatus.LOST
                    pause(retry)
                    retry = (retry * 2).coerceAtMost(RETRY_MAX_MS)
                }
            }
        }
    }

    /** One reading. Null on success, else why it failed. */
    private suspend fun readOnce(host: String, asked: Boolean): TvLinkFailure? = coroutineScope {
        val fresh = shell == null
        if (fresh) _status.value = PlaybackLinkStatus.CONNECTING
        // Connect pressed: the port answers at once, then the handshake waits on the TV's question.
        val waiting = if (asked) launch {
            delay(SHOW_WAITING_AFTER_MS)
            if (_status.value == PlaybackLinkStatus.CONNECTING) _status.value = PlaybackLinkStatus.WAITING_FOR_APPROVAL
        } else null
        try {
            val s = shell ?: withContext(io) { openShell(host, if (asked) APPROVAL_WAIT_MS else HANDSHAKE_MS) }.also {
                shell = it
                shellProven = false
            }
            // A connection that has worked can hang (the TV went to sleep mid-read): closing it ends the read. A new
            // one is bounded by its handshake timeout instead, as closing cannot reach a handshake in progress.
            var done = false
            val watchdog = if (shellProven) launch {
                try {
                    delay(READ_TIMEOUT_MS)
                } finally {
                    if (!done) s.close()
                }
            } else null
            val text = try {
                withContext(io) { s.read(TvReadCommand.MEDIA_SESSIONS) }
            } finally {
                done = true
                watchdog?.cancel()
            }
            shellProven = true
            _sessions.value = MediaSessions.parse(text)
            _status.value = PlaybackLinkStatus.CONNECTED
            null
        } catch (e: TvLinkException) {
            e.failure
        } catch (e: java.io.IOException) {
            TvLinkFailure.DROPPED
        } finally {
            waiting?.cancel()
        }
    }

    private fun interval(fast: Boolean): Long = when {
        clock() < burstUntil -> BURST_MS
        fast -> FAST_MS
        else -> SLOW_MS
    }

    /** Waits [millis], or less if woken (Connect, a key, someone looking). */
    private suspend fun pause(millis: Long) {
        withTimeoutOrNull(millis) { wake.receive() }
    }

    private fun stop(status: PlaybackLinkStatus) {
        closeShell()
        _sessions.value = null
        _status.value = status
    }

    private fun closeShell() {
        shell?.close()
        shell = null
        shellProven = false
    }

    companion object {
        const val FAST_MS = 2_500L
        const val SLOW_MS = 15_000L
        const val BURST_MS = 500L
        const val BURST_FOR_MS = 4_000L
        /** For a key the TV already allows. dadb also uses it as the read timeout. */
        const val HANDSHAKE_MS = 10_000
        /** After Connect: time to walk to the TV and choose Allow. */
        const val APPROVAL_WAIT_MS = 120_000
        const val SHOW_WAITING_AFTER_MS = 3_500L
        const val READ_TIMEOUT_MS = 8_000L
        const val RETRY_MS = 2_000L
        const val RETRY_MAX_MS = 60_000L
        const val UNREACHABLE_RETRY_MS = 60_000L
    }
}

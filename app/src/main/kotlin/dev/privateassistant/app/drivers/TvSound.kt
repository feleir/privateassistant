package dev.privateassistant.app.drivers

import dev.privateassistant.androidtv.VolumeInfo
import dev.privateassistant.app.data.FileKeyValueStore
import dev.privateassistant.app.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Where listening left the box's volume, kept in [TvDuckStore] until it is restored, so a crash or restart mid-duck
 * restores it on the next connect ([TvDuck.resume]).
 */
@Serializable
data class TvDuckMemory(
    /** The level to put back: the box's from before ducking, moved by its volume commands meanwhile; null when it was muted instead. */
    val before: Int? = null,
    /** Where ducking lowered it to (while not [settled]: where it was going). */
    val loweredTo: Int? = null,
    /** False from before the first key until the lowering finished: a crash in between leaves the level on the way. */
    val settled: Boolean = false,
    /** Ducked with the mute key, because the level was not usable. */
    val muted: Boolean = false,
)

/**
 * Where [TvDuck] keeps its [TvDuckMemory]: the drivers' store (`files/drivers/tv-duck`), not the settings, so a duck
 * or a restore neither rewrites the settings file nor wakes everything that watches the settings. A duck an older
 * version left in the settings ([dev.privateassistant.app.data.AppSettings.tvDuck]) is moved here once, when this is made.
 *
 * Like [SettingsStore.update], a write that fails keeps the in-memory value and is logged; the next change tries again.
 */
class TvDuckStore(
    private val store: FileKeyValueStore,
    settings: SettingsStore,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    @Volatile private var memory: TvDuckMemory? = read()

    init {
        settings.value.tvDuck?.let { old ->
            if (memory == null) save(old)
            settings.update { it.copy(tvDuck = null) }
        }
    }

    fun load(): TvDuckMemory? = memory

    @Synchronized
    fun save(m: TvDuckMemory?) {
        if (m == memory) return
        memory = m
        try {
            store.put(KEY, m?.let { json.encodeToString(TvDuckMemory.serializer(), it) })
        } catch (e: IOException) {
            log("The TV's volume from before listening could not be saved (${e.javaClass.name})", null)
        }
    }

    private fun read(): TvDuckMemory? {
        val text = try {
            store.get(KEY)
        } catch (e: IOException) {
            log("The TV's volume from before listening could not be read (${e.javaClass.name})", null)
            null
        } ?: return null
        return try {
            json.decodeFromString(TvDuckMemory.serializer(), text)
        } catch (e: IllegalArgumentException) {
            // SerializationException is one; a damaged entry means nothing to restore, as no entry does.
            log("The TV's volume from before listening was damaged (${e.javaClass.name})", null)
            null
        }
    }

    companion object {
        /** The entry's key in the drivers' store. */
        const val KEY = "tv-duck"
        private val json = Json { ignoreUnknownKeys = true }
    }
}

/** The box as ducking sees it: its own music volume over the remote protocol. */
interface DuckBox {
    val isOn: Boolean?
    val volume: VolumeInfo?
    /** Steps the volume to [level], asking [keepGoing] before each key. True if reached. */
    suspend fun stepTo(level: Int, keepGoing: () -> Boolean): Boolean
    /** The mute key, which toggles. */
    suspend fun pressMute()
}

/**
 * Lowers the box's own volume (STREAM_MUSIC, 0..15, which is what the room hears through the TV and soundbar) while
 * the assistant listens, and puts back exactly what it was, or what a volume command meanwhile made of it ([command]);
 * mutes instead only when the level is not usable. Only the latest [set] counts, and everything runs under one lock,
 * so it is safe to call from any thread.
 */
class TvDuck(
    private val scope: CoroutineScope,
    private val box: () -> DuckBox?,
    private val load: () -> TvDuckMemory?,
    private val save: (TvDuckMemory?) -> Unit,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
    /** Where the work runs: it writes a file ([TvDuckStore]), so not the main thread in the app. */
    private val context: CoroutineContext = EmptyCoroutineContext,
) {
    private val lock = Mutex()
    @Volatile private var wanted = false

    /** Ducks ([ducked] true) or restores. A later call overrides an earlier one, even one under way. */
    fun set(ducked: Boolean): Job {
        wanted = ducked
        return scope.launch(context) {
            lock.withLock { if (wanted == ducked) apply(ducked) }
        }
    }

    /** The box (re)connected with its volume known: finish a restore left from before (a crash, a dropped connection). */
    fun resume(): Job = scope.launch(context) {
        lock.withLock { if (!wanted) apply(false) }
    }

    /**
     * The box's own volume command [op] (the assistant's or the remote panel's), which [send] carries out, with no duck
     * or restore under way. While the level is lowered for listening, the command counts from the level from before,
     * so the restore does not undo it: "volume up" moves the box up from where ducking left it, and the restore goes
     * to the level from before plus the same steps; an exact level ends the duck; after "mute" the restore waits until
     * it is unmuted. Not listening, a restore that was waiting goes ahead afterwards.
     */
    suspend fun command(op: SoundOp, send: suspend () -> Unit) = lock.withLock {
        val m = load()
        val b = box()
        val v = b?.volume
        val before = m?.before
        when {
            // Nothing lowered (or ducked with the mute key, which [restore] already handles), or the box not usable.
            m == null || before == null || b == null || v == null || b.isOn != true || v.max <= 0 -> send()
            // Moved since ducking by someone else (the TV's own remote): theirs stands, and so does this command.
            !TvRules.shouldRestore(v.level, m) -> {
                save(null)
                send()
            }
            op is SoundOp.Adjust -> adjust(b, v.level, v.max, before, op.steps)
            op is SoundOp.SetLevel -> {
                send()
                save(null)
            }
            // The mute key: [restore] waits while muted, and an unmute leaves the level where ducking put it.
            else -> send()
        }
        if (!wanted) apply(false)
    }

    /**
     * [steps] while lowered from [before]: the box moves from [level] now, so the change is heard at once, and what is
     * kept moves with it. Stepped (each key waits for the box's report) so the level kept is the one the box reached.
     */
    private suspend fun adjust(b: DuckBox, level: Int, max: Int, before: Int, steps: Int) {
        val target = (before + steps).coerceIn(0, max)
        val to = (level + steps).coerceIn(0, max)
        // Anywhere between here and there counts as ours if the app dies on the way ([TvRules.shouldRestore]).
        save(TvDuckMemory(before = target, loweredTo = minOf(level, to), settled = false))
        b.stepTo(to) { true }
        save(TvDuckMemory(before = target, loweredTo = b.volume?.level ?: to, settled = true))
    }

    private suspend fun apply(ducked: Boolean) {
        try {
            if (ducked) lower() else restore()
        } catch (e: IOException) {
            log(if (ducked) "Could not lower the TV for listening" else "Could not restore the TV's volume", e)
        }
    }

    private suspend fun lower() {
        // Already ducked, or a restore still waits for the box: keep the level from before the first duck.
        if (load() != null) return
        val b = box() ?: return
        when (val plan = TvRules.duckPlan(b.isOn, b.volume)) {
            TvRules.DuckPlan.Leave -> Unit
            TvRules.DuckPlan.Mute -> mute(b)
            is TvRules.DuckPlan.Lower -> {
                save(TvDuckMemory(before = plan.from, loweredTo = plan.to, settled = false))
                b.stepTo(plan.to) { wanted }
                val now = b.volume?.level
                if (now == null || now == plan.from) {
                    // Nothing moved: the keys do not change this box's level (or listening ended at once).
                    save(null)
                    if (wanted) mute(b)
                    return
                }
                save(TvDuckMemory(before = plan.from, loweredTo = now, settled = true))
            }
        }
    }

    private suspend fun mute(b: DuckBox) {
        if (!TvRules.shouldMuteForDuck(b.isOn, b.volume?.muted)) return
        save(TvDuckMemory(muted = true))
        b.pressMute()
    }

    private suspend fun restore() {
        val m = load() ?: return
        // Not connected, volume not reported yet, or asleep: kept for resume().
        val b = box() ?: return
        val v = b.volume ?: return
        if (b.isOn == false) return
        if (m.muted) {
            if (TvRules.shouldUnmuteAfterDuck(mutedByUs = true, muted = v.muted)) b.pressMute()
            save(null)
            return
        }
        // Muted meanwhile ("mute the TV" while listening): volume keys would unmute it. Kept, and put back once it is
        // unmuted (the next command, or resume() when the box reports it unmuted).
        if (v.muted) return
        val before = m.before
        if (before == null || !TvRules.shouldRestore(v.level, m)) {
            // Someone set another level while ducked: theirs stands.
            save(null)
            return
        }
        // Marked as on the way, so a crash during the restore still finishes it on the next connect.
        save(m.copy(settled = false, loweredTo = v.level))
        val reached = b.stepTo(before) { !wanted }
        val now = b.volume?.level
        // Listening again before it was back up: stay where it is, and restore from there afterwards.
        save(if (!reached && wanted && now != null && now != before) TvDuckMemory(before, loweredTo = now, settled = true) else null)
    }
}

/** A volume or mute request, wherever it goes. */
sealed interface SoundOp {
    /**
     * Key presses up (positive) or down, on the box's scale. [requested] when a request asked for them ("turn the
     * volume up"), not a remote-panel tap: the Samsung then presses more keys per step ([TvRules.samsungKeyPresses]).
     */
    data class Adjust(val steps: Int, val requested: Boolean = false) : SoundOp
    /** The mute key, which toggles; the caller decides from the reported state whether to press it. */
    data object Mute : SoundOp
    /** An exact level, 0..1. */
    data class SetLevel(val fraction: Float) : SoundOp
}

/** One place the TV's sound can be changed: the Samsung TV, or the box. */
fun interface SoundTarget {
    suspend fun run(op: SoundOp)
}

/** The Samsung is not there for this request (not answering, or no longer allowing the tablet); nothing was sent to it. */
class SoundUnavailable(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * "TV volume" goes to the Samsung TV (and through it to the soundbar) while it is paired and answering, and to the
 * box otherwise. The box's volume keys change only its own volume, and nothing goes out over HDMI-CEC (docs/TV.md).
 */
class TvSoundRouter(
    private val samsung: () -> SoundTarget?,
    private val box: SoundTarget,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    suspend fun run(op: SoundOp) {
        samsung()?.let { s ->
            try {
                s.run(op)
                return
            } catch (e: SoundUnavailable) {
                log("The Samsung TV is not there for $op; the box takes it", e)
            }
        }
        box.run(op)
    }
}

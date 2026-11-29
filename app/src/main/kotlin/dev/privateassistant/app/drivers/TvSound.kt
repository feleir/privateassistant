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
    /** The box's level before ducking; null when it was muted instead. */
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
 * the assistant listens, and puts back exactly what it was; mutes instead only when the level is not usable.
 * Only the latest [set] counts, and everything runs under one lock, so it is safe to call from any thread.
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

    /** Runs [block] with no duck or restore under way: the box's own volume commands, so they apply after a restore. */
    suspend fun <T> exclusive(block: suspend () -> T): T = lock.withLock { block() }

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
    /** Key presses up (positive) or down. */
    data class Adjust(val steps: Int) : SoundOp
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

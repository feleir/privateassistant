package dev.privateassistant.app.voice

import dev.privateassistant.app.voice.pipeline.SAMPLE_RATE
import dev.privateassistant.core.Device
import dev.privateassistant.core.DeviceKind
import dev.privateassistant.core.HomeConfig
import dev.privateassistant.core.TvAppCatalog
import dev.privateassistant.core.i18n.Reply1
import dev.privateassistant.core.i18n.Say
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The commands "Record a speech test" asks the owner to read aloud (Settings → Tablet & privacy → Advanced;
 * docs/TESTING.md): kitchen commands with this home's own rooms, lights, groups, scenes, routines, TV apps and lists,
 * then commands without names (timers, the TV, the weather), [MAX] at most. The same home always gives the same
 * prompts. The words are the replies catalogue's ([Say.SpeechTest]), so this runs as a plain JVM test.
 */
object SpeechTestPrompts {
    const val MAX = 30

    /** Names per kind: a few of each, so the prompts cover the home without asking for every light. */
    private const val PER_KIND = 3

    fun build(devices: List<Device>, home: HomeConfig, routines: List<String>, lists: List<String>): List<String> {
        val visible = home.applyTo(devices)
        fun names(kind: DeviceKind) = visible.filter { it.kind == kind }.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct()
        val rooms = visible.mapNotNull { it.room?.trim() }.filter { it.isNotEmpty() }.distinct()
        val lights = names(DeviceKind.LIGHT)
        val groups = names(DeviceKind.LIGHT_GROUP)
        val scenes = names(DeviceKind.SCENE)
        val apps = home.tvApps.filterNot { it.hidden }.map { it.name }.ifEmpty { FALLBACK_APPS }.map(::spoken).distinct()
        val list = lists.firstOrNull { it.isNotBlank() } ?: Say.SpeechTest.defaultList()
        val routine = routines.firstOrNull { it.isNotBlank() }

        // Each template takes the next name of its kind in turn, so "Turn on the …" and "Turn off the …" name different rooms.
        fun fill(templates: List<Reply1<String>>, from: List<String>): List<String> =
            if (from.isEmpty()) emptyList() else templates.mapIndexed { i, t -> t(from[i % minOf(from.size, PER_KIND)]) }
        val named = buildList {
            // "Opening Netflix" beside "Open Netflix": the owner's own failure was the first heard as "up Netflix".
            addAll(fill(listOf(Say.SpeechTest.appOpening), apps))
            addAll(fill(listOf(Say.SpeechTest.appOpen, Say.SpeechTest.appPutOn), apps))
            addAll(fill(listOf(Say.SpeechTest.roomOn, Say.SpeechTest.roomOff, Say.SpeechTest.roomDim, Say.SpeechTest.roomBrighter), rooms))
            addAll(fill(listOf(Say.SpeechTest.lightOn, Say.SpeechTest.lightOff, Say.SpeechTest.lightWarmer, Say.SpeechTest.lightColour), lights))
            addAll(fill(listOf(Say.SpeechTest.groupOff, Say.SpeechTest.groupOn), groups))
            addAll(fill(listOf(Say.SpeechTest.scene, Say.SpeechTest.sceneSet), scenes))
            routine?.let { add(Say.SpeechTest.routine(it)) }
            add(Say.SpeechTest.listAdd(list))
            add(Say.SpeechTest.listRead(list))
        }
        return (named + Say.SpeechTest.fixed.map { it() }).distinct().take(MAX)
    }

    /** Apps the TV has not reported yet: the catalog's best known, as on the first day. */
    private val FALLBACK_APPS = listOf("Netflix", "YouTube", "Prime Video").filter { n -> TvAppCatalog.entries.any { it.name == n } }

    /** A name as it is said: "Disney+" is "Disney plus". */
    private fun spoken(name: String) = name.replace("+", " plus").trim()
}

/** One take of the speech test: what was to be said, and the recording. */
data class SpeechTestRecording(val index: Int, val prompt: String, val wav: File)

/**
 * The owner's speech-test recordings ([SpeechTestPrompts]), kept only on the tablet in Android's no-backup folder
 * (`no_backup/speech-test/`, AppGraph): `NN.wav`, 16 kHz mono 16-bit PCM as the voice loop hears it, and `NN.txt`, the
 * prompt. Nothing is uploaded; backups exclude the folder; SpeechBenchmark reads it (`-e voices owner`).
 */
class SpeechTestStore(val dir: File) {
    val count: Int get() = recordings().size

    /** Every take with its prompt, in prompt order; a recording without its prompt file is left out. */
    fun recordings(): List<SpeechTestRecording> {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".wav") } ?: return emptyList()
        return files.mapNotNull { wav ->
            val index = wav.nameWithoutExtension.toIntOrNull() ?: return@mapNotNull null
            val prompt = File(dir, "${wav.nameWithoutExtension}.txt").takeIf { it.isFile }?.readText(Charsets.UTF_8) ?: return@mapNotNull null
            SpeechTestRecording(index, prompt, wav)
        }.sortedBy { it.index }
    }

    /** Keeps take [index] of [prompt]; a take said again replaces the earlier one. */
    fun save(index: Int, prompt: String, audio: FloatArray) {
        dir.mkdirs()
        val name = "%02d".format(java.util.Locale.ROOT, index)
        val tmp = File(dir, "$name.wav.tmp")
        tmp.writeBytes(wav(audio))
        val target = File(dir, "$name.wav")
        target.delete()
        check(tmp.renameTo(target)) { "could not keep $name.wav" }
        File(dir, "$name.txt").writeText(prompt, Charsets.UTF_8)
    }

    fun deleteAll() {
        dir.deleteRecursively()
    }

    companion object {
        /** A 16 kHz mono 16-bit PCM WAV file of [samples]. */
        fun wav(samples: FloatArray): ByteArray {
            val data = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            data.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVE".toByteArray())
            data.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2).putShort(2).putShort(16)
            data.put("data".toByteArray()).putInt(samples.size * 2)
            for (s in samples) data.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            return data.array()
        }

        /** Reads a file [wav] wrote back as samples. */
        fun read(file: File): FloatArray {
            val bytes = file.readBytes()
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val n = (bytes.size - 44) / 2
            return FloatArray(n) { b.getShort(44 + it * 2) / 32767f }
        }
    }
}

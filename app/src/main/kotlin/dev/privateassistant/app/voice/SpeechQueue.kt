package dev.privateassistant.app.voice

import dev.privateassistant.assistant.AnswerSpeech
import dev.privateassistant.assistant.Assistant
import dev.privateassistant.assistant.SentenceStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * One spoken answer, said in parts while it is still being written (docs/TALKER.md, "Streaming into speech"). The voice
 * loop puts it in the request's coroutine context ([AnswerSpeech]); the lookup answerer [say]s each sentence once it
 * has passed the guard, and the voice loop [finish]es with the whole reply.
 *
 * - **No gap:** the next part is made (synthesised) while the one before plays: one maker, one player, handing over
 *   one part at a time.
 * - **One speaker:** the whole answer holds the speaker ([Voice.exclusive], Speaker's lock) from the first part made to
 *   the last played, so nothing else speaks in between; audio focus is held only while something plays.
 * - **Stop:** [cancel] (Speaker.stop: Stop, barge-in, a new request) or cancelling the request stops at once, mid-part,
 *   and nothing more is said.
 *
 * Started by the first [prepare] or [say] in [scope] (the request's own), so a request whose answer is never streamed
 * costs nothing.
 *
 * @param onStart a part begins to play (on the player's coroutine), for the answer on screen.
 */
class SpeechQueue(
    private val scope: CoroutineScope,
    private val voice: Voice,
    /** Told when a part fails to play, by the failure's type only (never the text): Speaker logs it. */
    private val log: (String) -> Unit = {},
    private val onStart: (String) -> Unit = {},
) : AnswerSpeech() {
    /** Where the parts are made and played: Speaker's voices, or a fake in tests. */
    interface Voice {
        /** Runs [block] with the speaker to itself. */
        suspend fun <T> exclusive(block: suspend () -> T): T

        /** Asks other audio to make way (true), or gives it back (false). */
        fun focus(on: Boolean)

        /** Makes [text] ready to play without playing it, e.g. kept for the next answer that says it. */
        suspend fun prepare(text: String)

        /** [text], made ready to play. */
        suspend fun make(text: String): Part

        /** Plays [part] to its end. */
        suspend fun play(part: Part)
    }

    /** A part of the answer, made ready to play; a part that could not be made is the plain text, played as it can be. */
    open class Part(val text: String)

    private sealed class Item(val text: String) {
        class Prepare(text: String) : Item(text)
        class Say(text: String) : Item(text)
    }

    private val items = Channel<Item>(Channel.UNLIMITED)
    private val lock = Any()
    private val said = ArrayList<String>()
    private var job: Job? = null

    @Volatile private var stopped = false

    /** True once a part has been handed to [say]: the answer is being said here. */
    val saidAnything: Boolean get() = synchronized(lock) { said.isNotEmpty() }

    override fun prepare(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        synchronized(lock) {
            if (stopped) return
            start()
        }
        items.trySend(Item.Prepare(t))
    }

    override fun say(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        // Under the lock, so the order of [said] is the order of the queue.
        synchronized(lock) {
            if (stopped || items.trySend(Item.Say(t)).isFailure) return
            said += t
            start()
        }
    }

    /**
     * Ends the answer with the whole [reply], as the request returned it, and waits until it has been said. Says what
     * of [reply] comes after the parts already said, one sentence at a time. False when the caller should say [reply]
     * itself: nothing was said here, or [reply] does not begin with what was (the queue is then stopped first). After
     * [cancel] it is true: the listener stopped the answer, and it is not said again.
     */
    suspend fun finish(reply: String): Boolean {
        val before = synchronized(lock) { said.joinToString(" ") }
        if (stopped) {
            job?.join()
            return true
        }
        if (before.isEmpty()) {
            items.close()
            job?.join()
            return false
        }
        val whole = Assistant.tidy(reply)
        val start = Assistant.tidy(before)
        if (whole != start && !whole.startsWith("$start ")) {
            cancel()
            job?.join()
            return false
        }
        SentenceStream.sentences(whole.substring(start.length)).forEach(::say)
        items.close()
        job?.join()
        return true
    }

    /** Stops at once: what is playing is cut off, and nothing more is said. */
    fun cancel() {
        synchronized(lock) { stopped = true }
        items.close()
        job?.cancel()
    }

    private fun start() {
        if (job == null) job = scope.launch { run() }
    }

    private suspend fun run() = voice.exclusive {
        coroutineScope {
            val made = Channel<Part>(Channel.RENDEZVOUS)
            launch {
                try {
                    for (item in items) when (item) {
                        is Item.Prepare -> attempt { voice.prepare(item.text) }
                        is Item.Say -> made.send(attempt { voice.make(item.text) } ?: Part(item.text))
                    }
                } finally {
                    made.close()
                }
            }
            var focused = false
            try {
                for (part in made) {
                    if (!focused) {
                        voice.focus(true)
                        focused = true
                    }
                    onStart(part.text)
                    play(part)
                }
            } finally {
                if (focused) voice.focus(false)
            }
        }
    }

    /**
     * Plays [part]. A part made ready that then fails to play (the audio track broke) is handed over again as plain
     * text, which the voice says as it can, as it does a part it could not make: skipped, it left a hole in the answer,
     * or the whole answer unsaid, without a word in the log.
     */
    private suspend fun play(part: Part) {
        try {
            voice.play(part)
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            if (part.javaClass == Part::class.java) {
                log("A plain part failed to play (${e.javaClass.name})")
                return
            }
            log("A part failed to play (${e.javaClass.name}); saying it plainly")
            attempt { voice.play(Part(part.text)) }
        }
    }

    /** A part that fails to be made or played must not end the answer, or the request with it. */
    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (c: CancellationException) {
        throw c
    } catch (e: Exception) {
        null
    }
}

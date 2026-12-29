package com.tinyasr.overlay.asr

import android.content.Context
import com.tinyasr.overlay.subtitle.AsrEvent
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Dedicated ASR worker. Owns the native tinyasr engine and serialises every
 * operation (model load, session reset, audio pushes) on one thread so native
 * calls never race.
 *
 * Audio is tagged with a generation number. [restart] bumps the generation and
 * drops queued audio immediately, so stale events from before a reset/language
 * switch/model switch can never return to the screen.
 */
class RecognizerThread(
    context: Context,
    initialModel: String,
    initialLang: String,
    private val listener: Listener,
) : Thread("TinyAsrRecognizer") {

    /** All callbacks are invoked on the worker thread. */
    interface Listener {
        fun onEngineLoading(message: String)
        fun onEngineReady(generation: Long, lang: String)
        fun onSubtitleEvents(events: List<AsrEvent>, generation: Long)
        fun onEngineError(message: String)
    }

    private sealed interface Command {
        data class Init(val generation: Long, val model: String, val lang: String) : Command
        data class Audio(val generation: Long, val samples: FloatArray) : Command
        data class Switch(val generation: Long, val model: String, val lang: String) : Command
        data object Quit : Command
    }

    private val appContext = context.applicationContext
    private val queue = LinkedBlockingQueue<Command>()
    private val generation = AtomicLong(1L)
    private val ready = AtomicBoolean(false)

    @Volatile
    private var latestModel: String = initialModel

    @Volatile
    private var latestLang: String = initialLang

    @Volatile
    private var quitting = false

    private val engine = TinyAsrEngine()
    private var loadedModel: String? = null
    private var pending = FloatArray(0)
    private var pendingLen = 0

    fun currentGeneration(): Long = generation.get()

    override fun start() {
        queue.offer(Command.Init(generation.get(), latestModel, latestLang))
        super.start()
    }

    /** Queues a 40 ms 16 kHz mono chunk. Drops audio while busy/not ready. */
    fun submitAudio(samples: FloatArray) {
        if (!ready.get() || quitting) return
        if (queue.size > MAX_QUEUED_AUDIO) return
        queue.offer(Command.Audio(generation.get(), samples))
    }

    /**
     * Drops pending audio and restarts recognition for [lang]. Within the same
     * model only the tinyasr session is recreated (fast ru/en/uk switch); when
     * [model] differs the engine is closed, the new pack is copied from assets
     * and loaded, then the session starts.
     */
    fun restart(model: String, lang: String): Long {
        latestModel = model
        latestLang = lang
        val next = generation.incrementAndGet()
        if (quitting) return next
        queue.removeIf { it is Command.Audio }
        queue.offer(Command.Switch(next, model, lang))
        return next
    }

    fun quit() {
        quitting = true
        ready.set(false)
        generation.incrementAndGet()
        queue.removeIf { it is Command.Audio }
        queue.offer(Command.Quit)
        try {
            join(1500)
        } catch (_: InterruptedException) {
            currentThread().interrupt()
        }
    }

    override fun run() {
        try {
            while (true) {
                val cmd = queue.take()
                when (cmd) {
                    is Command.Init -> handleInit(cmd)
                    is Command.Switch -> handleSwitch(cmd)
                    is Command.Audio -> handleAudio(cmd)
                    Command.Quit -> break
                }
            }
        } catch (t: Throwable) {
            ready.set(false)
            listener.onEngineError(friendlyError(t))
        } finally {
            ready.set(false)
            runCatching { engine.close() }
        }
    }

    private fun handleInit(cmd: Command.Init) {
        loadModel(cmd.model, cmd.lang)
        if (quitting) return
        // If a newer Switch arrived while the model was loading, that Switch
        // will recreate the session (and announce readiness).
        if (cmd.generation == generation.get()) {
            listener.onEngineReady(cmd.generation, cmd.lang)
        }
    }

    private fun handleSwitch(cmd: Command.Switch) {
        if (quitting) return
        if (!engine.isLoaded || cmd.model != loadedModel) {
            ready.set(false)
            loadModel(cmd.model, cmd.lang)
            if (quitting) return
        } else {
            // Same model: just start a fresh session for the new language.
            engine.startSession(cmd.lang)
            pendingLen = 0
            ready.set(true)
        }
        if (cmd.generation == generation.get()) {
            listener.onEngineReady(cmd.generation, cmd.lang)
        }
    }

    /** (Re)loads [model] from assets and starts a session for [lang]. */
    private fun loadModel(model: String, lang: String) {
        if (engine.isLoaded) {
            ready.set(false)
            engine.close()
        }
        loadedModel = null
        listener.onEngineLoading("Подготовка модели…")
        val paths = ModelInstaller.ensure(appContext, model) { pct ->
            listener.onEngineLoading("Подготовка модели… $pct%")
        }
        if (quitting) return
        listener.onEngineLoading("Инициализация движка…")
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        engine.load(paths.asr, paths.vad, paths.para, threads)
        loadedModel = model
        if (quitting) return
        engine.startSession(lang)
        pendingLen = 0
        ready.set(true)
    }

    private fun handleAudio(cmd: Command.Audio) {
        if (!ready.get() || !engine.isLoaded) return
        if (quitting || cmd.generation != generation.get()) return
        appendPending(cmd.samples)
        val chunk = engine.chunkSamples
        while (pendingLen >= chunk) {
            if (quitting || cmd.generation != generation.get()) {
                pendingLen = 0
                return
            }
            val pcm = pending.copyOfRange(0, chunk)
            // Shift the remainder (pending is usually tiny: at most a few chunks).
            System.arraycopy(pending, chunk, pending, 0, pendingLen - chunk)
            pendingLen -= chunk
            val events = engine.push(pcm)
            if (events.isNotEmpty() && cmd.generation == generation.get()) {
                listener.onSubtitleEvents(events, cmd.generation)
            }
        }
    }

    private fun appendPending(samples: FloatArray) {
        val needed = pendingLen + samples.size
        if (needed > pending.size) {
            var newSize = maxOf(2048, pending.size * 2)
            while (newSize < needed) newSize *= 2
            pending = pending.copyOf(newSize)
        }
        System.arraycopy(samples, 0, pending, pendingLen, samples.size)
        pendingLen += samples.size
    }

    private fun friendlyError(t: Throwable): String {
        val raw = t.message?.trim().orEmpty()
        val prefix = "Не удалось запустить распознавание"
        return if (raw.isEmpty()) prefix else "$prefix: $raw"
    }

    companion object {
        /** At most ~3.2 seconds of queued audio before new chunks are dropped. */
        private const val MAX_QUEUED_AUDIO = 80
    }
}

package com.tinyasr.overlay.asr

import com.tinyasr.overlay.subtitle.AsrEvent
import java.io.Closeable

/**
 * Thin stateful wrapper around the tinyasr C API.
 * Model files are read directly from disk by tinyasr (streaming tensor by tensor),
 * so the ~38 MB .tzf is never duplicated in RAM.
 */
class TinyAsrEngine : Closeable {
    private var handle: Long = 0L

    var chunkSamples: Int = 640
        private set

    val isLoaded: Boolean get() = handle != 0L

    /**
     * Loads the model on the calling thread. tinyasr's worker threads inherit
     * this thread's CPU affinity, so we pin it to the big cores when possible
     * and use one worker per big core (falling back to [fallbackThreads]).
     */
    fun load(asrPath: String, vadPath: String, paraPath: String, fallbackThreads: Int) {
        if (handle != 0L) return
        val loadHandle = TinyAsrNative.nativeLoad(asrPath, vadPath, paraPath)
        if (loadHandle == 0L) throw IllegalStateException("tinyasr не смог загрузить модель")
        handle = loadHandle
        val bigCores = runCatching { TinyAsrNative.nativePinBigCores() }.getOrDefault(0)
        val threads = (if (bigCores > 0) bigCores else fallbackThreads).coerceIn(1, 8)
        TinyAsrNative.nativeSetThreads(handle, threads)
        val chunkMs = TinyAsrNative.nativeChunkMs(handle).coerceAtLeast(8)
        chunkSamples = chunkMs * 16 // 16 kHz -> samples per chunk
    }

    fun startSession(lang: String) {
        check(handle != 0L) { "Движок ещё не загружен" }
        TinyAsrNative.nativeSessionNew(handle, lang)
    }

    fun push(samples: FloatArray): List<AsrEvent> {
        if (handle == 0L) return emptyList()
        return AsrEventParser.parse(TinyAsrNative.nativePush(handle, samples))
    }

    fun finish(): List<AsrEvent> {
        if (handle == 0L) return emptyList()
        return AsrEventParser.parse(TinyAsrNative.nativeSessionFinish(handle))
    }

    override fun close() {
        if (handle != 0L) {
            try {
                TinyAsrNative.nativeFree(handle)
            } finally {
                handle = 0L
            }
        }
    }
}

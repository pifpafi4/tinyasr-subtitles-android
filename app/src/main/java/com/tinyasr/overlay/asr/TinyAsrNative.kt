package com.tinyasr.overlay.asr

/**
 * JNI bindings for the native tinyasr engine (Rust static library + JNI shim).
 * Every method except [nativeVersion] must be called from one worker thread.
 */
object TinyAsrNative {
    init {
        System.loadLibrary("tinyasr_android")
    }

    external fun nativeVersion(): Int

    /**
     * Pins the calling thread to the big cores (best effort) and returns how
     * many there are, or 0 if the CPU topology is unknown.
     */
    external fun nativePinBigCores(): Int

    /** Loads .tzf + Silero VAD (+ optional .tpar); returns an opaque engine handle. */
    external fun nativeLoad(asrPath: String, vadPath: String, paraPath: String): Long

    external fun nativeFree(handle: Long)

    external fun nativeSetThreads(handle: Long, threads: Int)

    external fun nativeChunkMs(handle: Long): Int

    /** Comma-separated list of language codes supported by the loaded model. */
    external fun nativeLanguages(handle: Long): String

    /** Frees the previous session and creates a new one for [lang]. Throws on error. */
    external fun nativeSessionNew(handle: Long, lang: String)

    external fun nativeSessionFree(handle: Long)

    external fun nativeSessionFinish(handle: Long): String?

    /** Pushes mono 16 kHz float PCM; returns a JSON array of tinyasr events (or null). */
    external fun nativePush(handle: Long, samples: FloatArray): String?
}

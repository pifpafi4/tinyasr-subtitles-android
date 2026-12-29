package com.tinyasr.overlay.audio

/**
 * Streaming mono resampler to 16 kHz, ported from the Chrome extension's
 * `Resampler`: optional 3-tap smoothing when downsampling by >= 2x, then linear
 * interpolation, emitting fixed-size chunks (40 ms = 640 samples by default).
 */
class Resampler(
    inputRate: Int,
    private val outputRate: Int = 16_000,
    private val chunkSamples: Int = 640,
    private val onChunk: (FloatArray) -> Unit,
) {
    private val ratio: Float = inputRate.toFloat() / outputRate.toFloat()
    private var t: Float = 0f
    private var prevRaw: Float = 0f
    private var prevSmooth: Float = 0f
    private var out: FloatArray = FloatArray(chunkSamples)
    private var outLen: Int = 0
    private var smoothed: FloatArray = FloatArray(0)

    /** Feeds [count] samples from [input]; may emit zero or more chunks synchronously. */
    fun push(input: FloatArray, count: Int = input.size) {
        if (count <= 0) return
        val n = minOf(count, input.size)
        val x: FloatArray
        if (ratio >= 2f) {
            // Light low-pass filter before decimation (important when going 48k -> 16k).
            if (smoothed.size < n) smoothed = FloatArray(n)
            x = smoothed
            for (j in 0 until n) {
                val a = if (j > 0) input[j - 1] else prevRaw
                val b = input[j]
                val d = if (j + 1 < n) input[j + 1] else input[j]
                x[j] = (a + b + d) / 3f
            }
        } else {
            x = input
        }

        var pos = t
        val limit = (n - 1).toFloat()
        while (pos < limit) {
            val k = kotlin.math.floor(pos).toInt()
            val f = pos - k
            val a = if (k < 0) prevSmooth else x[k]
            val b = x[k + 1]
            val value = a + (b - a) * f
            out[outLen++] = value
            if (outLen == chunkSamples) {
                val chunk = out
                out = FloatArray(chunkSamples)
                outLen = 0
                onChunk(chunk)
            }
            pos += ratio
        }
        t = pos - n
        prevRaw = input[n - 1]
        prevSmooth = x[n - 1]
    }
}

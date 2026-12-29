package com.tinyasr.overlay.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ResamplerTest {

    @Test
    fun downsampling48kTo16kEmitsOneChunkPerTwoInputBlocks() {
        val chunks = ArrayList<FloatArray>()
        val resampler = Resampler(inputRate = 48_000, outputRate = 16_000, chunkSamples = 640) {
            chunks.add(it)
        }
        val block = FloatArray(480) // 10 ms at 48 kHz
        repeat(3) { resampler.push(block) } // 30 ms -> 480 samples at 16 kHz
        assertEquals(0, chunks.size)
        resampler.push(block) // 40 ms -> 640 samples -> first chunk
        assertEquals(1, chunks.size)
        assertEquals(640, chunks[0].size)
        repeat(5) { resampler.push(block) } // 90 ms -> 1440 samples -> second chunk
        assertEquals(2, chunks.size)
    }

    @Test
    fun sineWaveIsResampledWithCorrectFrequency() {
        val chunks = ArrayList<FloatArray>()
        val resampler = Resampler(inputRate = 48_000, outputRate = 16_000, chunkSamples = 640) {
            chunks.add(it)
        }
        val rate = 48_000
        val freq = 1000.0
        val totalSeconds = 1.0
        val blockSize = 480
        val totalSamples = (rate * totalSeconds).toInt()
        val floats = FloatArray(blockSize)
        var produced = 0
        var pos = 0
        while (pos < totalSamples) {
            for (i in 0 until blockSize) {
                floats[i] = sin(2.0 * PI * freq * (pos + i) / rate).toFloat()
            }
            resampler.push(floats)
            pos += blockSize
        }
        produced = chunks.size * 640
        assertTrue("produced=$produced", produced >= 15_000)

        // 1 kHz at 16 kHz has period 16 samples. Count positive-going zero crossings in a steady-state region.
        val samples = chunks.flatMap { it.asIterable() }.toFloatArray()
        val start = 1600
        val end = 14_000
        var crossings = 0
        for (i in start + 1 until end) {
            if (samples[i - 1] <= 0f && samples[i] > 0f) crossings++
        }
        val seconds = (end - start) / 16_000.0
        val measuredFreq = crossings / seconds
        assertTrue("measured=$measuredFreq", abs(measuredFreq - freq) < 50.0)
        // Amplitude must remain sane (no NaN/overflow).
        val maxAbs = samples.drop(start).maxOf { abs(it) }
        assertTrue("maxAbs=$maxAbs", maxAbs in 0.8f..1.15f)
    }

    @Test
    fun sixteenKhzInputPassesThroughUnchangedAfterPriming() {
        val chunks = ArrayList<FloatArray>()
        val resampler = Resampler(inputRate = 16_000, outputRate = 16_000, chunkSamples = 640) {
            chunks.add(it)
        }
        val input = FloatArray(640) { (it % 100) / 100f }
        // First push primes the one-sample interpolation lookahead (emits 639 samples).
        resampler.push(input)
        assertEquals(0, chunks.size)
        // Second push emits the remaining 1 + 639 samples => first full chunk.
        resampler.push(input)
        assertEquals(1, chunks.size)
        val out = chunks[0]
        for (i in 0 until 640) {
            assertEquals(input[i], out[i], 0.001f)
        }
    }
}

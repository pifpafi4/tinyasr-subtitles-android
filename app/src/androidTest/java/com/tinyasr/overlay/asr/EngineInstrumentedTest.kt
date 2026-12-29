package com.tinyasr.overlay.asr

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinyasr.overlay.subtitle.LayoutOptions
import com.tinyasr.overlay.subtitle.SubtitleState
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * On-device check of the native pipeline without MediaProjection: copies the
 * bundled models to app storage, decodes the 16 kHz WAV fixture and streams it
 * through the JNI bridge exactly like the overlay service does.
 */
@RunWith(AndroidJUnit4::class)
class EngineInstrumentedTest {

    @Test
    fun recognizesRussianSpeechFromWavThroughJni() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val testAssets = instrumentation.context.assets

        val wav = testAssets.open("sample-ru-16k.wav").use { it.readBytes() }
        val pcm = parseWav16kMono(wav)
        assertTrue("fixture must be at least 10 s", pcm.size >= 16_000 * 10)

        val paths = ModelInstaller.ensure(target)
        val engine = TinyAsrEngine()
        try {
            engine.load(paths.asr, paths.vad, paths.para, 2)
            assertTrue("chunkSamples=${engine.chunkSamples}", engine.chunkSamples in 160..8000)
            val chunkMs = engine.chunkSamples / 16L
            engine.startSession("ru")

            val state = SubtitleState()
            val opts = LayoutOptions(maxLines = 2, lineWidthPx = 0f, charsPerLine = 24)
            val transcript = StringBuilder()
            var lastText = ""
            var chunkIndex = 0
            var offset = 0
            while (offset + engine.chunkSamples <= pcm.size) {
                val chunk = pcm.copyOfRange(offset, offset + engine.chunkSamples)
                offset += engine.chunkSamples
                val events = engine.push(chunk)
                val res = state.applyEvents(events, chunkIndex * chunkMs, opts)
                if (res.changed) {
                    transcript.append(res.text).append('\n')
                    lastText = res.text
                }
                chunkIndex++
            }
            val finishEvents = engine.finish()
            val finishRes = state.applyEvents(finishEvents, chunkIndex * chunkMs, opts)
            if (finishRes.changed) {
                transcript.append(finishRes.text).append('\n')
                lastText = finishRes.text
            }

            val all = transcript.toString()
            assertTrue("expected Russian transcript, got: $all (last: $lastText)", all.contains("субтитр", ignoreCase = true))
            assertTrue("expected 'распозна', got: $all", all.contains("распозна", ignoreCase = true))
            assertTrue("expected 'предложение', got: $all", all.contains("предложени", ignoreCase = true))
        } finally {
            engine.close()
        }
    }

    private fun parseWav16kMono(bytes: ByteArray): FloatArray {
        require(bytes.size > 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE")
        var pos = 12
        var dataOffset = -1
        var dataSize = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "fmt ") {
                val format = ByteBuffer.wrap(bytes, pos + 8, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                val channels = ByteBuffer.wrap(bytes, pos + 10, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                val rate = ByteBuffer.wrap(bytes, pos + 12, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val bits = ByteBuffer.wrap(bytes, pos + 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                require(format == 1 && channels == 1 && rate == 16_000 && bits == 16) {
                    "unexpected WAV format: fmt=$format ch=$channels rate=$rate bits=$bits"
                }
            } else if (id == "data") {
                dataOffset = pos + 8
                dataSize = min(size, bytes.size - dataOffset)
                break
            }
            pos += 8 + size + (size and 1)
        }
        require(dataOffset >= 0)
        val samples = dataSize / 2
        val out = FloatArray(samples)
        val buf = ByteBuffer.wrap(bytes, dataOffset, samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until samples) out[i] = buf.short / 32768f
        return out
    }
}

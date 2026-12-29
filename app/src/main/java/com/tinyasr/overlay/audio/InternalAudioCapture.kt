package com.tinyasr.overlay.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection

/**
 * Captures the device's internal media playback (what other apps are playing)
 * via Android 10+ AudioPlaybackCapture and streams 40 ms chunks of 16 kHz mono
 * float PCM. No microphone is used and no RECORD_AUDIO permission is needed.
 */
class InternalAudioCapture(
    private val projection: MediaProjection,
    private val onChunk: (FloatArray) -> Unit,
    private val onError: (String) -> Unit,
) {
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @Volatile
    private var running = false

    var sampleRate: Int = 0
        private set

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        var lastError = "не поддерживается на этом устройстве"
        var selected: AudioRecord? = null
        var selectedRate = 0
        for (rate in intArrayOf(48_000, 44_100, 16_000)) {
            val minBuffer = AudioRecord.getMinBufferSize(
                rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                lastError = "неподдерживаемый формат (${rate} Гц)"
                continue
            }
            val bufferBytes = maxOf(minBuffer * 2, rate * 2 / 2) // >= 0.5 s of 16-bit mono
            val candidate = try {
                AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            } catch (t: Throwable) {
                lastError = t.message ?: t.javaClass.simpleName
                null
            }
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                selected = candidate
                selectedRate = rate
                break
            }
            candidate?.release()
            lastError = "AudioRecord не инициализирован (${rate} Гц)"
        }

        val audioRecord = selected
            ?: throw IllegalStateException("Не удалось начать захват звука: $lastError")
        sampleRate = selectedRate
        record = audioRecord
        try {
            audioRecord.startRecording()
        } catch (t: Throwable) {
            audioRecord.release()
            record = null
            throw IllegalStateException("Не удалось начать захват звука: ${t.message ?: t.javaClass.simpleName}")
        }
        running = true
        thread = Thread({ readLoop(audioRecord, selectedRate) }, "TinyAsrAudioCapture").also {
            it.start()
        }
    }

    private fun readLoop(audioRecord: AudioRecord, rate: Int) {
        val chunkSamples = 640 // 40 ms at 16 kHz
        val resampler = Resampler(rate, 16_000, chunkSamples, onChunk)
        val readSize = maxOf(320, rate / 50) // 20 ms
        val shorts = ShortArray(readSize)
        val floats = FloatArray(readSize)
        try {
            while (running) {
                val n = audioRecord.read(shorts, 0, readSize)
                if (!running) break
                if (n > 0) {
                    for (i in 0 until n) floats[i] = shorts[i] / 32768f
                    resampler.push(floats, n)
                } else if (n < 0) {
                    if (running) {
                        running = false
                        onError("Захват звука прерван (код $n)")
                    }
                    break
                }
            }
        } catch (t: Throwable) {
            if (running) {
                running = false
                onError("Ошибка захвата звука: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    fun stop() {
        if (!running && record == null && thread == null) return
        running = false
        val r = record
        val t = thread
        runCatching { r?.stop() }
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(600) }
        }
        runCatching { r?.release() }
        record = null
        thread = null
    }
}

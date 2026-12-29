package com.tinyasr.overlay.asr

import android.content.Context
import java.io.File
import java.io.FileOutputStream

/**
 * Copies the bundled helper files and the active tinyasr model from APK assets
 * into app-private storage. tinyasr streams the .tzf straight from disk, so only
 * the selected pack is materialised: switching models replaces the previous
 * .tzf and storage use stays at a single model (~35 MB) even in the `all` build.
 */
object ModelInstaller {
    const val ASR_FILE = "en-ru-uk.tzf"
    const val VAD_FILE = "silero_vad.onnx"
    const val PARA_FILE = "tinypar.tpar"

    data class Paths(
        val modelId: String,
        val asr: String,
        val vad: String,
        val para: String,
        val dir: File,
    )

    fun modelsDir(context: Context): File = File(context.filesDir, "models")

    fun assetPath(name: String): String = "models/$name"

    fun ensure(
        context: Context,
        modelId: String = ModelCatalog.resolve(context, null),
        onProgress: (Int) -> Unit = {},
    ): Paths {
        val id = modelId.removeSuffix(".tzf")
        val modelFile = "$id.tzf"
        val files = listOf(modelFile, VAD_FILE, PARA_FILE)
        val dir = modelsDir(context)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IllegalStateException("Не удалось создать папку для моделей")
        }

        // The caller must have closed the native engine before switching models:
        // tinyasr keeps the previous .tzf open while it is loaded.
        dir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".tzf") && f.name != modelFile) f.delete()
            else if (f.name.endsWith(".tmp")) f.delete()
        }

        val lengths = files.associateWith { name ->
            runCatching {
                context.assets.openFd(assetPath(name)).use { it.length }
            }.getOrDefault(-1L)
        }
        val knownTotal = lengths.values.filter { it > 0 }.sum()
        var copiedBefore = 0L
        var lastPercent = -1
        var lastReportAt = 0L

        for (name in files) {
            val target = File(dir, name)
            val expected = lengths[name] ?: -1L
            if (target.isFile && expected > 0 && target.length() == expected) {
                copiedBefore += expected
                continue
            }

            val tmp = File(dir, "$name.tmp")
            context.assets.open(assetPath(name)).use { input ->
                FileOutputStream(tmp).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        copiedBefore += n
                        val now = System.currentTimeMillis()
                        if (knownTotal > 0 && now - lastReportAt >= 80) {
                            lastReportAt = now
                            val pct = ((copiedBefore * 100) / knownTotal).toInt().coerceIn(0, 100)
                            if (pct != lastPercent) {
                                lastPercent = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.fd.sync()
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        onProgress(100)
        return Paths(
            modelId = id,
            asr = File(dir, modelFile).absolutePath,
            vad = File(dir, VAD_FILE).absolutePath,
            para = File(dir, PARA_FILE).absolutePath,
            dir = dir,
        )
    }

    /** Deletes installed model copies (they will be re-copied on next start). */
    fun clear(context: Context) {
        modelsDir(context).listFiles()?.forEach { it.delete() }
    }
}

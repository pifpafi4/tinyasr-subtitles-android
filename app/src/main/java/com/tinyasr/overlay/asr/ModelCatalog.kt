package com.tinyasr.overlay.asr

import android.content.Context
import com.tinyasr.overlay.settings.RecognitionLanguages

/**
 * One tinyasr language pack bundled into the APK as `assets/models/<id>.tzf`.
 * The model id is the upstream pack name (e.g. `en-ru-uk`, `fr-de`, `zh`); its
 * `-`-separated parts are the language codes the pack can recognize.
 */
data class AsrModel(val id: String, val languages: List<String>) {
    val fileName: String get() = "$id.tzf"
    val title: String get() = languages.joinToString(" · ") { RecognitionLanguages.label(it) }
}

/**
 * Discovers the tinyasr models bundled into this build variant. A single-model
 * build (the `ru` edition) has just `en-ru-uk.tzf` and behaves like before; the
 * `multi`/`all` editions ship several packs and let the user pick one in settings.
 */
object ModelCatalog {
    /** The Russian/English/Ukrainian pack used by the default `ru` edition. */
    const val RU_MODEL = "en-ru-uk"
    const val ASSET_DIR = "models"
    private const val EXT = ".tzf"

    fun available(context: Context): List<AsrModel> {
        val names = runCatching { context.assets.list(ASSET_DIR)?.toList().orEmpty() }
            .getOrDefault(emptyList())
        return parse(names)
    }

    /** Pure helper (unit-testable): turns asset file names into a sorted model list. */
    internal fun parse(names: List<String>): List<AsrModel> =
        names.asSequence()
            .filter { it.endsWith(EXT) }
            .map { it.removeSuffix(EXT) }
            .filter { it.isNotBlank() }
            .distinct()
            .sortedWith(compareBy({ it != RU_MODEL }, { it }))
            .map { of(it) }
            .toList()

    /** Language codes of a pack, with Russian first when the pack supports it. */
    fun languagesOf(id: String): List<String> {
        val langs = id.split('-').filter { it.isNotBlank() }
        return if ("ru" in langs) listOf("ru") + langs.filter { it != "ru" } else langs
    }

    fun of(id: String): AsrModel = AsrModel(id, languagesOf(id))

    /** Saved choice if it is bundled in this build, otherwise the default pack. */
    fun resolve(context: Context, preferred: String?): String {
        val ids = available(context).map { it.id }
        return preferred?.takeIf { it in ids }
            ?: ids.firstOrNull { it == RU_MODEL }
            ?: ids.firstOrNull()
            ?: RU_MODEL
    }

    /** Keeps [preferred] when the model supports it, otherwise picks Russian or the first language. */
    fun languageFor(model: AsrModel, preferred: String?): String =
        preferred?.takeIf { it in model.languages }
            ?: if ("ru" in model.languages) "ru" else model.languages.firstOrNull() ?: "ru"
}
